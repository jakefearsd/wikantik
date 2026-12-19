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

import com.wikantik.jdbc.Jdbc;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * Production data-layer for dense-vector embeddings of
 * {@code kg_content_chunks} rows. Writes to {@code content_chunk_embeddings}
 * (V009) via idempotent upserts so both full rebuilds and incremental page
 * saves converge on the same invariant.
 *
 * <p>The batch-with-per-item-fallback pattern is lifted directly from
 * {@code ExperimentIndexer} (retrieval-experiment harness, test scope): when a
 * batch call to the embedding backend fails (the concrete reason we saw in the
 * offline harness was bge-m3 returning HTTP 500 with NaN in the response for
 * specific inputs — deterministic per input), we retry item-by-item. Items that
 * still fail individually are <em>skipped</em> rather than failed: a poisoned
 * chunk must not cap the indexer at that point. The skip is logged.</p>
 *
 * <p>Construction takes a {@link DataSource} and a concrete
 * {@link TextEmbeddingClient} — no static wiring, no factory lookups. This
 * makes the class trivially testable with a mock client and a live JDBC
 * container.</p>
 *
 * <p>All database access goes through {@link Jdbc}, and no connection is ever held
 * while the embedding backend is called (its HTTP retries and backoff can last
 * minutes). The full-corpus rebuild ({@link #indexAll}) and stale-reconcile
 * ({@link #indexStale}) paths read the candidate set in short keyset-paged reads
 * (each returns its connection), embed the page of rows, and flush every
 * {@value #DEFAULT_COMMIT_BATCH_SIZE} embedded rows through their own short
 * {@link Jdbc#inTransaction} so an interrupted run keeps whatever it already
 * finished. {@link #indexChunks} re-embeds a small, caller-supplied chunk set:
 * it reads, embeds everything, then writes in one short transaction, so an
 * embed failure never leaves a half-written page.</p>
 */
public class EmbeddingIndexService {

    private static final Logger LOG = LogManager.getLogger( EmbeddingIndexService.class );

    /** Default batch size matches {@code EmbeddingConfig.DEFAULT_BATCH_SIZE}. */
    public static final int DEFAULT_BATCH_SIZE = 32;

    /**
     * Rows committed per transaction during a backfill. Default 256 — eight
     * {@link #DEFAULT_BATCH_SIZE} batches, so commits land on batch boundaries.
     *
     * <p>Sized against inference cost, not commit cost: on a CPU-only embedder a
     * chunk takes on the order of half a second, so 256 rows is minutes of work
     * while the commit itself is sub-millisecond. That bounds what an interrupted
     * run loses to a few minutes instead of the entire corpus, and the commit
     * overhead stays four orders of magnitude below the embedding time.</p>
     */
    public static final int DEFAULT_COMMIT_BATCH_SIZE = 256;

    /** Rows fetched per short read in the full/stale drain; bounds memory and the read's duration. */
    static final int DEFAULT_READ_PAGE_SIZE = 500;

    /**
     * Snapshot row surfaced by {@link #status(String)} so admin endpoints can
     * report indexing progress for the live model.
     *
     * @param modelCode   the model the snapshot was taken for
     * @param dim         the vector dimension on record (or {@code 0} when the
     *                    model has no rows yet)
     * @param rowCount    total {@code (chunk_id, model_code)} rows for this model
     * @param lastUpdated most recent {@code updated} timestamp, or {@code null}
     *                    if no rows exist
     */
    public record Status( String modelCode, int dim, int rowCount, Instant lastUpdated ) {}

    /**
     * Allows tests to replace {@link Thread#sleep} with a no-op so transient-retry
     * backoff does not slow unit/integration tests. Package-private so the same
     * package's test class can implement it as a lambda.
     */
    @FunctionalInterface
    interface Sleeper {
        void sleep( long millis ) throws InterruptedException;
    }

    private final EmbeddingRowStore store;
    private final ChunkEmbedder embedder;
    private final EmbeddingRunner runner;
    private final int batchSize;
    /** Live-values service resolved per batch (registers after boot); null result embeds tokens verbatim. */
    private volatile java.util.function.Supplier< com.wikantik.api.livevalues.LiveValues > liveValuesSource = () -> null;

    /**
     * Embedding input is built from live-value-expanded text; the chunk rows keep the raw token. Resolved lazily
     * because the service registers after boot.
     */
    public void setLiveValuesSource( final java.util.function.Supplier< com.wikantik.api.livevalues.LiveValues > source ) {
        this.liveValuesSource = source == null ? () -> null : source;
    }

    public EmbeddingIndexService( final DataSource dataSource, final TextEmbeddingClient client ) {
        this( dataSource, client, DEFAULT_BATCH_SIZE );
    }

    public EmbeddingIndexService( final DataSource dataSource, final TextEmbeddingClient client,
                                  final int batchSize ) {
        this( dataSource, client, batchSize, null );
    }

    /**
     * Adds a per-page context resolver (frontmatter title/cluster/summary). The indexer
     * prepends this structured context to each chunk's body via
     * {@link EmbeddingTextBuilder#forDocument(EmbeddingTextBuilder.PageContext, java.util.List, String)}
     * — the 2026-06-14 contextual-embedding win (section recall@12 ~0.60 → ~0.74). A null
     * resolver degrades to {@link EmbeddingTextBuilder.PageContext#EMPTY} (heading-path only).
     */
    public EmbeddingIndexService( final DataSource dataSource, final TextEmbeddingClient client,
                                  final int batchSize,
                                  final java.util.function.Function< String, EmbeddingTextBuilder.PageContext > contextResolver ) {
        this( dataSource, client, batchSize, contextResolver, DEFAULT_COMMIT_BATCH_SIZE );
    }

    /**
     * Adds an explicit commit interval. A full backfill is hours of CPU inference;
     * committing only at the end means any interruption discards all of it, so
     * completed work is committed every {@code commitBatchSize} rows.
     *
     * @param commitBatchSize rows to accumulate before committing; must be positive
     */
    public EmbeddingIndexService( final DataSource dataSource, final TextEmbeddingClient client,
                                  final int batchSize,
                                  final java.util.function.Function< String, EmbeddingTextBuilder.PageContext > contextResolver,
                                  final int commitBatchSize ) {
        if ( commitBatchSize <= 0 ) {
            throw new IllegalArgumentException( "commitBatchSize must be positive, got " + commitBatchSize );
        }
        if ( dataSource == null ) {
            throw new IllegalArgumentException( "dataSource must not be null" );
        }
        if ( client == null ) {
            throw new IllegalArgumentException( "client must not be null" );
        }
        if ( batchSize <= 0 ) {
            throw new IllegalArgumentException( "batchSize must be positive, got " + batchSize );
        }
        this.store = new EmbeddingRowStore( new Jdbc( dataSource ) );
        this.embedder = new ChunkEmbedder( client );
        this.batchSize = batchSize;
        this.runner = new EmbeddingRunner( store, embedder, batchSize,
            contextResolver != null ? contextResolver : pageName -> EmbeddingTextBuilder.PageContext.EMPTY,
            () -> liveValuesSource.get(), commitBatchSize );
    }

    /**
     * Overrides retry behaviour for unit/integration tests. Injects a no-op
     * sleeper so exponential backoff does not add wall-clock delay to the test
     * suite, and a reduced retry count to keep tests fast.
     *
     * <p><strong>Not for production use.</strong> Only intended to be called
     * from test code in the same package before the first indexing call.</p>
     */
    void configureTransientRetryForTest( final int retries, final Sleeper sleeper ) {
        embedder.configureTransientRetry( retries, sleeper );
    }

    /** Test hook: rows per keyset read page in {@link EmbeddingRunner}. */
    void setReadPageSizeForTest( final int rows ) {
        runner.setReadPageSize( rows );
    }

    /** Batch size this service uses when fanning out to the embedding backend. */
    public int batchSize() { return batchSize; }

    /**
     * Full-corpus rebuild. Embeds every chunk regardless of whether an
     * embedding already exists for {@code modelCode}; callers who only want
     * missing rows should delete first via {@link #deleteByModel(String)}.
     *
     * @param modelCode the model identifier written into {@code model_code}
     * @return number of rows successfully upserted (poisoned chunks excluded)
     */
    public int indexAll( final String modelCode ) {
        return indexAll( modelCode, null );
    }

    /**
     * Full-corpus rebuild with batch-level progress callback. Identical to
     * {@link #indexAll(String)} but invokes {@code onBatchFlushed} after every
     * successful flush (each full mid-drain {@code batchSize} chunk and the
     * final partial one) with the running upserted total. The callback exists
     * because commits only land periodically (every {@code commitBatchSize}
     * rows), so external observers polling {@code content_chunk_embeddings.row_count}
     * don't see incremental progress — the rebuild orchestrator needs an
     * in-process hook to drive the admin progress bar.
     *
     * <p>Any exception thrown by the callback is logged at WARN and swallowed —
     * progress reporting is best-effort and must not abort the indexing run.</p>
     *
     * @param modelCode       the model identifier written into {@code model_code}
     * @param onBatchFlushed  receives the running upserted count after each
     *                        flushed batch; may be {@code null} for no callback
     * @return number of rows successfully upserted (poisoned chunks excluded)
     */
    public int indexAll( final String modelCode, final IntConsumer onBatchFlushed ) {
        requireModelCode( modelCode );
        return runner.drain( modelCode, EmbeddingRowStore.SELECT_ALL_SQL, false, onBatchFlushed,
            "indexAll", "embedding indexer" );
    }

    /**
     * Startup reconciliation: embeds only the chunks that are missing or stale
     * (embedding {@code updated} &lt; chunk {@code modified}). Called by
     * {@link BootstrapEmbeddingIndexer#startIfNeeded()} on every restart so gaps
     * left by in-memory queue loss or bulk-save cascades are healed without
     * triggering a full reindex.
     *
     * @param modelCode the model identifier written into {@code model_code}
     * @return number of rows successfully upserted (already-current rows skipped,
     *         poisoned chunks excluded)
     */
    public int indexStale( final String modelCode ) {
        return indexStale( modelCode, null );
    }

    /**
     * {@link #indexStale(String)} with the per-batch progress callback of
     * {@link #indexAll(String, IntConsumer)}: receives the running upserted count after each batch.
     * Callback failures are logged and swallowed.
     */
    public int indexStale( final String modelCode, final IntConsumer onBatchFlushed ) {
        requireModelCode( modelCode );
        return runner.drain( modelCode, EmbeddingRowStore.SELECT_STALE_SQL, true, onBatchFlushed,
            "indexStale", "embedding reconcile" );
    }

    /**
     * Incremental re-index of a specific chunk ID set. Used by the page-save
     * listener after {@code ChunkProjector} rewrites a page's chunks.
     *
     * @param chunkIds  the chunk rows to re-embed; empty/null collection is a no-op
     * @param modelCode the model identifier written into {@code model_code}
     * @return number of rows successfully upserted (poisoned chunks excluded)
     */
    public int indexChunks( final Collection< UUID > chunkIds, final String modelCode ) {
        requireModelCode( modelCode );
        return runner.reEmbed( chunkIds, modelCode );
    }

    /**
     * Removes every row for {@code modelCode}. Used when swapping the
     * production embedding model so stale vectors aren't read back on the
     * query path.
     *
     * @return number of rows deleted
     */
    public int deleteByModel( final String modelCode ) {
        requireModelCode( modelCode );
        try {
            final int removed = store.deleteByModel( modelCode );
            LOG.info( "Embedding deleteByModel removed {} rows (model={})", removed, modelCode );
            return removed;
        } catch( final SQLException e ) {
            LOG.warn( "deleteByModel failed (model={}): {}", modelCode, e.getMessage(), e );
            throw new RuntimeException( "deleteByModel failed for " + modelCode, e );
        }
    }

    /**
     * Returns the current indexing status for {@code modelCode} so admin
     * endpoints can surface progress without inventing their own SQL. Returns
     * a zero/null-filled snapshot when the model has no rows yet.
     */
    public Status status( final String modelCode ) {
        requireModelCode( modelCode );
        try {
            return store.status( modelCode );
        } catch( final SQLException e ) {
            LOG.warn( "embedding status query failed (model={}): {}", modelCode, e.getMessage(), e );
            throw new RuntimeException( "status failed for " + modelCode, e );
        }
    }

    // ---- internals ----

    private static void requireModelCode( final String modelCode ) {
        if ( modelCode == null || modelCode.isBlank() ) {
            throw new IllegalArgumentException( "modelCode must not be blank" );
        }
    }

    /**
     * Thrown by {@link #indexChunks} when a newer save of the page deleted the chunks while their vectors were being
     * computed: the newer save re-embeds their successors, so nothing is lost. Already logged, once, where it
     * happened; carries no stack trace.
     */
    public static final class ChunksReplacedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ChunksReplacedException( final String message ) {
            super( message, null, false, false );
        }
    }
}
