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
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.search.QueryItem;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.spi.Wiki;
import com.wikantik.cache.CacheInfo;
import com.wikantik.cache.CachingManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.parser.MarkupParser;
import com.wikantik.render.RenderingManager;
import com.wikantik.render.subsystem.RenderingSubsystemBridge;
import com.wikantik.util.TextUtil;

import java.io.IOException;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;


/**
 *  Provides a caching page provider.  This class rests on top of a real provider class and provides a cache to speed things up.  Only
 *  if the cache copy of the page text has expired, we fetch it from the provider.
 *  <p>
 *  This class detects externally added pages by periodically refreshing the page list from the underlying provider.
 *  The refresh interval is configurable via the {@link #PROP_CACHE_ALLPAGES_TTL} property.
 *  <p>
 *  Heavily based on ideas by Chris Brooking.
 *  <p>
 *  <b>Locking.</b> One read-write lock orders cache loads against writes: a miss loads under the read lock; every
 *  write ({@code putPageText}, {@code deletePage}, {@code deleteVersion}, {@code movePage}) and the all-pages refresh
 *  hold the write lock across the underlying provider call and the cache invalidation that follows it, so no load
 *  can store a pre-write value after the invalidation.  A cache hit takes no lock.  The write lock does not make a
 *  write atomic on disk: that is the guarantee of the underlying provider.  If the provider throws, {@code putPageText}
 *  leaves the caches as they were, while {@code deletePage} (which clears first) and {@code movePage} (which clears in
 *  a finally) have already emptied theirs, so the next read reloads from the store.
 *  The caches themselves are {@link CachingManager} regions ({@code CACHE_PAGES}, {@code CACHE_PAGES_TEXT},
 *  {@code CACHE_PAGES_HISTORY}).
 *
 *  @since 1.6.4
 */
public class CachingProvider implements PageProvider {

    private static final Logger LOG = LogManager.getLogger( CachingProvider.class );

    /**
     * Property name for configuring the TTL (in seconds) of the "all pages" cache.
     * When this TTL expires, the next call to getAllPages() will refresh from the underlying provider,
     * allowing detection of externally added or removed pages.
     * Default is 300 seconds (5 minutes).
     */
    public static final String PROP_CACHE_ALLPAGES_TTL = "wikantik.cache.allPagesTTL";

    /** Default TTL for the all-pages cache: 5 minutes */
    private static final int DEFAULT_ALLPAGES_TTL = 300;

    /**
     * Property name for enabling/disabling the filesystem watcher.
     * When enabled, the watcher monitors the page directory for external changes
     * and triggers cache invalidation. Default is {@code true}.
     */
    public static final String PROP_WATCHER_ENABLED = "wikantik.cache.watcherEnabled";

    /**
     * Property name for configuring the watcher polling interval in seconds.
     * Default is 3 seconds.
     */
    public static final String PROP_WATCHER_INTERVAL = "wikantik.cache.watcherInterval";

    /** Default watcher polling interval: 3 seconds */
    private static final int DEFAULT_WATCHER_INTERVAL = 3;

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();

    private CachingManager cachingManager;
    private PageProvider provider;
    private Engine engine;
    /** The running directory watcher; null when the watcher is disabled or the real provider is not file-based. */
    private PageDirectoryWatcher pageDirectoryWatcher;
    /** The external-change processing for a file-based store: the watcher, started only when it is enabled. */
    private PageDirectoryWatcher externalChanges;
    /** The real provider's listing right after it started, in lease mode only (the standby catch-up's first diff). */
    private com.wikantik.ha.PageListingSnapshot bootListing;

    /** TTL in milliseconds for the all-pages cache */
    private long allPagesTTLMillis;

    /** Timestamp when the all-pages cache was last populated */
    private final AtomicLong allPagesLastRefresh = new AtomicLong( 0L );

    /**
     * Rough page count, set from the provider at each all-pages refresh and then moved by this provider's own saves
     * and deletes. Only {@link #pageExists(String)} reads it, to decide whether the page cache could have evicted
     * an entry; it is not a reliable count (every save adds one, whether or not the page was new).
     */
    private final AtomicLong pages = new AtomicLong( 0L );

