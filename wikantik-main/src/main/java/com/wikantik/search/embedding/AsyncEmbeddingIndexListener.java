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

import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Listener that carries chunk changes off the save thread and re-indexes the
 * derived retrieval structures. Registered as the {@code postChunkSink} on
 * {@code ChunkProjector}; for every batch of chunk IDs handed over post-save it
 * submits one task to a single-thread executor which
 * <ol>
 *   <li>notifies the {@linkplain #setChunkChangeCallback chunk-change callback} —
 *       consumers that depend only on chunk text, i.e. the lexical BM25 index; then</li>
 *   <li>calls {@link EmbeddingIndexService#indexChunks} and, on success, notifies the
 *       {@linkplain #setPostIndexCallback post-index callback} — consumers that depend
 *       on the embeddings themselves, i.e. the dense vector index.</li>
 * </ol>
 * The split matters: an embedding backend outage must not also freeze lexical
 * retrieval, which is the fallback the outage degrades to.
 *
 * <p>Single-threaded so we naturally serialise: a saved page will never
 * race with itself, and two saves to different pages queue instead of
 * hammering the embedding backend with concurrent HTTP calls. Saturation
 * shows up as queue depth on the executor, not as dropped work.</p>
 *
 * <p>Failures are isolated per-task — a broken embedding backend must not
 * cascade into subsequent saves, so exceptions are logged at {@code warn}
 * and swallowed inside the task body.</p>
 */
public class AsyncEmbeddingIndexListener implements Consumer< List< UUID > >, AutoCloseable {

    private static final Logger LOG = LogManager.getLogger( AsyncEmbeddingIndexListener.class );

    private final EmbeddingIndexService indexer;
    private final String modelCode;
    private final ExecutorService executor;
    private final boolean ownsExecutor;
    private volatile Consumer< List< UUID > > postIndexCallback;
    private volatile Consumer< List< UUID > > chunkChangeCallback;
    /** Role gate (blue/green stage C): checked per run; {@code Ha::isActive} in production. */
    private volatile BooleanSupplier mayRun = () -> true;

    /** Installs the role gate; the default is always-true. */
    public void setMayRun( final BooleanSupplier mayRun ) {
        this.mayRun = java.util.Objects.requireNonNull( mayRun, "mayRun" );
    }

    /**
     * Builds a listener backed by a private single-thread executor. Caller
     * must {@link #close()} the listener at shutdown to drain outstanding
     * tasks; a daemon thread prevents the JVM from hanging if close is missed.
     */
    public AsyncEmbeddingIndexListener( final EmbeddingIndexService indexer,
                                        final String modelCode ) {
        this( indexer, modelCode, defaultExecutor(), /*ownsExecutor*/ true );
    }

    /**
     * Test/DI constructor: runs tasks on the given executor without owning
     * its lifecycle. {@link #close()} will leave the caller's executor
     * running.
     */
    public AsyncEmbeddingIndexListener( final EmbeddingIndexService indexer,
                                        final String modelCode,
                                        final ExecutorService executor ) {
        this( indexer, modelCode, executor, /*ownsExecutor*/ false );
    }

    private AsyncEmbeddingIndexListener( final EmbeddingIndexService indexer,
                                         final String modelCode,
                                         final ExecutorService executor,
                                         final boolean ownsExecutor ) {
        if ( indexer == null ) {
            throw new IllegalArgumentException( "indexer must not be null" );
        }
        if ( modelCode == null || modelCode.isBlank() ) {
            throw new IllegalArgumentException( "modelCode must not be blank" );
        }
        if ( executor == null ) {
            throw new IllegalArgumentException( "executor must not be null" );
        }
        this.indexer = indexer;
        this.modelCode = modelCode;
        this.executor = executor;
        this.ownsExecutor = ownsExecutor;
    }

    /**
     * Registers a callback invoked on the executor thread after a successful
     * batch {@code indexChunks} call. The callback receives the list of chunk ids
     * that were just upserted so downstream consumers can apply incremental
     * updates — e.g., {@code InMemoryChunkVectorIndex.upsertChunks(ids)} — instead
     * of triggering a full reload. Pass {@code null} to clear. Exceptions from the
     * callback are logged at warn and swallowed so a broken downstream does not
     * poison subsequent reindex tasks.
     */
    public void setPostIndexCallback( final Consumer< List< UUID > > callback ) {
        this.postIndexCallback = callback;
    }

    /**
     * Registers a callback invoked on the executor thread for every batch of changed
     * chunks, <em>before</em> embedding is attempted and regardless of whether it
     * succeeds. For consumers whose input is the chunk text alone — the BM25 lexical
     * chunk index ({@code LuceneBm25ChunkIndex.upsertChunks}) — as opposed to
     * {@link #setPostIndexCallback}, which is for consumers of the embeddings.
     *
     * <p>Registered here rather than composed onto {@code ChunkProjector}'s sink
     * directly because that sink is reassigned later in startup by the entity-extraction
     * wiring, which rebuilds it from {@code WikiEngine.getHybridIndexListener()} — i.e.
     * from this object. Anything hung off this listener survives that reassignment;
     * anything composed onto the projector does not.</p>
     *
     * <p>Pass {@code null} to clear. Exceptions from the callback are logged at warn and
     * swallowed so a broken lexical index cannot stop the embedding that follows it.</p>
     */
    public void setChunkChangeCallback( final Consumer< List< UUID > > callback ) {
        this.chunkChangeCallback = callback;
    }

    private static ExecutorService defaultExecutor() {
        return Executors.newSingleThreadExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-embedding-index" );
            t.setDaemon( true );
            return t;
        } );
    }

    @Override
    public void accept( final List< UUID > chunkIds ) {
        if ( chunkIds == null || chunkIds.isEmpty() ) {
            return;
        }
        if ( !mayRun.getAsBoolean() ) {
            LOG.debug( "Embedding reindex of {} chunks skipped: container is not active", chunkIds.size() );
            return;
        }
        // Defensive copy — the caller may mutate after return.
        final List< UUID > snapshot = List.copyOf( chunkIds );
        try {
            executor.submit( () -> runIndex( snapshot ) );
        } catch( final RuntimeException reject ) {
            // RejectedExecutionException subclasses RuntimeException; log and
            // continue so a post-shutdown save doesn't blow up the caller.
            LOG.warn( "Rejected embedding reindex of {} chunks: {}",
                snapshot.size(), reject.getMessage() );
        }
    }

    /**
     * Chunk ids whose rows were deleted, or re-keyed to another page, with no content change:
     * run only the two index callbacks — each in-process index re-reads the ids, evicting a
     * missing row and picking up a moved row's page name — and embed nothing. Queued on the same
     * executor as {@link #accept}, so every write to those indexes stays on one thread.
     */
    public void refreshWithoutEmbedding( final List< UUID > chunkIds ) {
        if ( chunkIds == null || chunkIds.isEmpty() ) {
            return;
        }
        final List< UUID > snapshot = List.copyOf( chunkIds );
        try {
            executor.submit( () -> {
                notify( this.chunkChangeCallback, snapshot, "Chunk-change callback (refresh)" );
                notify( this.postIndexCallback, snapshot, "Post-index callback (refresh)" );
            } );
        } catch( final RuntimeException reject ) {
            LOG.warn( "Rejected index refresh of {} removed/re-keyed chunks: {}",
                snapshot.size(), reject.getMessage() );
        }
    }

    private void runIndex( final List< UUID > chunkIds ) {
        // First, and unconditionally: consumers that need only the chunk text. Ordered
        // ahead of the embedding call so lexical retrieval does not wait on an HTTP
        // round-trip to the embedding backend, and still runs when that call throws.
        notify( this.chunkChangeCallback, chunkIds, "Chunk-change callback" );

        boolean indexed = false;
        try {
            final int upserted = indexer.indexChunks( chunkIds, modelCode );
            indexed = true;
            if ( LOG.isDebugEnabled() ) {
                LOG.debug( "Async embedding reindex upserted {} of {} chunks (model={})",
                    upserted, chunkIds.size(), modelCode );
            }
        } catch( final EmbeddingIndexService.ChunksReplacedException e ) {
            // A newer save of the page replaced these chunks; its own reindex writes their successors. The indexer
            // logged it once already (INFO, no stack); nothing to index here, and no second line.
            LOG.trace( "Async embedding reindex superseded (model={}, chunks={}): {}", modelCode, chunkIds.size(),
                e.getMessage() );
        } catch( final RuntimeException e ) {
            LOG.warn( "Async embedding reindex failed (model={}, chunks={}): {}",
                modelCode, chunkIds.size(), e.getMessage(), e );
        }
        if ( indexed ) {
            notify( this.postIndexCallback, chunkIds, "Post-index callback" );
        }
    }

    /** Invokes a callback with failure isolation — one broken consumer must not affect the other. */
    private void notify( final Consumer< List< UUID > > callback,
                         final List< UUID > chunkIds,
                         final String label ) {
        if ( callback == null ) {
            return;
        }
        try {
            callback.accept( chunkIds );
        } catch( final RuntimeException e ) {
            LOG.warn( "{} failed (model={}): {}", label, modelCode, e.getMessage(), e );
        }
    }

    /**
     * Drains the private executor, if this listener owns it. Waits up to
     * 5 seconds before falling back to shutdownNow() so the engine's
     * shutdown path isn't blocked indefinitely by a hung HTTP call.
     */
    @Override
    public void close() {
        if ( !ownsExecutor ) {
            return;
        }
        executor.shutdown();
        try {
            if ( !executor.awaitTermination( 5, TimeUnit.SECONDS ) ) {
                LOG.warn( "Embedding-index executor did not drain within 5s; forcing shutdown" );
                executor.shutdownNow();
            }
        } catch( final InterruptedException ie ) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
