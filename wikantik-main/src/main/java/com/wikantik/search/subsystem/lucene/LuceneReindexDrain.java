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

import com.wikantik.api.core.Page;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.index.IndexWriter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The pending reindex queue and its drain: queue ordering against deletes, taking a batch, writing it through
 * the shared writer, committing once, and re-queueing or dropping pages that failed.
 *
 * <p>Split from {@link DefaultLuceneIndexer}. The queue list is the one the indexer (and, through it,
 * {@code LuceneSearchProvider.updates}) shares, and every queue field is guarded by it. A drain runs
 * under the owning indexer's monitor, so it stays mutually exclusive with {@code pageRemoved},
 * {@code clearIndex} and {@code updateLuceneIndex}.</p>
 */
final class LuceneReindexDrain {

    private static final Logger LOG = LogManager.getLogger( DefaultLuceneIndexer.class );

    /** Drains a page may fail in before it is dropped from the queue (a failure of the index itself never counts). */
    static final int MAX_INDEX_ATTEMPTS = 3;

    private final DefaultLuceneIndexer owner;
    private final LuceneIndexStore store;
    private final LuceneIndexLifecycle lifecycle;
    /**
     * The shared queue. Each entry is {@code { Page page, String text, Long sequence }}: the page to write, its text
     * at enqueue time, and its position in the save/removal order (see {@link #sequence}). Tests inject entries by
     * reflection, so the {@code Object[]} shape is a contract.
     */
    private final List<Object[]> updates;

    /** Pages taken off {@link #updates} by the running drain and not yet committed. Guarded by {@link #updates}. */
    private int inFlight;

    /** Orders saves and deletes: each queued save and each removal takes the next value. Guarded by {@link #updates}. */
    private long sequence;

    /**
     * The sequence value of each page's latest removal, kept only while saves are queued or in flight; a queued save
     * older than its page's removal is skipped by the drain. Guarded by {@link #updates}.
     */
    private final Map< String, Long > removedAt = new HashMap<>();

    /** Failed drains per page name, for the {@link #MAX_INDEX_ATTEMPTS} bound. Guarded by the owning indexer's monitor. */
    private final Map< String, Integer > failedAttempts = new HashMap<>();

    LuceneReindexDrain( final DefaultLuceneIndexer owner, final LuceneIndexStore store,
                        final LuceneIndexLifecycle lifecycle, final List<Object[]> updates ) {
        this.owner = owner;
        this.store = store;
        this.lifecycle = lifecycle;
        this.updates = updates;
    }

    /** Queues a save of {@code page} with its text, ordered after every earlier save and removal. */
    void enqueue( final Page page, final String text ) {
        synchronized ( updates ) {
            updates.add( new Object[]{ page, text, ++sequence } );
        }
    }

    /** Records a removal so a save queued (or taken by a running drain) before it is not written back. */
    void noteRemoval( final String pageName ) {
        synchronized ( updates ) {
            if ( !updates.isEmpty() || inFlight > 0 ) {
                removedAt.put( pageName, ++sequence );
            }
        }
    }

    /** Counts queued pages plus those the running drain has taken but not yet committed. */
    int depth() {
        synchronized ( updates ) {
            return updates.size() + inFlight;
        }
    }

    /**
     * Takes the whole queue as one batch, writes each page through the shared writer and commits once.
     * Pages that failed stay queued for the next drain: a page that failed on its own for up to
     * {@link #MAX_INDEX_ATTEMPTS} drains, and every uncommitted page when the index itself failed.
     */
    LuceneIndexer.DrainStats drainUpdateQueue() {
        final List<Object[]> batch = takeQueuedBatch();
        if ( batch.size() >= DefaultLuceneIndexer.QUEUE_DEPTH_WARN_THRESHOLD ) {
            LOG.warn( "Lucene reindex queue depth {} has reached threshold {} — sustained backpressure; search results may lag",
                      batch.size(), DefaultLuceneIndexer.QUEUE_DEPTH_WARN_THRESHOLD );
        }
        if ( batch.isEmpty() ) {
            return new LuceneIndexer.DrainStats( 0, 0, 0, 0 );
        }
        final List<Object[]> retry = new ArrayList<>();
        try {
            return indexBatch( batch, retry );
        } finally {
            requeue( retry, batch.size() );
        }
    }

    /** Moves the whole queue into a local batch at once; the pages count as in flight until {@link #requeue}. */
    private List<Object[]> takeQueuedBatch() {
        synchronized ( updates ) {
            final List<Object[]> batch = new ArrayList<>( updates );
            updates.clear();
            inFlight += batch.size();
            return batch;
        }
    }

    private LuceneIndexer.DrainStats indexBatch( final List<Object[]> batch, final List<Object[]> retry ) {
        synchronized ( owner ) {
            return indexBatchLocked( batch, retry );
        }
    }

    /** The body of {@link #indexBatch}; runs under the owning indexer's monitor. */
    private LuceneIndexer.DrainStats indexBatchLocked( final List<Object[]> batch, final List<Object[]> retry ) {
        final List<Object[]> toWrite = new ArrayList<>( batch.size() );
        for ( final Object[] item : batch ) {
            if ( owner.isSystemPageExcluded( pageOf( item ).getName() ) ) {
                LOG.debug( "Drain loop skipping system page '{}'", pageOf( item ).getName() );
            } else if ( deletedSinceQueued( item ) ) {
                LOG.debug( "Drain loop skipping '{}': the page was deleted after its save was queued", pageOf( item ).getName() );
            } else {
                toWrite.add( item );
            }
        }
        final int skipped = batch.size() - toWrite.size();
        final int indexed = toWrite.isEmpty() ? 0 : writeAndCommit( toWrite, batch.size(), retry );
        final int failed = toWrite.size() - indexed;
        LOG.info( "Reindex complete: {} pages indexed, {} failed, {} skipped out of {} total",
                  indexed, failed, skipped, batch.size() );
        return new LuceneIndexer.DrainStats( batch.size(), indexed, skipped, failed );
    }

