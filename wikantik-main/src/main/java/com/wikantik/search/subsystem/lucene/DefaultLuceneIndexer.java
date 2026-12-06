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
package com.wikantik.search.subsystem.lucene;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.Term;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Page;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Default implementation of {@link LuceneIndexer}.
 *
 * <p>Write side of the LuceneSearchProvider decomposition. Owns the reindex
 * queue ({@link #updates}), per-page document construction, attachment content
 * extraction, and index clearing. All index I/O goes through a shared
 * {@link LuceneIndexStore}: one long-lived writer, each page written with
 * {@code updateDocument} (an atomic replace), one commit per drained batch, and
 * the searcher's reader refreshed by every commit.</p>
 *
 * <p>Synchronisation for all mutating operations is on {@code this} (the
 * indexer's own monitor), preserving the semantics that were previously on
 * {@code LuceneSearchProvider.this}.</p>
 */
public class DefaultLuceneIndexer implements LuceneIndexer {

    private static final Logger LOG = LogManager.getLogger( DefaultLuceneIndexer.class );

    public static final int QUEUE_DEPTH_WARN_THRESHOLD = 1000;

    /** Drains a page may fail in before it is dropped from the queue (a failure of the index itself never counts). */
    static final int MAX_INDEX_ATTEMPTS = LuceneReindexDrain.MAX_INDEX_ATTEMPTS;

    // Lucene field-name constants (public so the facade in a parent package can reference them)
    public static final String LUCENE_ID            = "id";
    public static final String LUCENE_PAGE_CONTENTS = "contents";
    public static final String LUCENE_AUTHOR        = "author";
    public static final String LUCENE_ATTACHMENTS   = "attachment";
    public static final String LUCENE_PAGE_NAME     = "name";
    public static final String LUCENE_PAGE_KEYWORDS = "keywords";
    public static final String LUCENE_PAGE_TAGS     = "tags";
    public static final String LUCENE_PAGE_CLUSTER  = "cluster";
    public static final String LUCENE_PAGE_SUMMARY  = "summary";

    /** Attachment file suffixes eligible for full-text indexing. */
    public static final List<String> SEARCHABLE_FILE_SUFFIXES = List.of(
            ".txt", ".ini", ".xml", ".html", "htm", ".mm", ".htm",
            ".xhtml", ".java", ".c", ".cpp", ".php", ".asm", ".sh",
            ".properties", ".kml", ".gpx", ".loc", ".md", ".xml" );

    private final LuceneIndexStore store;
    private final LuceneIndexLifecycle lifecycle;
    private final PageManager pageManager;
    private final SystemPageRegistry systemPageRegistry;

    /** Builds the Lucene document for a page or attachment; owns the identity and live-value sources. */
    private final LuceneDocumentBuilder documents;

    /** The full reindex and missing-page sweep, which write back through this indexer. */
    private final LuceneIndexSweeper sweeper;

    /**
     * Pending reindex queue — (Page, String) pairs awaiting drain.
     * Injected at construction time so the facade and indexer share the same list
     * instance, allowing test fixtures that access {@code LuceneSearchProvider.updates}
     * via reflection to see items enqueued by {@link #reindexPage}.
     */
    final List<Object[]> updates;

    /** The queue's ordering state and the drain that writes it; shares {@link #updates}. */
    private final LuceneReindexDrain drain;

    /**
     * Constructs a {@code DefaultLuceneIndexer} over a shared index store.
     *
     * @param store              the index store, shared with the searcher so commits refresh its reader
     * @param lifecycle          the shared lifecycle (owns analyzer + stats)
     * @param pageManager        used to read page text and enumerate all pages
     * @param attachmentManager  used to enumerate and stream attachments
     * @param systemPageRegistry used to detect system pages; may be {@code null}
     * @param updates            the shared reindex queue — must be thread-safe
     */
    public DefaultLuceneIndexer( final LuceneIndexStore store,
                                  final LuceneIndexLifecycle lifecycle,
                                  final PageManager pageManager,
                                  final AttachmentManager attachmentManager,
                                  final SystemPageRegistry systemPageRegistry,
                                  final List<Object[]> updates ) {
        this.store = store;
        this.lifecycle = lifecycle;
        this.pageManager = pageManager;
        this.systemPageRegistry = systemPageRegistry;
        this.updates = updates;
        this.drain = new LuceneReindexDrain( this, store, lifecycle, updates );
        this.documents = new LuceneDocumentBuilder( attachmentManager );
        this.sweeper = new LuceneIndexSweeper( this, store, lifecycle, pageManager, attachmentManager );
    }

    /**
     * Convenience constructor for a stand-alone indexer with its own NIO-backed {@link LuceneIndexStore}.
     * Nothing else sees its commits, so a searcher must not be paired with it.
     */
    public DefaultLuceneIndexer( final Supplier<String> directorySupplier,
                                  final LuceneIndexLifecycle lifecycle,
                                  final PageManager pageManager,
                                  final AttachmentManager attachmentManager,
                                  final SystemPageRegistry systemPageRegistry,
                                  final List<Object[]> updates ) {
        this( new LuceneIndexStore( directorySupplier, lifecycle, false ), lifecycle, pageManager,
            attachmentManager, systemPageRegistry, updates );
    }

    /**
     * Supplies the identity service used to index each author's <em>display name</em>. Set once by
     * {@code LuceneSearchProvider}; never needed by the read path.
     */
    public void setPublicIdentitySource( final Supplier< PublicIdentity > source ) {
        documents.setPublicIdentitySource( source );
    }

    /**
     * Supplies the live-values service (resolved on every page indexed: it registers after boot). The analysed
     * body and summary are built from expanded text so a search for {@code 1,100} finds a page whose text says
     * {@code {{wiki:articles|round=100}}}; the stored copies keep the token, and the searcher expands on the way out.
     */
    public void setLiveValuesSource( final Supplier< LiveValues > source ) {
        documents.setLiveValuesSource( source );
    }

    private String dir() {
        return store.path();
    }

    /** {@code true} when the index directory is absent or empty, i.e. there is nothing to read yet. */
    boolean indexDirectoryEmpty() {
        final String path = dir();
        final String[] dirFiles = path == null ? null : new File( path ).list();
        return dirFiles == null || dirFiles.length == 0;
    }

    // -------------------------------------------------------------------------
    // LuceneIndexer interface
    // -------------------------------------------------------------------------

    @Override
    public void reindexPage( final Page page ) {
        if ( page != null ) {
            if ( isSystemPageExcluded( page.getName() ) ) {
                LOG.debug( "Skipping system page '{}' — system pages are not indexed", page.getName() );
                return;
            }
            final String text;
            if ( page instanceof Attachment att ) {
                text = getAttachmentContent( att );
            } else {
                text = pageManager.getPureText( page );
            }
            if ( text != null ) {
                drain.enqueue( page, text );
                LOG.debug( "Scheduling page {} for index update", page.getName() );
            }
        }
    }

    @Override
    public synchronized void pageRemoved( final Page page ) {
        // A save queued (or taken by a running drain) before this delete must not write the page back.
        drain.noteRemoval( page.getName() );
        try {
            store.writer().deleteDocuments( new Term( LUCENE_ID, page.getName() ) );
            store.commit();
        } catch ( final Exception e ) {
            // LOG.error justified: Lucene I/O failure removing a page from the index; search results may be stale until corrected.
            LOG.error( "Unable to remove page '{}' from Lucene index", page.getName(), e );
        }
    }

    @Override
    public synchronized void clearIndex() {
        final String luceneDirectory = dir();
        if ( luceneDirectory == null ) {
            LOG.warn( "clearIndex called before Lucene directory was initialized — nothing to clear" );
            return;
        }
        final File dirFile = new File( luceneDirectory );
        if ( !dirFile.exists() ) {
            return;
        }
        try {
            store.writer().deleteAll();
            store.commit();
            lifecycle.touchLastUpdateInstant();
            LOG.info( "Cleared Lucene index at {}", dirFile.getAbsolutePath() );
        } catch ( final IOException e ) {
            // LOG.error justified: Lucene I/O failure on clearIndex; index may be in inconsistent state; operator action required.
            LOG.error( "Unable to clear Lucene index at {}: {}", dirFile.getAbsolutePath(), e.getMessage(), e );
            throw new IllegalStateException( "unable to clear Lucene index", e );
        }
    }

    @Override
    public int documentCount() {
        if ( indexDirectoryEmpty() ) {
            return 0;
        }
        try ( LuceneIndexStore.ReaderLease lease = store.acquire() ) {
            return lease.reader().numDocs();
        } catch ( final IOException e ) {
            LOG.warn( "Could not read Lucene index for documentCount: {}", e.getMessage(), e );
            return 0;
        }
    }

    /** Counts queued pages plus those the running drain has taken but not yet committed. */
    @Override
    public int getReindexQueueDepth() {
        return drain.depth();
    }

    @Override
    public void doFullLuceneReindex() throws IOException {
        sweeper.doFullLuceneReindex();
    }

    @Override
    public int indexMissingPages() {
        return sweeper.indexMissingPages();
    }

    @Override
    public Set<String> getIndexedPageNames() {
        return sweeper.getIndexedPageNames();
    }

    @Override
    public synchronized boolean updateLuceneIndex( final Page page, final String text ) {
        if ( isSystemPageExcluded( page.getName() ) ) {
            LOG.debug( "Skipping Lucene index update for system page '{}'", page.getName() );
            return false;
        }
        LOG.debug( "Updating Lucene index for page '{}'...", page.getName() );
        try {
            luceneIndexPage( page, text, store.writer() );
            store.commit();
        } catch ( final IOException e ) {
            // LOG.error justified: Lucene I/O failure indexing a page; search results may be stale.
            LOG.error( "Unable to update page '{}' from Lucene index", page.getName(), e );
            return false;
        } catch ( final Exception e ) {
            // LOG.error justified: unexpected Lucene failure; indicates misconfiguration or corruption.
            LOG.error( "Unexpected Lucene exception - please check configuration!", e );
            return false;
        }
        LOG.debug( "Done updating Lucene index for page '{}'.", page.getName() );
        lifecycle.touchLastUpdateInstant();
        return true;
    }

    @Override
    public Document luceneIndexPage( final Page page, final String text, final IndexWriter writer )
            throws IOException {
        final Document doc = documents.build( page, text );
        if ( text == null ) {
            return doc;
        }
        // Replaces any existing document for the page in one atomic operation, so a failure can never
        // leave the page deleted but not re-added. No synchronized( writer ): IndexWriter is thread-safe,
        // and Lucene warns that locking on it can deadlock against its own merge threads.
        writer.updateDocument( new Term( LUCENE_ID, page.getName() ), doc );
        return doc;
    }

    @Override
    public String getAttachmentContent( final String attachmentName, final int version ) {
        return documents.attachmentContent( attachmentName, version );
    }

    @Override
    public String getAttachmentContent( final Attachment att ) {
        return documents.attachmentContent( att );
    }

    @Override
    public boolean isSystemPageExcluded( final String pageName ) {
        return systemPageRegistry != null
                && pageName != null
                && systemPageRegistry.isSystemPage( pageName );
    }

    @Override
    public DrainStats drainUpdateQueue() {
        return drain.drainUpdateQueue();
    }
}
