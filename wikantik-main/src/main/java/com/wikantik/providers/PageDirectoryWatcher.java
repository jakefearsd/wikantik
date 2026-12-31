/*
    Licensed to the Apache Software Foundation (ASF) under one
    or more contributor license agreements.  See the NOTICE file
    distributed with this work for additional information
    regarding copyright ownership.  The ASF licenses this file
    to you under the Apache License, Version 2.0 (the
    "License"); you may not use this file except in compliance
    with the License.  You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing,
    software distributed under the License is distributed on an
    "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
    KIND, either express or implied.  See the License for the
    specific language governing permissions and limitations
    under the License.
 */
package com.wikantik.providers;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.WikiBackgroundThread;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.cache.CachingManager;
import com.wikantik.event.PageStoreChanges;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.filters.FilterManager;
import com.wikantik.render.subsystem.RenderingSubsystemBridge;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge;
import com.wikantik.search.SearchManager;

import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;


/**
 * Background thread that monitors the page directory for external filesystem changes
 * using {@link java.nio.file.WatchService}. When files are created, modified, or deleted
 * outside of JSPWiki's API (e.g., by an external publishing system), this watcher
 * triggers the necessary cache invalidation and event firing to keep JSPWiki in sync.
 *
 * <p>This thread follows the same pattern as {@code LuceneUpdater} in
 * {@link com.wikantik.search.LuceneSearchProvider}, extending
 * {@link WikiBackgroundThread} for lifecycle management.
 *
 * <p>The watcher handles:
 * <ul>
 *   <li>File creation: new {@code .md} or {@code .txt} files</li>
 *   <li>File modification: changed content in existing page files</li>
 *   <li>File deletion: removed page files</li>
 * </ul>
 *
 * <p>A self-modification guard prevents double-processing when pages are saved
 * through JSPWiki's own API: for {@code internalSaveGuardMillis} after {@link #notifyInternalSave}, file events for
 * that page are dropped, so an external edit landing in the same window is not noticed until the next all-pages
 * refresh. Only the page directory itself is watched, not its subdirectories (so not {@code OLD/}).
 *
 * <p>Its processing is also used without the thread: a lease-mode standby's catch-up
 * ({@code com.wikantik.ha.StandbyCatchUp}) finds the pages the active container changed and hands each to
 * {@link #processExternalChange} or {@link #processExternalDelete}.
 *
 * @since 2.12.3
 */
public class PageDirectoryWatcher extends WikiBackgroundThread {

    private static final Logger LOG = LogManager.getLogger( PageDirectoryWatcher.class );

    /**
     * Property key for the self-modification guard window in milliseconds.
     * Pages saved through JSPWiki's own API are suppressed in the watcher for this
     * duration to avoid double-processing. Default: 5000 ms.
     * Tests may set this to a much smaller value (e.g. 500 ms) to keep test cycle times short.
     */
    static final String PROP_INTERNAL_SAVE_GUARD_MILLIS = "wikantik.watcher.internalSaveGuardMillis";

    /** Default self-modification guard window when the property is not set. */
    private static final long DEFAULT_INTERNAL_SAVE_GUARD_MILLIS = 5_000L;

    /**
     * Property key for how often (in ms) to clean up stale entries from the internal
     * save guard map. Default: 30000 ms.
     * Tests may set this to a much smaller value to exercise the cleanup path without
     * waiting for the real interval to elapse.
     */
    static final String PROP_GUARD_CLEANUP_INTERVAL_MILLIS = "wikantik.watcher.guardCleanupIntervalMillis";

    /** Default cleanup interval when the property is not set. */
    private static final long DEFAULT_GUARD_CLEANUP_INTERVAL_MILLIS = 30_000L;

    private final AbstractFileProvider fileProvider;
    private final CachingManager cachingManager;
    private final Engine engine;
    private final Path pageDirectoryPath;
    private final long internalSaveGuardMillis;
    private final long guardCleanupIntervalMillis;

    /** Created by {@link #startupTask} and used only on the watcher thread; null when the page directory never appeared. */
    private WatchService watchService;

