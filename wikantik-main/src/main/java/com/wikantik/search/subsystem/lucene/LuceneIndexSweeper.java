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

import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.WikiProvider;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.util.Bits;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_ID;

/**
 * The bulk side of indexing: the full reindex of an empty directory and the sweep that adds pages and
 * attachments the index lacks, plus the read of which pages the index currently holds.
 *
 * <p>Split from {@link DefaultLuceneIndexer} so the per-page queue and commit machinery is not entangled
 * with the startup passes. Stateless apart from the services it reads; every write goes back through the
 * owning indexer ({@code luceneIndexPage}) and the shared {@link LuceneIndexStore}, and each pass commits
 * once.</p>
 */
final class LuceneIndexSweeper {

    private static final Logger LOG = LogManager.getLogger( DefaultLuceneIndexer.class );

    private final DefaultLuceneIndexer owner;
    private final LuceneIndexStore store;
    private final LuceneIndexLifecycle lifecycle;
    private final PageManager pageManager;
    private final AttachmentManager attachmentManager;

    LuceneIndexSweeper( final DefaultLuceneIndexer owner, final LuceneIndexStore store,
                        final LuceneIndexLifecycle lifecycle, final PageManager pageManager,
                        final AttachmentManager attachmentManager ) {
        this.owner = owner;
        this.store = store;
        this.lifecycle = lifecycle;
        this.pageManager = pageManager;
        this.attachmentManager = attachmentManager;
    }

    /**
     * Indexes every page and attachment when the index directory is empty, otherwise only what is missing
     * ({@link #indexMissingPages()}). Index I/O failures are logged and swallowed; a page-provider failure
     * is rethrown as {@link IllegalArgumentException}.
     */
    void doFullLuceneReindex() throws IOException {
        final File dirFile = new File( store.path() );
        if ( !dirFile.exists() && !dirFile.mkdirs() ) {
            LOG.warn( "Failed to create Lucene directory: {}", dirFile.getAbsolutePath() );
        }
        final String[] filelist = dirFile.list();
        if ( filelist == null ) {
            throw new IOException( "Invalid Lucene directory: cannot produce listing: "
                                   + dirFile.getAbsolutePath() );
        }

        try {
            if ( filelist.length == 0 ) {
                final Date start = new Date();
                LOG.info( "Starting Lucene reindexing, this can take a couple of minutes..." );

                indexAllPagesAndAttachments( store.writer() );
                store.commit();

                final Date end = new Date();
                LOG.info( "Full Lucene index finished in {} milliseconds.", end.getTime() - start.getTime() );
                lifecycle.touchLastUpdateInstant();
            } else {
                LOG.info( "Lucene index exists, checking for missing pages..." );
                indexMissingPages();
            }
        } catch ( final IOException e ) {
            // LOG.error justified: Lucene index directory I/O failure at startup; search will be unavailable until resolved.
            LOG.error( "Problem while creating Lucene index - not using Lucene.", e );
        } catch ( final ProviderException e ) {
            // LOG.error justified: page provider unavailable during initial reindex; wiki cannot start cleanly.
            LOG.error( "Problem reading pages while creating Lucene index (JSPWiki won't start.)", e );
            throw new IllegalArgumentException( "unable to create Lucene index", e );
        } catch ( final Exception e ) {
            // LOG.error justified: unexpected failure starting Lucene; search will be disabled.
            LOG.error( "Unable to start lucene", e );
        }
    }

