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
package com.wikantik.search.embedding;

import com.wikantik.api.livevalues.LiveValues;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * The run loops of {@link EmbeddingIndexService}: the keyset-paged backfill/reconcile drain and the
 * all-or-nothing re-embed of a small chunk set. Orchestrates {@link EmbeddingRowStore} (SQL),
 * {@link EmbeddingStager} (batching) and {@link ChunkEmbedder} (retry policy); holds no per-run state
 * itself, so one instance serves concurrent runs.
 *
 * <p>Invariant: no connection is held while the embedding backend is called; a drain commits every
 * {@code commitBatchSize} rows so an interrupted run keeps its completed work, while a chunk-set
 * re-embed writes once at the end.</p>
 */
final class EmbeddingRunner {

    // Kept as the service's logger name: operators grep logs by it.
    private static final Logger LOG = LogManager.getLogger( EmbeddingIndexService.class );

    private final EmbeddingRowStore store;
    private final ChunkEmbedder embedder;
    private final int batchSize;
    private final Function< String, EmbeddingTextBuilder.PageContext > contextResolver;
    private final Supplier< LiveValues > liveValues;
    /** Rows to accumulate before committing; see {@link EmbeddingIndexService#DEFAULT_COMMIT_BATCH_SIZE}. */
    private final int commitBatchSize;

    /** Rows between INFO progress lines in {@link #drain}. */
    private static final int PROGRESS_LOG_STEP_ROWS = 200;

    /**
     * Rows read per short keyset-paged read in {@link #drain}; no connection is held while embedding.
     * Only {@link EmbeddingIndexService}'s test hook changes it, before any run starts.
     */
    private int readPageSize = EmbeddingIndexService.DEFAULT_READ_PAGE_SIZE;

    EmbeddingRunner( final EmbeddingRowStore store, final ChunkEmbedder embedder, final int batchSize,
                     final Function< String, EmbeddingTextBuilder.PageContext > contextResolver,
                     final Supplier< LiveValues > liveValues, final int commitBatchSize ) {
        this.store = store;
        this.embedder = embedder;
        this.batchSize = batchSize;
        this.contextResolver = contextResolver;
        this.liveValues = liveValues;
        this.commitBatchSize = commitBatchSize;
    }

    /** Sets {@link #readPageSize}; call before the first run, the field is not synchronised. */
    void setReadPageSize( final int rows ) {
        this.readPageSize = rows;
    }

    private EmbeddingStager newStager( final int pendingCapacity ) {
        return new EmbeddingStager( embedder, batchSize, contextResolver, liveValues, pendingCapacity );
    }

    /**
     * Shared drain loop for {@link EmbeddingIndexService#indexAll} and {@link EmbeddingIndexService#indexStale}: reads {@code selectSql} in
     * keyset-paged short reads of {@link #readPageSize} rows (each releases its connection before
     * anything is embedded), embeds in {@link #batchSize}-sized chunks with no connection held, and
     * periodically commits the embedded rows through their own short {@link com.wikantik.jdbc.Jdbc#inTransaction} every
     * {@link #commitBatchSize} rows (plus a final flush for whatever remains) so an interrupted run
     * keeps its completed work. The cursor is {@code (page_name, chunk_index)}, so rows committed
     * mid-run (which drop out of the stale predicate) never shift later pages.
     */
    int drain( final String modelCode, final String selectSql, final boolean modelBound,
                           final IntConsumer onBatchFlushed, final String opName, final String progressLabel ) {
        final int[] upserted = { 0 };
        final EmbeddingStager stager = newStager( commitBatchSize );
        try {
            final int[] progressThreshold = { PROGRESS_LOG_STEP_ROWS };
            String cursorPage = EmbeddingRowStore.CURSOR_START_PAGE;
            int cursorIndex = EmbeddingRowStore.CURSOR_START_INDEX;

            while ( true ) {
                final List< EmbeddingRowStore.ChunkRow > rows = store.readChunkPage( modelCode, selectSql, modelBound,
                    cursorPage, cursorIndex, readPageSize );
                if ( rows.isEmpty() ) {
                    break;
                }
                for ( final EmbeddingRowStore.ChunkRow row : rows ) {
                    final int staged = stager.add( row );
                    if ( staged > 0 ) {
                        upserted[ 0 ] += staged;
                        fireProgress( onBatchFlushed, upserted[ 0 ] );
                        maybeLogProgress( progressLabel, modelCode, upserted[ 0 ], progressThreshold );
                        if ( stager.pendingSize() >= commitBatchSize ) {
                            stager.commit( store, modelCode );
                        }
                    }
                }
                final EmbeddingRowStore.ChunkRow last = rows.get( rows.size() - 1 );
                cursorPage = last.pageName();
                cursorIndex = last.chunkIndex();
                if ( rows.size() < readPageSize ) {
                    break;
                }
            }
            if ( stager.hasOpenBatch() ) {
                upserted[ 0 ] += stager.flushOpenBatch();
                fireProgress( onBatchFlushed, upserted[ 0 ] );
                maybeLogProgress( progressLabel, modelCode, upserted[ 0 ], progressThreshold );
            }
            if ( stager.pendingSize() > 0 ) {
                stager.commit( store, modelCode );
            }
        } catch ( final SQLException e ) {
            // Without the statement: a batch failure quotes the whole batch SQL, vectors included.
            final SQLException safe = EmbeddingWriteFailures.withoutStatement( e );
            LOG.warn( "{} stopped; uncommitted tail dropped (model={}, staged={}, sqlState={}): {}",
                opName, modelCode, upserted[ 0 ], safe.getSQLState(), safe.getMessage(), safe );
            throw new RuntimeException( opName + " failed for " + modelCode, safe );
        } catch ( final RuntimeException e ) {
            LOG.warn( "{} stopped on runtime error; uncommitted tail dropped (model={}, staged={}): {}",
                opName, modelCode, upserted[ 0 ], e.getMessage(), e );
            throw e;
        }
        LOG.info( "Embedding {} complete: model={} upserted={}", opName, modelCode, upserted[ 0 ] );
        return upserted[ 0 ];
    }