    /** Pages recently saved through JSPWiki's API, with timestamp. Used to avoid double-processing. */
    private final ConcurrentHashMap<String, Long> recentInternalSaves = new ConcurrentHashMap<>();

    /** Epoch millis of the last guard cleanup; touched only by the watcher thread. */
    private long lastGuardCleanup = System.currentTimeMillis();

    /** Brings the caching provider's page listing in line with the page folder for one page. */
    private volatile Consumer< String > relister = name -> { };

    /**
     * Creates a new PageDirectoryWatcher.
     *
     * @param engine the wiki engine
     * @param sleepInterval polling interval in seconds
     * @param fileProvider the underlying file-based page provider
     * @param cachingManager the cache manager for invalidating caches
     */
    PageDirectoryWatcher( final Engine engine, final int sleepInterval,
                          final AbstractFileProvider fileProvider, final CachingManager cachingManager ) {
        super( engine, sleepInterval );
        this.engine = engine;
        this.fileProvider = fileProvider;
        this.cachingManager = cachingManager;
        this.pageDirectoryPath = new File( fileProvider.getPageDirectory() ).toPath();
        this.internalSaveGuardMillis = com.wikantik.util.TextUtil.getIntegerProperty(
                engine.getWikiProperties(), PROP_INTERNAL_SAVE_GUARD_MILLIS,
                ( int ) DEFAULT_INTERNAL_SAVE_GUARD_MILLIS );
        this.guardCleanupIntervalMillis = com.wikantik.util.TextUtil.getIntegerProperty(
                engine.getWikiProperties(), PROP_GUARD_CLEANUP_INTERVAL_MILLIS,
                ( int ) DEFAULT_GUARD_CLEANUP_INTERVAL_MILLIS );
        setName( "JSPWiki Page Directory Watcher" );
    }

    /** How many 100 ms polls {@link #startupTask()} makes for a missing page directory; 50 (five seconds) unless a test shortens it. */
    private volatile int directoryWaitPolls = 50;