    /**
     *  Indexes every page and attachment from scratch into {@code writer} (the empty-directory
     *  path of a full reindex). Split out of {@link #doFullLuceneReindex()} to keep that
     *  method's complexity in check.
     */
    private void indexAllPagesAndAttachments( final IndexWriter writer ) throws ProviderException {
        long pagesIndexed = 0L;
        long systemPagesSkipped = 0L;
        final Collection<Page> allPages = pageManager.getAllPages();
        for ( final Page page : allPages ) {
            if ( owner.isSystemPageExcluded( page.getName() ) ) {
                systemPagesSkipped++;
                continue;
            }
            try {
                final String text = pageManager.getPageText(
                        page.getName(), WikiProvider.LATEST_VERSION );
                owner.luceneIndexPage( page, text, writer );
                pagesIndexed++;
            } catch ( final IOException | ProviderException e ) {
                // An unreadable page file is skipped, not fatal: one bad file must not stop the index (BH-A1)
                LOG.warn( "Unable to index page {}, continuing to next ", page.getName(), e );
            }
        }
        LOG.info( "Indexed {} pages ({} system pages skipped)", pagesIndexed, systemPagesSkipped );

        long attachmentsIndexed = 0L;
        final Collection<Attachment> allAttachments = attachmentManager.getAllAttachments();
        for ( final Attachment att : allAttachments ) {
            try {
                final String text = owner.getAttachmentContent( att.getName(), WikiProvider.LATEST_VERSION );
                owner.luceneIndexPage( att, text, writer );
                attachmentsIndexed++;
            } catch ( final IOException e ) {
                LOG.warn( "Unable to index attachment {}, continuing to next", att.getName(), e );
            }
        }
        LOG.info( "Indexed {} attachments", attachmentsIndexed );
    }

    /** Writes the pages and attachments the index lacks and commits once; returns how many pages (not attachments) were added. */
    int indexMissingPages() {
        if ( owner.indexDirectoryEmpty() ) {
            LOG.debug( "No Lucene index exists, skipping missing page check" );
            return 0;
        }

        int pagesIndexed = 0;
        try {
            final Set<String> indexedPages = getIndexedPageNames();
            final Collection<Page> allPages = pageManager.getAllPages();
            final List<Page> missingPages = computeMissingPages( allPages, indexedPages );

            logMissingPageSweepResult( allPages, indexedPages, missingPages );

            int missingPagesWritten = 0;
            if ( !missingPages.isEmpty() ) {
                LOG.info( "Found {} pages missing from Lucene index, indexing...", missingPages.size() );
                missingPagesWritten = indexMissingPagesToDisk( missingPages );
            }

            final Collection<Attachment> allAttachments = attachmentManager.getAllAttachments();
            final List<Attachment> missingAttachments = allAttachments.stream()
                    .filter( att -> !indexedPages.contains( att.getName() ) )
                    .toList();

            int attachmentsWritten = 0;
            if ( !missingAttachments.isEmpty() ) {
                LOG.info( "Found {} attachments missing from Lucene index, indexing...",
                          missingAttachments.size() );
                attachmentsWritten = indexMissingAttachmentsToDisk( missingAttachments );
            }
            // One commit for the whole sweep — pages and attachments alike.
            if ( missingPagesWritten + attachmentsWritten > 0 ) {
                store.commit();
            }
            pagesIndexed = missingPagesWritten;
        } catch ( final ProviderException e ) {
            // LOG.error justified: page provider failure during missing-page sweep; index may be incomplete.
            LOG.error( "Error reading pages while checking for missing Lucene entries", e );
        } catch ( final IOException e ) {
            // LOG.error justified: Lucene write failure during missing-page sweep; index may be incomplete.
            LOG.error( "Error writing to Lucene index while indexing missing pages", e );
        }

        return pagesIndexed;
    }

    /** Filters {@code allPages} down to those absent from {@code indexedPages}, excluding system pages. */
    private List<Page> computeMissingPages( final Collection<Page> allPages, final Set<String> indexedPages ) {
        return allPages.stream()
                .filter( page -> !indexedPages.contains( page.getName() ) )
                .filter( page -> {
                    if ( owner.isSystemPageExcluded( page.getName() ) ) {
                        LOG.debug( "Skipping system page '{}' during missing-page sweep", page.getName() );
                        return false;
                    }
                    return true;
                } )
                .toList();
    }