    private static void fireProgress( final IntConsumer cb, final int upserted ) {
        if ( cb == null ) {
            return;
        }
        try {
            cb.accept( upserted );
        } catch( final RuntimeException e ) {
            LOG.warn( "indexAll progress callback failed (upserted={}): {}", upserted, e.getMessage(), e );
        }
    }

    private static void maybeLogProgress( final String progressLabel, final String modelCode,
                                          final int upserted, final int[] progressThreshold ) {
        if ( upserted >= progressThreshold[ 0 ] ) {
            LOG.info( "  {}: {} rows committed so far (model={})", progressLabel, upserted, modelCode );
            progressThreshold[ 0 ] += PROGRESS_LOG_STEP_ROWS;
        }
    }

    int reEmbed( final Collection< UUID > chunkIds, final String modelCode ) {
        if ( chunkIds == null || chunkIds.isEmpty() ) {
            return 0;
        }
        final int[] upserted = { 0 };
        List< EmbeddingRowStore.ChunkRow > rows = List.of();
        try {
            final UUID[] idArray = chunkIds.toArray( UUID[]::new );
            rows = store.readChunksByIds( idArray );
            final EmbeddingStager stager = newStager( 0 );

            // Embed everything with no connection held, then write once: all-or-nothing for the page.
            for ( final EmbeddingRowStore.ChunkRow row : rows ) {
                upserted[ 0 ] += stager.add( row );
            }
            if ( stager.hasOpenBatch() ) {
                upserted[ 0 ] += stager.flushOpenBatch();
            }
            if ( stager.pendingSize() > 0 ) {
                stager.commit( store, modelCode );
            }
        } catch ( final SQLException e ) {
            throw rolledBack( e, EmbeddingWriteFailures.pages( rows ), chunkIds.size(), modelCode );
        } catch ( final RuntimeException e ) {
            LOG.warn( "indexChunks rolled back on runtime error (page={}, chunks={}, model={}): {}",
                EmbeddingWriteFailures.pages( rows ), chunkIds.size(), modelCode, e.getMessage(), e );
            throw e;
        }
        return upserted[ 0 ];
    }

    /**
     * Logs a failed chunk-set write and returns the exception to throw. Never logs the vector or the batch SQL. The
     * benign race, a newer save of the page deleting these chunks while their vectors were computed (the upsert then
     * fails its {@code chunk_id} foreign key), is one INFO line with no stack trace; anything else is a WARN with
     * its stack trace.
     */
    private static RuntimeException rolledBack( final SQLException e, final String pages, final int chunks,
                                                final String modelCode ) {
        final String sqlState = EmbeddingWriteFailures.sqlState( e );
        if ( EmbeddingWriteFailures.chunksReplaced( e ) ) {
            LOG.info( "indexChunks skipped: a newer save replaced the chunks before their embeddings were written "
                + "(page={}, chunks={}, model={}, sqlState={})", pages, chunks, modelCode, sqlState );
            return new EmbeddingIndexService.ChunksReplacedException( "indexChunks superseded for page " + pages );
        }
        final SQLException safe = EmbeddingWriteFailures.withoutStatement( e );
        LOG.warn( "indexChunks rolled back (page={}, chunks={}, model={}, sqlState={}): {}",
            pages, chunks, modelCode, sqlState, safe.getMessage(), safe );
        return new RuntimeException( "indexChunks failed for " + modelCode + " (page=" + pages + ", sqlState="
            + sqlState + ")", safe );
    }
}