    /** Shortens the wait for a missing page directory (a seam for tests). */
    void directoryWaitPolls( final int polls ) {
        this.directoryWaitPolls = polls;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Registers the WatchService on the page directory.
     */
    @Override
    public void startupTask() throws Exception {
        // Wait for the page directory to exist (it may still be initializing in a parallel test environment)
        final File dir = pageDirectoryPath.toFile();
        for( int i = 0; i < directoryWaitPolls && !dir.isDirectory(); i++ ) {
            Thread.sleep( 100 );
        }
        if( !dir.isDirectory() ) {
            LOG.error( "Page directory does not exist after waiting, watcher will not start: {}", pageDirectoryPath );
            return;
        }

        watchService = FileSystems.getDefault().newWatchService();
        pageDirectoryPath.register( watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE );
        LOG.info( "Page directory watcher started, monitoring: {}", pageDirectoryPath );
    }

    /**
     * {@inheritDoc}
     *
     * <p>Polls the WatchService for pending events, collects changed filenames into
     * a deduplicated set, and processes each change by invalidating caches and firing events.
     */
    @Override
    public void backgroundTask() throws Exception {
        if( watchService == null ) {
            return;
        }

        final ChangeSet changes = collectChanges();

        // Process collected changes
        for( final String pageName : changes.createdOrModified() ) {
            // If a page was both deleted and re-created in the same batch, treat as modified
            changes.deleted().remove( pageName );
            processExternalChange( pageName );
        }

        for( final String pageName : changes.deleted() ) {
            processExternalDelete( pageName );
        }

        // Periodically clean up stale guard entries
        cleanupGuardEntries();
    }

    /** Filenames created/modified vs. deleted since the last poll, deduplicated. */
    private record ChangeSet( Set< String > createdOrModified, Set< String > deleted ) {}

    /** Non-blocking poll for all pending watch keys, collapsed into deduplicated filename sets. */
    private ChangeSet collectChanges() {
        final Set<String> createdOrModified = new HashSet<>();
        final Set<String> deleted = new HashSet<>();

        WatchKey key;
        while( ( key = watchService.poll() ) != null ) {
            for( final WatchEvent<?> event : key.pollEvents() ) {
                classifyEvent( event, createdOrModified, deleted );
            }
            key.reset();
        }
        return new ChangeSet( createdOrModified, deleted );
    }

    /**
     * Classifies one watch event into the created/modified or deleted set, applying
     * the page-file, overflow, and internal-save-guard filters.
     */
    private void classifyEvent( final WatchEvent<?> event, final Set<String> createdOrModified,
                                 final Set<String> deleted ) {
        final WatchEvent.Kind<?> kind = event.kind();

        if( kind == StandardWatchEventKinds.OVERFLOW ) {
            LOG.warn( "WatchService overflow detected, some filesystem events may have been lost" );
            return;
        }

        @SuppressWarnings( "unchecked" )
        final WatchEvent<Path> pathEvent = ( WatchEvent<Path> ) event;
        final String filename = pathEvent.context().toString();

        // Only process wiki page files (.md and .txt)
        if( !filename.endsWith( AbstractFileProvider.MARKDOWN_EXT )
                && !filename.endsWith( AbstractFileProvider.FILE_EXT ) ) {
            return;
        }

        final String pageName = filenameToPageName( filename );
        if( pageName == null ) {
            return;
        }

        // Skip pages recently saved through JSPWiki's own API
        if( isRecentInternalSave( pageName ) ) {
            LOG.debug( "Skipping watcher processing for internally saved page: {}", pageName );
            return;
        }

        if( kind == StandardWatchEventKinds.ENTRY_DELETE ) {
            deleted.add( pageName );
        } else {
            createdOrModified.add( pageName );
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Closes the WatchService.
     */
    @Override
    public void shutdownTask() throws Exception {
        if( watchService != null ) {
            watchService.close();
            LOG.info( "Page directory watcher stopped" );
        }
    }

    /**
     * Records that a page was just saved through JSPWiki's internal API.
     * The watcher will skip processing filesystem events for this page
     * for a short period to avoid double-processing.
     *
     * @param pageName the name of the page being saved internally
     */
    void notifyInternalSave( final String pageName ) {
        recentInternalSaves.put( pageName, System.currentTimeMillis() );
    }

    /** Test-only visibility into the internal save-guard map's current size. */
    int guardMapSize() {
        return recentInternalSaves.size();
    }

    /** Sets what keeps the caching provider's page listing in step with an external change (one page name). */
    void setListingRefresher( final Consumer< String > relister ) {
        this.relister = relister;
    }

    /**
     * Processes a page created or modified outside this container's API: invalidates all relevant caches, relists the
     * page, and fires events to trigger re-rendering, reference updates, and search re-indexing. Never throws.
     *
     * @param pageName the page that changed
     * @return true when every step ran; false when one failed (logged), so the caller may try again
     */
    public boolean processExternalChange( final String pageName ) {
        LOG.info( "External change detected for page: {}", pageName );
        try {
            fileProvider.checkStaleWrite( pageName );
            invalidateCaches( pageName );
            PageStoreChanges.announce( engine, RenderingSubsystemBridge.fromLegacyEngine( engine ).filterManager(), pageName );

            final ReferenceManager refMgr = PageGraphSubsystemBridge.fromLegacyEngine( engine ).referenceManager();
            if( refMgr != null ) {
                refMgr.updateReferences( Wiki.contents().page( engine, pageName ) );
            }

            final SearchManager searchMgr = com.wikantik.search.subsystem.SearchSubsystemBridge.fromLegacyEngine( engine ).searchManager();
            if( searchMgr != null ) {
                final Page page = Wiki.contents().page( engine, pageName );
                page.setVersion( PageProvider.LATEST_VERSION );
                searchMgr.reindexPage( page );
            }
            return true;
        } catch( final Exception e ) {
            LOG.error( "Error processing external change for page: {}", pageName, e );
            return false;
        }
    }

    /**
     * Processes a file deletion event: invalidates the page caches (firing only the cache-flushing
     * {@code POST_SAVE_BEGIN}) and drops the page from the reference and search indexes.
     *
     * <p>It deliberately does <b>not</b> fire {@code PAGE_DELETED}. That event retires the page's
     * canonical_id, owners, comment threads, citations and chunks, and an external {@code git mv}
     * arrives here as a delete plus a create — retiring on it would destroy the moved page's rows.</p>
     *
     * <p>Never throws.</p>
     *
     * @param pageName the page whose file went away
     * @return true when every step ran; false when one failed (logged), so the caller may try again
     */
    public boolean processExternalDelete( final String pageName ) {
        LOG.info( "External deletion detected for page: {}", pageName );
        try {
            invalidateCaches( pageName );
            PageStoreChanges.announce( engine, RenderingSubsystemBridge.fromLegacyEngine( engine ).filterManager(), pageName );

            final ReferenceManager refMgr = PageGraphSubsystemBridge.fromLegacyEngine( engine ).referenceManager();
            if( refMgr != null ) {
                refMgr.pageRemoved( Wiki.contents().page( engine, pageName ) );
            }

            final SearchManager searchMgr = com.wikantik.search.subsystem.SearchSubsystemBridge.fromLegacyEngine( engine ).searchManager();
            if( searchMgr != null ) {
                searchMgr.pageRemoved( Wiki.contents().page( engine, pageName ) );
            }
            return true;
        } catch( final Exception e ) {
            LOG.error( "Error processing external deletion for page: {}", pageName, e );
            return false;
        }
    }

    /**
     * Invalidates the file extension cache and the page, text and history cache entries, relists the page, and fires a POST_SAVE_BEGIN
     * event to flush the rendering cache. Shared by both create/modify and delete paths.
     */
    private void invalidateCaches( final String pageName ) {
        fileProvider.invalidateFileExtensionCache( pageName );

        cachingManager.remove( CachingManager.CACHE_PAGES, pageName );
        cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, pageName );
        cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, pageName );
        relister.accept( pageName );

        final FilterManager filterManager = RenderingSubsystemBridge.fromLegacyEngine( engine ).filterManager();
        if( filterManager != null && WikiEventManager.isListening( filterManager ) ) {
            com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).eventBus().fireEvent( filterManager,
                    new WikiPageEvent( engine, WikiPageEvent.POST_SAVE_BEGIN, pageName ) );
        }
    }