    /** Writes {@code toWrite} and commits once; returns the number committed, adding what to try again to {@code retry}. */
    private int writeAndCommit( final List<Object[]> toWrite, final int totalQueued, final List<Object[]> retry ) {
        final IndexWriter writer;
        try {
            writer = store.writer();
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Cannot open the Lucene index writer; {} pages stay queued: {}", toWrite.size(), e.getMessage(), e );
            retry.addAll( toWrite );
            return 0;
        }
        final List<Object[]> written = new ArrayList<>( toWrite.size() );
        for ( int i = 0; i < toWrite.size(); i++ ) {
            final Object[] item = toWrite.get( i );
            final Exception failure = writeQueuedPage( item, writer );
            if ( failure == null ) {
                written.add( item );
            } else if ( writer.isOpen() ) {
                retryOrDrop( item, failure, retry );
            } else {
                // Lucene closed the writer after a tragic failure; nothing written in this batch will commit.
                LOG.warn( "Lucene index writer closed while indexing '{}'; {} pages stay queued: {}",
                          pageOf( item ).getName(), toWrite.size() - i, failure.getMessage(), failure );
                retry.addAll( toWrite.subList( i, toWrite.size() ) );
                break;
            }
            if ( ( i + 1 ) % 100 == 0 ) {
                LOG.info( "Reindex progress: {}/{} pages written ({} failed so far)", i + 1, totalQueued, i + 1 - written.size() );
            }
        }
        return commitWritten( written, retry );
    }

    /** @return {@code null} when the page was written, else the failure */
    private Exception writeQueuedPage( final Object[] item, final IndexWriter writer ) {
        try {
            owner.luceneIndexPage( pageOf( item ), ( String ) item[ 1 ], writer );
            return null;
        } catch ( final IOException | RuntimeException e ) {
            // The drain logs it (WARN per retry, ERROR on drop); this only hands it over.
            LOG.debug( "Indexing '{}' failed; handing the failure to the drain", pageOf( item ).getName(), e );
            return e;
        }
    }

    private int commitWritten( final List<Object[]> written, final List<Object[]> retry ) {
        if ( written.isEmpty() ) {
            return 0;
        }
        try {
            store.commit();
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene commit of {} pages failed; they stay queued: {}", written.size(), e.getMessage(), e );
            retry.addAll( written );
            return 0;
        }
        if ( !failedAttempts.isEmpty() ) {
            written.forEach( item -> failedAttempts.remove( pageOf( item ).getName() ) );
        }
        lifecycle.touchLastUpdateInstant();
        return written.size();
    }

    /** Re-queues a page that failed on its own until it has failed {@link #MAX_INDEX_ATTEMPTS} drains. */
    private void retryOrDrop( final Object[] item, final Exception failure, final List<Object[]> retry ) {
        final String name = pageOf( item ).getName();
        final int attempts = failedAttempts.merge( name, 1, Integer::sum );
        if ( attempts < MAX_INDEX_ATTEMPTS ) {
            LOG.warn( "Unable to index page '{}' (attempt {} of {}); it stays queued: {}",
                      name, attempts, MAX_INDEX_ATTEMPTS, failure.getMessage(), failure );
            retry.add( item );
        } else {
            failedAttempts.remove( name );
            // LOG.error justified: the update is abandoned; search keeps the page's previously indexed version until it is saved again.
            LOG.error( "Unable to index page '{}' after {} attempts; dropping the update — search keeps its previously "
                       + "indexed version until the page is saved again", name, attempts, failure );
        }
    }

    /** Puts {@code retry} back on the queue, except pages a newer save has queued again meanwhile, and ends the batch's in-flight count. */
    private void requeue( final List<Object[]> retry, final int batchSize ) {
        synchronized ( updates ) {
            for ( final Object[] item : retry ) {
                final String name = pageOf( item ).getName();
                if ( updates.stream().noneMatch( queued -> name.equals( pageOf( queued ).getName() ) ) ) {
                    updates.add( item );
                }
            }
            inFlight -= batchSize;
            if ( updates.isEmpty() && inFlight == 0 ) {
                removedAt.clear();
            }
        }
    }

    /**
     * True when the page was removed after this save was queued. Without this check the save would be written
     * after {@link #pageRemoved} had already removed the document, putting the deleted page back into the index
     * until a search tripped over it. It compares queue order instead of asking the page store whether the page
     * exists, because the store reports a transient failure as "absent" and a real save would be dropped. A save
     * queued after the removal (the page was recreated) is newer and is written.
     */
    private boolean deletedSinceQueued( final Object[] item ) {
        final long queuedAt = item.length > 2 && item[ 2 ] instanceof Long l ? l : 0L;
        synchronized ( updates ) {
            final Long removed = removedAt.get( pageOf( item ).getName() );
            return removed != null && removed > queuedAt;
        }
    }

    private static Page pageOf( final Object[] item ) {
        return ( Page ) item[ 0 ];
    }
}
