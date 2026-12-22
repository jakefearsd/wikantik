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
import com.wikantik.jdbc.SqlBinder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One-shot background bootstrap that fills {@code content_chunk_embeddings}
 * when it is empty for the configured model. Invoked once at engine startup
 * via {@link #startIfNeeded()}; later re-runs require an explicit
 * {@link #forceStart()} (e.g., admin UI button) so we never accidentally
 * double-dispatch the heavy indexAll work.
 *
 * <p>Progress is exposed two ways so the admin surface stays honest even when
 * the executor is opaque:</p>
 * <ul>
 *   <li>The snapshot returned by {@link #progress()} — state machine + totals +
 *       timestamps + last error.</li>
 *   <li>The {@code rowCount} already surfaced by
 *       {@link EmbeddingIndexService#status(String)} — incrementing live as the
 *       run upserts rows. The admin payload joins both so the UI can show a
 *       proper "X of Y chunks" progress bar.</li>
 * </ul>
 *
 * <p>Lifecycle guarantees:</p>
 * <ul>
 *   <li>Construction is cheap — no DB I/O, no threads spawned.</li>
 *   <li>{@link #startIfNeeded()} is idempotent: once the bootstrap has begun or
 *       completed, subsequent calls are no-ops.</li>
 *   <li>{@link #close()} shuts down the internal executor so engine shutdown
 *       does not block.</li>
 * </ul>
 */
public final class BootstrapEmbeddingIndexer implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger( BootstrapEmbeddingIndexer.class );

    /**
     * How many times the startup stale-reconcile will try before giving up, and how long it waits
     * between tries.
     *
     * <p>The embedding backend is a sibling container that is regularly not warm when the wiki has
     * finished booting, so the first attempt races it and loses. The run is one-shot per process
     * and never re-arms, and {@link #invokePostRun()} — the dense-index reload — fires only on the
     * success branch, so one lost race leaves stale rows unembedded until the next restart. In
     * production that meant five consecutive restarts over 19 days all ending FAILED with
     * committed=0, and "stale-reconcile COMPLETED" never once appearing. Retrying costs nothing on
     * a healthy boot: the first attempt succeeds and the delay is never waited.</p>
     */
    static final int DEFAULT_STALE_ATTEMPTS = 4;
    static final Duration DEFAULT_STALE_RETRY_DELAY = Duration.ofSeconds( 45 );

    private final int staleAttempts;
    private final Duration staleRetryDelay;

    private static final String COUNT_CHUNKS_SQL = "SELECT COUNT(*) FROM kg_content_chunks";

    /** Lifecycle of a bootstrap run. */
    public enum State {
        /** No run has started yet. */
        IDLE,
        /** Bootstrap determined the table was already populated — nothing to do. */
        SKIPPED_ALREADY_POPULATED,
        /** There are no chunks in the database, so nothing to embed. */
        SKIPPED_NO_CHUNKS,
        /** A run is currently executing on the background executor. */
        RUNNING,
        /** A run finished successfully. */
        COMPLETED,
        /** A run ended in failure; see {@link Progress#errorMessage()}. */
        FAILED
    }

    /**
     * Immutable progress snapshot. {@code chunksProcessed} is deliberately not
     * tracked here — callers should read the live count from
     * {@link EmbeddingIndexService#status(String)} to avoid lying during a
     * long-running batch.
     *
     * @param state          current lifecycle state
     * @param chunksTotal    count of chunk rows observed when the run started,
     *                       or {@code 0} before any run has begun
     * @param startedAt      wall-clock time the run began, or {@code null}
     *                       before a run begins
     * @param completedAt    wall-clock time the run ended (success OR failure),
     *                       or {@code null} while still running or before start
     * @param errorMessage   short summary of the failure when {@code state ==
     *                       FAILED}, otherwise {@code null}
     */
    public record Progress(
        State state,
        long chunksTotal,
        Instant startedAt,
        Instant completedAt,
        String errorMessage
    ) {
        public static Progress idle() {
            return new Progress( State.IDLE, 0L, null, null, null );
        }
    }

    private final Jdbc jdbc;
    private final EmbeddingIndexService indexService;
    private final String modelCode;
    private final ExecutorService executor;
    private final boolean ownsExecutor;
    private final Runnable postRunCallback;
    /** Extra reload trigger for the stale pass, e.g. "the dense index is empty" after a failed boot load. */
    private volatile java.util.function.BooleanSupplier reloadWhen = () -> false;

    /** How long {@link #close()} waits for the worker to drain before forcing shutdown, in milliseconds. */
    private volatile long closeGraceMillis = 5_000L;

    private final AtomicReference< Progress > progress = new AtomicReference<>( Progress.idle() );

    /**
     * @param dataSource      used only to count chunks for the initial denominator
     * @param indexService    delegated to for the actual batch embedding run
     * @param modelCode       which model row to check for existing embeddings
     * @param postRunCallback invoked on the executor after a successful run —
     *                        typically {@code vectorIndex::reload}. Pass
     *                        {@code null} to skip. Exceptions from the callback
     *                        are swallowed (logged at warn).
     */
    public BootstrapEmbeddingIndexer( final DataSource dataSource,
                                      final EmbeddingIndexService indexService,
                                      final String modelCode,
                                      final Runnable postRunCallback ) {
        this( dataSource, indexService, modelCode, postRunCallback,
            defaultExecutor(), /*ownsExecutor*/ true, DEFAULT_STALE_ATTEMPTS, DEFAULT_STALE_RETRY_DELAY );
    }

    /** DI-friendly constructor used by tests to supply a deterministic executor. */
    public BootstrapEmbeddingIndexer( final DataSource dataSource,
                                      final EmbeddingIndexService indexService,
                                      final String modelCode,
                                      final Runnable postRunCallback,
                                      final ExecutorService executor ) {
        this( dataSource, indexService, modelCode, postRunCallback, executor, /*ownsExecutor*/ false,
            DEFAULT_STALE_ATTEMPTS, DEFAULT_STALE_RETRY_DELAY );
    }

    /** As above, with the stale-reconcile retry policy overridden so tests need not wait minutes. */
    BootstrapEmbeddingIndexer( final DataSource dataSource,
                               final EmbeddingIndexService indexService,
                               final String modelCode,
                               final Runnable postRunCallback,
                               final ExecutorService executor,
                               final int staleAttempts,
                               final Duration staleRetryDelay ) {
        this( dataSource, indexService, modelCode, postRunCallback, executor, /*ownsExecutor*/ false,
            requireAtLeastOneAttempt( staleAttempts ), staleRetryDelay );
    }

    private static int requireAtLeastOneAttempt( final int staleAttempts ) {
        if ( staleAttempts < 1 ) throw new IllegalArgumentException( "staleAttempts must be >= 1" );
        return staleAttempts;
    }

    private BootstrapEmbeddingIndexer( final DataSource dataSource,
                                       final EmbeddingIndexService indexService,
                                       final String modelCode,
                                       final Runnable postRunCallback,
                                       final ExecutorService executor,
                                       final boolean ownsExecutor,
                                       final int staleAttempts,
                                       final Duration staleRetryDelay ) {
        if ( dataSource == null ) throw new IllegalArgumentException( "dataSource must not be null" );
        if ( indexService == null ) throw new IllegalArgumentException( "indexService must not be null" );
        if ( modelCode == null || modelCode.isBlank() ) {
            throw new IllegalArgumentException( "modelCode must not be blank" );
        }
        if ( executor == null ) throw new IllegalArgumentException( "executor must not be null" );
        this.jdbc = new Jdbc( dataSource );
        this.indexService = indexService;
        this.modelCode = modelCode;
        this.postRunCallback = postRunCallback;
        this.executor = executor;
        this.ownsExecutor = ownsExecutor;
        this.staleAttempts = staleAttempts;
        this.staleRetryDelay = staleRetryDelay;
    }

    /** Overrides the {@link #close()} grace period so a test need not wait out the production five seconds. */
    void closeGraceMillis( final long millis ) {
        this.closeGraceMillis = millis;
    }

    /** The model this bootstrap targets. */
    public String modelCode() {
        return modelCode;
    }

    /** Latest lifecycle snapshot; never {@code null}. */
    public Progress progress() {
        return progress.get();
    }

    /**
     * Starts a background stale-embedding reconciliation run. Idempotent — after
     * the first call the progress latches into a non-IDLE state and repeat calls
     * are no-ops.
     *
     * <p>Unlike {@link #forceStart()}, this path calls
     * {@link EmbeddingIndexService#indexStale(String)} rather than
     * {@link EmbeddingIndexService#indexAll(String)}: it embeds only the chunks
     * that are missing or whose embedding {@code updated} timestamp predates the
     * chunk's {@code modified} timestamp. This heals gaps left by in-memory queue
     * loss across restarts and by bulk-save cascades (e.g. {@code HubSyncFilter}
     * secondary saves) without triggering a full reindex.</p>
     */
    public synchronized void startIfNeeded() {
        final Progress current = progress.get();
        if ( current.state() != State.IDLE ) {
            return;
        }
        final long chunkCount = countChunks();
        if ( chunkCount == 0L ) {
            LOG.info( "Bootstrap indexer: no chunks to embed; model={}", modelCode );
            progress.set( new Progress( State.SKIPPED_NO_CHUNKS, 0L,
                Instant.now(), Instant.now(), null ) );
            return;
        }
        submitStale( chunkCount );
    }

    /**
     * Force-starts a run regardless of current progress state. Intended for an
     * admin "reindex embeddings" action. Throws {@link IllegalStateException}
     * if a run is already in flight — the caller can surface this as a 409 at
     * the REST layer.
     *
     * <p>Force-reindex first deletes the model's existing rows so the live row
     * count starts from zero and the admin progress bar accurately tracks
     * 0 → N as new embeddings stream in. Without this, {@link EmbeddingIndexService#indexAll}
     * upserts in place and the bar stays pinned at 100% — useless during a
     * substantial chunking-driven re-embed. Hybrid retrieval falls back to
     * BM25 for the duration of the rebuild, which is the documented contract.</p>
     */
    public synchronized void forceStart() {
        final Progress current = progress.get();
        if ( current.state() == State.RUNNING ) {
            throw new IllegalStateException( "Bootstrap indexer already running" );
        }
        final long chunkCount = countChunks();
        if ( chunkCount == 0L ) {
            LOG.info( "Bootstrap indexer forceStart: no chunks to embed; model={}", modelCode );
            progress.set( new Progress( State.SKIPPED_NO_CHUNKS, 0L,
                Instant.now(), Instant.now(), null ) );
            return;
        }
        try {
            final int removed = indexService.deleteByModel( modelCode );
            LOG.info( "Bootstrap indexer forceStart: cleared {} existing rows for model={}", removed, modelCode );
        } catch( final RuntimeException e ) {
            LOG.warn( "Bootstrap indexer forceStart: deleteByModel failed (model={}): {}",
                modelCode, e.getMessage(), e );
            progress.set( new Progress( State.FAILED, chunkCount, Instant.now(), Instant.now(),
                "deleteByModel failed: " + e.getMessage() ) );
            return;
        }
        submit( chunkCount );
    }

    @Override
    public void close() {
        if ( !ownsExecutor ) {
            return;
        }
        executor.shutdown();
        try {
            if ( !executor.awaitTermination( closeGraceMillis, TimeUnit.MILLISECONDS ) ) {
                LOG.warn( "BootstrapEmbeddingIndexer executor did not drain within {} ms; forcing shutdown", closeGraceMillis );
                executor.shutdownNow();
            }
        } catch( final InterruptedException ie ) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    // ---- internals ----

    /** Enqueues a stale-reconciliation run (called by {@link #startIfNeeded()}). */
    private void submitStale( final long chunkCount ) {
        final Instant startedAt = Instant.now();
        progress.set( new Progress( State.RUNNING, chunkCount, startedAt, null, null ) );
        LOG.info( "Bootstrap indexer starting stale reconciliation: model={} chunksTotal={}",
            modelCode, chunkCount );
        try {
            executor.submit( () -> runIndexStale( chunkCount, startedAt ) );
        } catch( final RuntimeException reject ) {
            LOG.warn( "Bootstrap indexer (stale) rejected by executor (model={}): {}",
                modelCode, reject.getMessage() );
            progress.set( new Progress( State.FAILED, chunkCount, startedAt, Instant.now(),
                "executor rejected task: " + reject.getMessage() ) );
        }
    }

    /** Enqueues a full-reindex run (called by {@link #forceStart()}). */
    private void submit( final long chunkCount ) {
        final Instant startedAt = Instant.now();
        progress.set( new Progress( State.RUNNING, chunkCount, startedAt, null, null ) );
        LOG.info( "Bootstrap indexer starting full reindex: model={} chunksTotal={}", modelCode, chunkCount );
        try {
            executor.submit( () -> runIndex( chunkCount, startedAt ) );
        } catch( final RuntimeException reject ) {
            // RejectedExecutionException: executor is shutting down — land in FAILED so admin sees it.
            LOG.warn( "Bootstrap indexer rejected by executor (model={}): {}",
                modelCode, reject.getMessage() );
            progress.set( new Progress( State.FAILED, chunkCount, startedAt, Instant.now(),
                "executor rejected task: " + reject.getMessage() ) );
        }
    }

    private void runIndexStale( final long chunkCount, final Instant startedAt ) {
        final long t0 = System.nanoTime();
        RuntimeException last = null;
        for ( int attempt = 1; attempt <= staleAttempts; attempt++ ) {
            try {
                final int upserted = indexService.indexStale( modelCode );
                final long elapsedMs = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - t0 );
                LOG.info( "Bootstrap indexer stale-reconcile COMPLETED: model={} upserted={} "
                        + "chunksTotal={} elapsedMs={} attempt={}/{}",
                    modelCode, upserted, chunkCount, elapsedMs, attempt, staleAttempts );
                progress.set( new Progress( State.COMPLETED, chunkCount, startedAt, Instant.now(), null ) );
                // The dense index already loaded every committed vector at construction; a reconcile
                // that wrote nothing leaves it exactly current, so a reload is a pure repeat of that load.
                if ( upserted > 0 || reloadWhen.getAsBoolean() ) {
                    invokePostRun();
                }
                return;
            } catch( final RuntimeException e ) {
                last = e;
                if ( attempt < staleAttempts ) {
                    LOG.info( "Bootstrap indexer stale-reconcile attempt {}/{} failed (model={}): {} "
                            + "— the embedding backend may still be warming; retrying in {}s",
                        attempt, staleAttempts, modelCode, e.getMessage(), staleRetryDelay.toSeconds() );
                    try {
                        Thread.sleep( staleRetryDelay.toMillis() );
                    } catch ( final InterruptedException ie ) {
                        Thread.currentThread().interrupt();
                        LOG.warn( "Bootstrap indexer stale-reconcile interrupted while waiting to retry "
                                + "(model={}); abandoning this run", modelCode );
                        break;
                    }
                }
            }
        }
        final long elapsedMs = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - t0 );
        final String detail = last == null ? "interrupted"
            : ( last.getMessage() == null ? last.getClass().getSimpleName() : last.getMessage() );
        LOG.warn( "Bootstrap indexer stale-reconcile FAILED after {} attempts: model={} chunksTotal={} "
                + "elapsedMs={}: {} — the dense index keeps whatever rows it loaded at boot and will "
                + "not be reloaded until a later run succeeds",
            staleAttempts, modelCode, chunkCount, elapsedMs, detail, last );
        progress.set( new Progress( State.FAILED, chunkCount, startedAt, Instant.now(), detail ) );
    }

    private void runIndex( final long chunkCount, final Instant startedAt ) {
        final long t0 = System.nanoTime();
        try {
            final int upserted = indexService.indexAll( modelCode );
            final long elapsedMs = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - t0 );
            LOG.info( "Bootstrap indexer COMPLETED: model={} upserted={} of chunksTotal={} elapsedMs={}",
                modelCode, upserted, chunkCount, elapsedMs );
            progress.set( new Progress( State.COMPLETED, chunkCount, startedAt, Instant.now(), null ) );
            invokePostRun();
        } catch( final RuntimeException e ) {
            final long elapsedMs = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - t0 );
            // LOG.error justified: terminal state of a one-shot bootstrap that cannot self-recover; hybrid retrieval stays empty until an operator intervenes.
            LOG.error( "Bootstrap indexer FAILED: model={} chunksTotal={} elapsedMs={}: {}",
                modelCode, chunkCount, elapsedMs, e.getMessage(), e );
            progress.set( new Progress( State.FAILED, chunkCount, startedAt, Instant.now(),
                e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage() ) );
        }
    }

    /**
     * Also runs the post-run reload after a stale pass that upserted nothing when {@code condition} holds —
     * wired to "the dense index is empty", so a failed construction-time load still self-heals.
     */
    public void setReloadWhen( final java.util.function.BooleanSupplier condition ) {
        this.reloadWhen = condition == null ? () -> false : condition;
    }

    private void invokePostRun() {
        if ( postRunCallback == null ) return;
        try {
            postRunCallback.run();
        } catch( final RuntimeException e ) {
            LOG.warn( "Bootstrap indexer post-run callback failed (model={}): {}",
                modelCode, e.getMessage(), e );
        }
    }

    private long countChunks() {
        try {
            return jdbc.queryOne( COUNT_CHUNKS_SQL, SqlBinder.NONE, rs -> rs.getLong( 1 ) ).orElse( 0L );
        } catch( final SQLException e ) {
            LOG.warn( "Bootstrap indexer: count-chunks query failed: {}", e.getMessage(), e );
            return 0L;
        }
    }

    private static ExecutorService defaultExecutor() {
        return Executors.newSingleThreadExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-embedding-bootstrap" );
            t.setDaemon( true );
            return t;
        } );
    }
}