    /**
     * Converts a filename (e.g., "MyPage.md") to a wiki page name (e.g., "MyPage").
     * Uses the file provider's unmangle logic to decode URL-encoded filenames.
     *
     * @param filename the filename including extension
     * @return the page name, or null if the filename is not a recognized page file
     */
    String filenameToPageName( final String filename ) {
        String baseName;
        if( filename.endsWith( AbstractFileProvider.MARKDOWN_EXT ) ) {
            baseName = filename.substring( 0, filename.length() - AbstractFileProvider.MARKDOWN_EXT.length() );
        } else if( filename.endsWith( AbstractFileProvider.FILE_EXT ) ) {
            baseName = filename.substring( 0, filename.length() - AbstractFileProvider.FILE_EXT.length() );
        } else {
            return null;
        }
        return fileProvider.unmangleName( baseName );
    }

    /**
     * Checks if a page was recently saved through JSPWiki's internal API.
     */
    boolean isRecentInternalSave( final String pageName ) {
        final Long timestamp = recentInternalSaves.get( pageName );
        return timestamp != null && ( System.currentTimeMillis() - timestamp ) < internalSaveGuardMillis;
    }

    /**
     * Periodically removes stale entries from the internal save guard map.
     */
    private void cleanupGuardEntries() {
        final long now = System.currentTimeMillis();
        if( ( now - lastGuardCleanup ) < guardCleanupIntervalMillis ) {
            return;
        }
        lastGuardCleanup = now;

        final Iterator<Map.Entry<String, Long>> it = recentInternalSaves.entrySet().iterator();
        while( it.hasNext() ) {
            final Map.Entry<String, Long> entry = it.next();
            if( ( now - entry.getValue() ) > internalSaveGuardMillis ) {
                it.remove();
            }
        }
    }

}
