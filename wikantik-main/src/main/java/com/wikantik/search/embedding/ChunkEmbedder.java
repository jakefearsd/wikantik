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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Batch-embedding policy of {@link EmbeddingIndexService}, split out so the service stays a
 * thin orchestrator: transient backend failures retry the whole batch with exponential backoff,
 * poison-pill failures fall through to per-item isolation. Holds the client, the retry budget and
 * the (test-replaceable) sleeper; no database access.
 *
 * <p>Invariant: a transient failure never poisons a chunk - it aborts the run - and a poisoned
 * item is returned as {@code null} in its slot, never dropped, so slots stay aligned with ids.</p>
 */
final class ChunkEmbedder {

    // Kept as the service's logger name: operators grep logs by it.
    private static final Logger LOG = LogManager.getLogger( EmbeddingIndexService.class );

    private final TextEmbeddingClient client;

    /** First retry delay, in milliseconds; each further retry doubles it. */
    private static final long BACKOFF_BASE_MILLIS = 500L;

    /**
     * Maximum whole-batch retries on a transient failure before aborting. Default 3. Not synchronised:
     * {@link #configureTransientRetry} (a test hook) must run before the first batch.
     */
    private int maxTransientRetries = 3;

    /** Sleeper used for exponential backoff between transient-retry attempts; see {@link #maxTransientRetries}. */
    private EmbeddingIndexService.Sleeper sleeper = Thread::sleep;

    ChunkEmbedder( final TextEmbeddingClient client ) {
        this.client = client;
    }

    void configureTransientRetry( final int retries, final EmbeddingIndexService.Sleeper sleeper ) {
        this.maxTransientRetries = retries;
        this.sleeper = sleeper;
    }

    /**
     * Embeds a batch with transient-failure awareness.
     *
     * <p><b>Transient backend failures</b> (HTTP 503/429/5xx, connection errors —
     * flagged via {@link EmbeddingException#isTransient()}): the whole batch is
     * retried up to {@link #maxTransientRetries} times with exponential backoff
     * (500 ms × 2<sup>attempt</sup>). If the backend is still unavailable after
     * all retries, a transient {@link EmbeddingException} is rethrown — the
     * reconcile aborts, chunks stay un-embedded (not poisoned), and the next
     * reconcile cycle picks them up.</p>
     *
     * <p><b>Permanent / poison-pill failures</b> (non-transient
     * {@link EmbeddingException} or any other {@link RuntimeException}): falls
     * through to per-item retry. Items that still fail individually are returned
     * as {@code null} so the caller can skip them without aborting the batch.
     * If a per-item call throws a <em>transient</em> exception, it is rethrown
     * immediately (the backend is down, not the chunk).</p>
     */
    List< float[] > embedBatchSkippingPoisoned( final List< UUID > ids,
                                                        final List< String > texts ) {
        final List< float[] > whole = embedWholeBatchWithRetry( texts );
        return whole != null ? whole : embedPerItemSkippingPoisoned( ids, texts );
    }

    /**
     * Whole-batch attempt with the transient-retry loop. Returns the vectors on success, or
     * {@code null} to signal "fall through to per-item isolation" (a non-transient or non-embedding
     * failure, or {@code maxTransientRetries < 0} so the loop never ran). Transient failures retry
     * with backoff and, once retries are exhausted, throw a transient {@link EmbeddingException} so
     * the reconcile aborts and the chunks stay un-embedded rather than poisoned.
     */
    private List< float[] > embedWholeBatchWithRetry( final List< String > texts ) {
        for( int attempt = 0; attempt <= maxTransientRetries; attempt++ ) {
            try {
                return new ArrayList<>( client.embed( texts, EmbeddingKind.DOCUMENT ) );
            } catch( final EmbeddingException batchFailed ) {
                if( !batchFailed.isTransient() ) {
                    // Non-transient batch failure: fall through to per-item retry.
                    LOG.warn( "Embedding batch of {} failed (non-transient), retrying per-item: {}",
                        texts.size(), batchFailed.getMessage() );
                    return null;
                }
                // Transient: retry if we have attempts left.
                if( attempt < maxTransientRetries ) {
                    LOG.warn( "Embedding batch of {} failed (transient attempt {}/{}): {}",
                        texts.size(), attempt + 1, maxTransientRetries, batchFailed.getMessage() );
                    backoffBeforeRetry( attempt );
                } else {
                    // All retries exhausted — abort; chunks remain stale for next reconcile.
                    throw new EmbeddingException(
                        "Embedding backend unavailable after " + maxTransientRetries
                        + " retries — aborting reconcile, will retry next cycle",
                        batchFailed, true );
                }
            } catch( final RuntimeException batchFailed ) {
                // Non-EmbeddingException (legacy or third-party exception): treat as non-transient,
                // fall through to per-item retry (bge-m3 returns NaN for some inputs).
                LOG.warn( "Embedding batch of {} failed, retrying per-item: {}",
                    texts.size(), batchFailed.getMessage() );
                return null;
            }
        }
        return null;
    }

    /** Sleeps 500 ms, 1000 ms, 2000 ms, ... before retry {@code attempt}; an interrupt aborts as a transient failure. */
    private void backoffBeforeRetry( final int attempt ) {
        try {
            sleeper.sleep( BACKOFF_BASE_MILLIS << attempt );
        } catch( final InterruptedException ie ) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException(
                "Embedding backend retry interrupted — aborting reconcile, will retry next cycle",
                ie, true );
        }
    }

    /**
     * Per-item fallback (reached only for non-transient batch failures): embeds each text on its own so
     * one poisoned input cannot sink the batch. A failing item yields {@code null} in its slot; a
     * transient failure is rethrown at once because the backend is down, not the chunk.
     */
    private List< float[] > embedPerItemSkippingPoisoned( final List< UUID > ids, final List< String > texts ) {
        final List< float[] > out = new ArrayList<>( texts.size() );
        int poisoned = 0;
        for( int i = 0; i < texts.size(); i++ ) {
            final float[] v = embedOneOrNull( ids.get( i ), texts.get( i ) );
            if( v == null ) {
                poisoned++;
            }
            out.add( v );
        }
        if ( poisoned > 0 ) {
            LOG.info( "Per-item fallback: {} succeeded, {} poisoned/skipped",
                texts.size() - poisoned, poisoned );
        }
        return out;
    }

    /** Embeds one text; returns {@code null} (after logging) if it is poisoned, rethrows transient failures. */
    private float[] embedOneOrNull( final UUID id, final String text ) {
        try {
            return client.embed( List.of( text ), EmbeddingKind.DOCUMENT ).get( 0 );
        } catch( final EmbeddingException perItem ) {
            if( perItem.isTransient() ) {
                // Backend went down mid-fallback — propagate immediately; do NOT poison the chunk.
                throw perItem;
            }
            logSkippedChunk( id, text, perItem );
            return null;
        } catch( final RuntimeException perItem ) {
            // Non-EmbeddingException per-item failure: mark poisoned.
            logSkippedChunk( id, text, perItem );
            return null;
        }
    }

    private static void logSkippedChunk( final UUID id, final String text, final RuntimeException cause ) {
        LOG.warn( "Skipping chunk id={} len={} — embedding failed: {}",
            id, text == null ? 0 : text.length(), cause.getMessage() );
    }
}