    /**
     * Page name -> Page for every page, as of the last all-pages refresh plus this provider's own saves,
     * deletes and moves. Kept apart from {@code CACHE_PAGES}, whose entries expire on their own (60 s)
     * well inside the all-pages TTL: a listing read from that cache silently dropped expired pages.
     */
    private final Map< String, Page > listing = new ConcurrentHashMap<>();

    /**
     *  {@inheritDoc}
     */
    @Override
    public void initialize( final Engine engine, final Properties properties ) throws NoRequiredPropertyException, IOException {
        LOG.debug( "Initing CachingProvider" );

        // engine is used for getting the search engine
        this.engine = engine;
        cachingManager = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).cachingManager();

        // Configure the TTL for the all-pages cache (in seconds, converted to milliseconds)
        final int allPagesTTL = TextUtil.getIntegerProperty( properties, PROP_CACHE_ALLPAGES_TTL, DEFAULT_ALLPAGES_TTL );
        allPagesTTLMillis = allPagesTTL * 1000L;
        LOG.info( "All-pages cache TTL set to {} seconds", allPagesTTL );

        //  Find and initialize real provider.
        provider = ProviderBootstrap.resolveAndInitialize(
            engine, properties, PageManager.PROP_PAGEPROVIDER, null );
        // Before any index reads the store: a page the active container changes from here on is caught by the
        // standby catch-up's first run.
        bootListing = com.wikantik.ha.PageListingSnapshot.atBoot( provider );