    /**
     *  Logs the outcome of a missing-page sweep. Always reports the comparison, even
     *  (especially) when it found nothing. Logging only in the "found something" case made
     *  "swept and everything was present" and "compared an empty page list and therefore
     *  could not find anything" produce identical output: silence. A page that is missing
     *  from the index AND absent from the enumeration the sweep compares against is invisible
     *  forever — it is never re-indexed, and the boot log gives an operator nothing to go on.
     *  Observed in production as a 33 KB page that served fine at /wiki/ while a term unique
     *  to it returned zero BM25 matches.
     */
    private void logMissingPageSweepResult( final Collection<Page> allPages, final Set<String> indexedPages, final List<Page> missingPages ) {
        if ( allPages.isEmpty() && !indexedPages.isEmpty() ) {
            LOG.warn( "Lucene missing-page sweep compared an EMPTY page list against {} indexed "
                    + "documents — the sweep proved nothing and no page can have been found "
                    + "missing. The page provider likely had not enumerated yet.",
                indexedPages.size() );
        } else {
            // The document count covers attachments as well as pages, so it is legitimately
            // larger than the page count — it is here to be compared against ITSELF across
            // restarts, not against the page count.
            LOG.info( "Lucene missing-page sweep: {} pages enumerated, {} documents in index "
                    + "(pages + attachments), {} pages missing",
                allPages.size(), indexedPages.size(), missingPages.size() );
        }
    }

    /** Writes {@code missingPages} through the shared writer (uncommitted), returning the count written. */
    private int indexMissingPagesToDisk( final List<Page> missingPages ) throws IOException, ProviderException {
        final IndexWriter writer = store.writer();
        int pagesIndexed = 0;
        for ( final Page page : missingPages ) {
            try {
                final String text = pageManager.getPageText(
                        page.getName(), WikiProvider.LATEST_VERSION );
                owner.luceneIndexPage( page, text, writer );
                pagesIndexed++;
                LOG.debug( "Indexed missing page: {}", page.getName() );
            } catch ( final IOException | ProviderException e ) {
                // An unreadable page file is skipped, not fatal: one bad file must not stop the sweep (BH-A1)
                LOG.warn( "Unable to index missing page {}", page.getName(), e );
            }
        }
        LOG.info( "Indexed {} missing pages", pagesIndexed );
        return pagesIndexed;
    }

    /** Writes {@code missingAttachments} through the shared writer (uncommitted), returning the count written. */
    private int indexMissingAttachmentsToDisk( final List<Attachment> missingAttachments ) throws IOException {
        final IndexWriter writer = store.writer();
        int attachmentsIndexed = 0;
        for ( final Attachment att : missingAttachments ) {
            try {
                final String text = owner.getAttachmentContent(
                        att.getName(), WikiProvider.LATEST_VERSION );
                owner.luceneIndexPage( att, text, writer );
                attachmentsIndexed++;
                LOG.debug( "Indexed missing attachment: {}", att.getName() );
            } catch ( final IOException e ) {
                LOG.warn( "Unable to index missing attachment {}", att.getName(), e );
            }
        }
        LOG.info( "Indexed {} missing attachments", attachmentsIndexed );
        return attachmentsIndexed;
    }

    Set<String> getIndexedPageNames() {
        final Set<String> indexedPages = new HashSet<>();
        if ( owner.indexDirectoryEmpty() ) {
            return indexedPages;
        }
        try ( LuceneIndexStore.ReaderLease lease = store.acquire() ) {
            // Walk each leaf and honour liveDocs. A deleted document keeps its stored
            // fields on disk until a merge reclaims the segment, so a reader.maxDoc()
            // scan still reads back the deleted page's id and reports it as indexed.
            // The missing-page sweep would then never re-index a page the searcher
            // (which honours liveDocs) can no longer match — it stays invisible to
            // search indefinitely while the sweep logs "0 pages missing".
            for ( final LeafReaderContext leafContext : lease.reader().leaves() ) {
                final LeafReader leaf = leafContext.reader();
                final Bits liveDocs = leaf.getLiveDocs();
                final StoredFields storedFields = leaf.storedFields();
                for ( int i = 0; i < leaf.maxDoc(); i++ ) {
                    if ( liveDocs != null && !liveDocs.get( i ) ) {
                        continue;
                    }
                    final String pageName = storedFields.document( i ).get( LUCENE_ID );
                    if ( pageName != null ) {
                        indexedPages.add( pageName );
                    }
                }
            }
            LOG.debug( "Found {} live pages in Lucene index", indexedPages.size() );
        } catch ( final IOException e ) {
            LOG.warn( "Could not read Lucene index to get indexed page names", e );
        }
        return indexedPages;
    }
}