        // A file-based store gets the external-change processing; its watcher thread runs only if enabled
        if( provider instanceof AbstractFileProvider fileProvider ) {
            final int watcherInterval = TextUtil.getIntegerProperty( properties, PROP_WATCHER_INTERVAL, DEFAULT_WATCHER_INTERVAL );
            externalChanges = new PageDirectoryWatcher( engine, watcherInterval, fileProvider, cachingManager );
            externalChanges.setListingRefresher( this::relistExternalChange );
            if( TextUtil.getBooleanProperty( properties, PROP_WATCHER_ENABLED, true ) ) {
                pageDirectoryWatcher = externalChanges;
                pageDirectoryWatcher.start();
                LOG.info( "Page directory watcher started with {}s interval", watcherInterval );
            }
        }
    }

    private Page getPageInfoFromCache( final String name ) throws ProviderException {
        // Sanity check; seems to occur sometimes
        if( name == null ) {
            return null;
        }
        return cachedOrLoaded( CachingManager.CACHE_PAGES, name, () -> provider.getPageInfo( name, PageProvider.LATEST_VERSION ) );
    }

    /** A load from the provider into a cache. */
    @FunctionalInterface
    private interface CacheLoad< T > {
        T get() throws ProviderException;
    }

    /**
     * The cached value of {@code key}, or the value loaded into the cache by {@code load} on a miss.
     *
     * <p>A hit takes no lock, so reads never wait for a write or for the all-pages refresh. A miss loads under the read
     * lock, re-checking the cache first. The writes (put, delete, move) invalidate under the write lock, so a load cannot
     * read the provider before a write and store what it read after the write's invalidation: a deleted page would read as
     * existing, an overwritten one as its old version. An unlocked hit cannot resurrect a deleted page, because the delete
     * evicts the entry under the write lock and no load can store it again afterwards. The write lock holder may take the
     * read lock (putPageText re-populates the cache this way).</p>
     */
    private < T > T cachedOrLoaded( final String cache, final String key, final CacheLoad< T > load ) throws ProviderException {
        final T hit = cachingManager.get( cache, key, () -> null );
        if( hit != null ) {
            return hit;
        }
        rwLock.readLock().lock();
        try {
            return cachingManager.get( cache, key, load::get );
        } finally {
            rwLock.readLock().unlock();
        }
    }


    /**
     *  {@inheritDoc}
     */
    @Override
    public boolean pageExists( final String pageName, final int version ) {
        if( pageName == null ) {
            return false;
        }

        final Page p;
        try {
            p = getPageInfoFromCache( pageName );
        } catch( final ProviderException e ) {
            LOG.info( "Provider failed while trying to check if page exists: {}", pageName );
            return false;
        }

        if( p != null ) {
            final int latestVersion = p.getVersion();
            if( version == latestVersion || version == LATEST_VERSION ) {
                return true;
            }

            return provider.pageExists( pageName, version );
        }

        try {
            return getPageInfo( pageName, version ) != null;
        } catch( final ProviderException e ) {
            LOG.info( "Provider failed while retrieving {}", pageName );
        }

        return false;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public boolean pageExists( final String pageName ) {
        if( pageName == null ) {
            return false;
        }

        final Page p;
        try {
            p = getPageInfoFromCache( pageName );
        } catch( final ProviderException e ) {
            LOG.info( "Provider failed while trying to check if page exists: {}", pageName );
            return false;
        }

        //  A non-null item means the page exists and is cached. Otherwise, if the page cache has room and the page isn't in it,
        //  any missing page must actually be non-existent. Beyond that point we fall through to the provider — we could add
        //  the page to the cache here as well, but in order to understand whether that is a good thing or not we would need
        //  to analyze the JSPWiki calling patterns extensively. Presumably it would be a good thing if pageExists() is called
        //  many times before the first getPageText() is called, and the whole page is cached.
        return p != null
                || ( pages.get() >= cachingManager.info( CachingManager.CACHE_PAGES ).getMaxElementsAllowed()
                        && provider.pageExists( pageName ) );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public String getPageText( final String pageName, final int version ) throws ProviderException {
        if( pageName == null ) {
            return null;
        }

        final String result;
        if( version == PageProvider.LATEST_VERSION ) {
            result = getTextFromCache( pageName );
        } else {
            final Page cachedPage = getPageInfoFromCache( pageName );

            //  Or is this the latest version fetched by version number?
            if( cachedPage != null && cachedPage.getVersion() == version ) {
                result = getTextFromCache( pageName );
            } else {
                result = provider.getPageText( pageName, version );
            }
        }

        return result;
    }

    private String getTextFromCache( final String pageName ) throws ProviderException {
        if( pageName == null ) {
            return null;
        }

        return cachedOrLoaded( CachingManager.CACHE_PAGES_TEXT, pageName, () -> {
            if( pageExists( pageName ) ) {
                return provider.getPageText( pageName, PageProvider.LATEST_VERSION );
            }
            return null;
        } );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void putPageText( final Page page, final String text ) throws ProviderException {
        rwLock.writeLock().lock();
        try {
            // Notify watcher to skip this page (avoid double-processing)
            if( pageDirectoryWatcher != null ) {
                pageDirectoryWatcher.notifyInternalSave( page.getName() );
            }

            provider.putPageText( page, text );
            page.setLastModified( new Date() );

            // Refresh caches properly
            cachingManager.remove( CachingManager.CACHE_PAGES, page.getName() );
            cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, page.getName() );
            cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, page.getName() );

            // Re-populate CACHE_PAGES with a fresh Page object from the underlying provider.
            // Clear the hasMetadata flag so the next getPageInfo call triggers a re-parse
            // with the new content.  We use clearHasMetadata() rather than invalidateMetadata()
            // to preserve provider-set attributes (e.g. CHANGENOTE) that were just written by
            // the underlying provider — only the parse-derived state needs resetting.
            final Page refreshed = getPageInfoFromCache( page.getName() );
            if( refreshed != null ) {
                refreshed.clearHasMetadata();
                listing.put( page.getName(), refreshed );
            }
        } finally {
            rwLock.writeLock().unlock();
        }
        pages.incrementAndGet();
    }

    /**
     * Checks if the all-pages cache has expired based on the configured TTL.
     *
     * @return true if the cache needs to be refreshed
     */
    private boolean isAllPagesCacheExpired() {
        final long lastRefresh = allPagesLastRefresh.get();
        // Never populated, or past TTL.
        return lastRefresh == 0L || ( System.currentTimeMillis() - lastRefresh ) > allPagesTTLMillis;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Collection< Page > getAllPages() throws ProviderException {
        // First, try with read lock (fast path -- cache is valid)
        rwLock.readLock().lock();
        try {
            if ( !isAllPagesCacheExpired() ) {
                return listedPages();
            }
        } finally {
            rwLock.readLock().unlock();
        }

        // Cache expired -- need write lock to refresh
        rwLock.writeLock().lock();
        try {
            // Double-check: another thread may have refreshed while we waited for write lock
            if ( isAllPagesCacheExpired() ) {
                refreshAllPagesCache();
            }
            return listedPages();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /**
     * Every listed page, preferring the per-page cache's (fresher, metadata-bearing) object when it still
     * holds one. Caller must hold either the read or write lock.
     */
    private Collection< Page > listedPages() {
        final Collection< Page > all = new TreeSet<>();
        for( final Map.Entry< String, Page > e : listing.entrySet() ) {
            final Page cachedPage = cachingManager.get( CachingManager.CACHE_PAGES, e.getKey(), () -> null );
            all.add( cachedPage != null ? cachedPage : e.getValue() );
        }
        return all;
    }

    /**
     * Refreshes the all-pages cache from the underlying provider.
     * Caller must hold the write lock.
     *
     * @throws ProviderException if an error occurs fetching from the provider
     */
    private void refreshAllPagesCache() throws ProviderException {
        LOG.debug( "All-pages cache expired or not yet populated, refreshing from provider" );
        final Collection< Page > providerPages = provider.getAllPages();

        // Diff against the provider: only new/changed pages are (re)cached and have their text evicted;
        // pages that vanished are evicted; unchanged pages keep both their Page object and cached text.
        final Set< String > live = new HashSet<>();
        for( final Page page : providerPages ) {
            live.add( page.getName() );
            final Page cached = cachingManager.get( CachingManager.CACHE_PAGES, page.getName(), () -> null );
            if( cached != null && PageRevisions.same( cached, page ) ) {
                continue;
            }
            cachingManager.put( CachingManager.CACHE_PAGES, page.getName(), page );
            if( cached != null ) {
                cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, page.getName() );
                cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, page.getName() );
            }
        }
        final Set< String > known = new HashSet<>( listing.keySet() );
        known.addAll( cachingManager.keys( CachingManager.CACHE_PAGES ) );
        for( final String key : known ) {
            if( !live.contains( key ) ) {
                cachingManager.remove( CachingManager.CACHE_PAGES, key );
                cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, key );
                cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, key );
            }
        }
        listing.keySet().retainAll( live );
        for( final Page page : providerPages ) {
            listing.put( page.getName(), page );
        }
        allPagesLastRefresh.set( System.currentTimeMillis() );
        pages.set( providerPages.size() );

        LOG.debug( "All-pages cache refreshed with {} pages", providerPages.size() );
    }

    /**
     *  {@inheritDoc}
     *
     *  @implNote Served from the cached all-pages collection (refreshed on its TTL and kept current by
     *  saves and the directory watcher) so a change-feed request does not rescan the page store.
     */
    @Override
    public Collection< Page > getAllChangedSince( final Date date ) {
        final Collection< Page > all;
        try {
            all = getAllPages();
        } catch( final ProviderException e ) {
            LOG.warn( "Could not serve getAllChangedSince from the page cache, asking the provider: {}", e.getMessage(), e );
            return provider.getAllChangedSince( date );
        }
        return PageRevisions.changedSince( all, date );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public int getPageCount() throws ProviderException {
        return provider.getPageCount();
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Collection< SearchResult > findPages( final QueryItem[] query ) {
        //  If the provider is a fast searcher, then just pass this request through.
        return provider.findPages( query );
    }

    // Parses the page when it has no metadata yet so that its derived attributes are populated.
    private void refreshMetadata( final Page page ) {
        if( page != null && !page.hasMetadata() ) {
            try {
                final String data = provider.getPageText( page.getName(), page.getVersion() );
                if( data == null ) {
                    return; // no text to read metadata from: the next read tries again
                }
                if( !data.contains( "[{" ) ) {
                    // Only [{ALLOW}]/[{DENY}] and [{SET}] need the markup parse; without them the frontmatter is all
                    // the metadata there is. Spares every first read of a freshly saved page a render-grade parse.
                    FrontmatterParser.parse( data ).metadata().forEach( page::setAttribute );
                    page.setHasMetadata();
                    return;
                }
                final RenderingManager mgr = RenderingSubsystemBridge.fromLegacyEngine( engine ).renderingManager();
                final Context ctx = Wiki.context().create( engine, page );
                final MarkupParser parser = mgr.getParser( ctx, data );

                parser.parse();
                page.setHasMetadata();   // mark parsed so the next getPageInfo cache hit short-circuits
            } catch( final Exception ex ) {
                LOG.warn( "Failed to read the metadata of wikipage {}: {}", page.getName(), ex.getMessage() );
            }
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Page getPageInfo( final String pageName, final int version ) throws ProviderException {
        final Page page = resolvePageInfo( pageName, version );
        refreshMetadata( page );
        return page;
    }

    /**
     *  {@inheritDoc}
     *
     *  <p>Deliberately skips {@link #refreshMetadata(Page)}: the caller only wants
     *  identity/ACL/lastModified (e.g. search-hit viewability filtering), so forcing the full
     *  flexmark parse here just to populate unused frontmatter attributes on every cache hit
     *  is wasted work — see JFR profiling that motivated this method.</p>
     */
    @Override
    public Page getPageInfoNoMetadata( final String pageName, final int version ) throws ProviderException {
        return resolvePageInfo( pageName, version );
    }

    /**
     *  Shared lookup used by both {@link #getPageInfo(String, int)} and
     *  {@link #getPageInfoNoMetadata(String, int)} so the two paths cannot drift; the only
     *  difference between them is whether {@link #refreshMetadata(Page)} runs afterwards.
     */
    private Page resolvePageInfo( final String pageName, final int version ) throws ProviderException {
        final Page page;
        final Page cached = getPageInfoFromCache( pageName );
        final int latestcached = ( cached != null ) ? cached.getVersion() : Integer.MIN_VALUE;
        if( version == PageProvider.LATEST_VERSION || version == latestcached ) {
            page = cached;
        } else {
            // We do not cache old versions.
            page = provider.getPageInfo( pageName, version );
        }
        return page;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public List< Page > getVersionHistory( final String pageName) throws ProviderException {
        if( pageName == null ) {
            return List.of();
        }
        return cachedOrLoaded( CachingManager.CACHE_PAGES_HISTORY, pageName, () -> provider.getVersionHistory( pageName ) );
    }

    /**
     * Gets the provider class name, and cache statistics (misscount and hitcount of page cache and history cache).
     *
     * @return A plain string with all the above-mentioned values.
     */
    @Override
    public String getProviderInfo() {
        rwLock.readLock().lock();
        try {
            final CacheInfo pageCacheInfo = cachingManager.info( CachingManager.CACHE_PAGES );
            final CacheInfo pageHistoryCacheInfo = cachingManager.info( CachingManager.CACHE_PAGES_HISTORY );
            return "Real provider: " + provider.getClass().getName()+
                    ". Page cache hits: " + pageCacheInfo.getHits() +
                    ". Page cache misses: " + pageCacheInfo.getMisses() +
                    ". History cache hits: " + pageHistoryCacheInfo.getHits() +
                    ". History cache misses: " + pageHistoryCacheInfo.getMisses();
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void deleteVersion( final String pageName, final int version ) throws ProviderException {
        rwLock.writeLock().lock();
        try {
            final Page cached = getPageInfoFromCache( pageName );
            final int latestcached = ( cached != null ) ? cached.getVersion() : Integer.MIN_VALUE;

            //  If we have this version cached, remove from cache.
            if( version == PageProvider.LATEST_VERSION || version == latestcached ) {
                cachingManager.remove( CachingManager.CACHE_PAGES, pageName );
                cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, pageName );
            }

            // Register the page in the watcher's guard so the upcoming
            // ENTRY_DELETE event is not logged as an external deletion.
            if( pageDirectoryWatcher != null ) {
                pageDirectoryWatcher.notifyInternalSave( pageName );
            }

            provider.deleteVersion( pageName, version );
            cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, pageName );
            relist( pageName );
        } finally {
            rwLock.writeLock().unlock();
        }
        if( version == PageProvider.LATEST_VERSION ) {
            pages.decrementAndGet();
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void deletePage( final String pageName ) throws ProviderException {
        rwLock.writeLock().lock();
        try {
            cachingManager.put( CachingManager.CACHE_PAGES, pageName, null );
            cachingManager.put( CachingManager.CACHE_PAGES_TEXT, pageName, null );
            cachingManager.put( CachingManager.CACHE_PAGES_HISTORY, pageName, null );

            // Register the page in the watcher's guard so the upcoming
            // ENTRY_DELETE event is not logged as an external deletion.
            if( pageDirectoryWatcher != null ) {
                pageDirectoryWatcher.notifyInternalSave( pageName );
            }

            provider.deletePage( pageName );
            listing.remove( pageName );
        } finally {
            rwLock.writeLock().unlock();
        }
        pages.decrementAndGet();
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void movePage( final String from, final String to ) throws ProviderException {
        rwLock.writeLock().lock();
        try {
            // Both names are about to change on disk (from disappears, to appears) —
            // register both in the watcher's guard so neither is logged as an external event.
            if( pageDirectoryWatcher != null ) {
                pageDirectoryWatcher.notifyInternalSave( from );
                pageDirectoryWatcher.notifyInternalSave( to );
            }

            try {
                provider.movePage( from, to );
            } finally {
                // Clear any cached version of the old page and new page, even when the move failed: a failed move
                // whose undo also failed leaves the disk changed under either name
                cachingManager.remove( CachingManager.CACHE_PAGES, from );
                cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, from );
                cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, from );
                LOG.debug( "Removing to page {} from cache", to );
                cachingManager.remove( CachingManager.CACHE_PAGES, to );
                cachingManager.remove( CachingManager.CACHE_PAGES_TEXT, to );
                cachingManager.remove( CachingManager.CACHE_PAGES_HISTORY, to );
            }
            listing.remove( from );
            relist( to );
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** As {@link #relist}, for a change made outside this provider: takes the write lock and never throws. */
    private void relistExternalChange( final String pageName ) {
        rwLock.writeLock().lock();
        try {
            relist( pageName );
        } catch( final ProviderException e ) {
            LOG.warn( "Could not relist externally changed page {}; it is listed again on the next all-pages refresh: {}",
                    pageName, e.getMessage(), e );
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** Re-reads one page's listing entry after a change made through this provider (absent = unlisted). */
    private void relist( final String pageName ) throws ProviderException {
        final Page now = getPageInfoFromCache( pageName );
        listing.compute( pageName, ( name, old ) -> now );   // a null result removes the entry
    }

    /** {@inheritDoc} */
    @Override
    public boolean keepsHistory() {
        return provider.keepsHistory();
    }

    /**
     *  Returns the actual used provider.
     *
     *  @since 2.0
     *  @return The real provider.
     */
    public PageProvider getRealProvider() {
        return provider;
    }

    /**
     * Returns the page directory watcher, if one is running.
     *
     * @return The page directory watcher, or null if not enabled or not using a file-based provider.
     */
    PageDirectoryWatcher getPageDirectoryWatcher() {
        return pageDirectoryWatcher;
    }

    /**
     * The processing for pages changed outside this container's API: the directory watcher, whose thread runs only
     * when the watcher is enabled. A lease-mode standby's catch-up feeds it the pages the active container changed.
     *
     * @return the processing, or null when the real provider is not file-based
     */
    public PageDirectoryWatcher externalChanges() {
        return externalChanges;
    }

    /**
     * The real provider's page listing taken as this provider started, before any index read the store; null in
     * single mode or when the store could not be listed.
     */
    public com.wikantik.ha.PageListingSnapshot bootListing() {
        return bootListing;
    }

}
