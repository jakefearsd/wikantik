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

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The centroid snapshot behind {@link PageEmbeddingSimilarity}, served stale-while-revalidate: once a non-empty
 * snapshot exists, an expired one is still served while exactly one refresh runs on a background daemon thread, so no
 * reader ever waits for the ~600 ms reload (the 2026-12-18 profile saw 22 callers blocked for 445 ms on average every
 * ten minutes). Only the very first load, or a load after an empty one, has nothing to serve and so blocks (concurrent
 * first callers share one load). A failed refresh keeps the previous snapshot, logs at WARN, and is retried after
 * {@link #RETRY_TTL}. A refresh that hangs rather than fails is ended by the centroid query's timeout
 * ({@code PageCentroidLoader.QUERY_TIMEOUT_SECONDS}) and then takes the same failed-refresh path, so staleness is
 * bounded by that timeout plus the retry cadence.
 */
final class CentroidSnapshotCache implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger( CentroidSnapshotCache.class );

    /** How long a loaded centroid snapshot is served before it is rebuilt. */
    static final Duration CACHE_TTL = Duration.ofMinutes( 10 );

    /** How long an empty or failed load is remembered before the next attempt. */
    static final Duration RETRY_TTL = Duration.ofSeconds( 60 );

    /**
     * Centroids plus when they were loaded and how long they stay fresh, and the per-page rankings
     * memoised against exactly these centroids (dropped with the snapshot on refresh).
     */
    record Snapshot( Map< String, float[] > centroids, long loadedAtNanos, long ttlNanos,
                     Map< String, java.util.List< PageEmbeddingSimilarity.ScoredPage > > rankings ) {
        Snapshot( final Map< String, float[] > centroids, final long loadedAtNanos, final long ttlNanos ) {
            this( centroids, loadedAtNanos, ttlNanos, new ConcurrentHashMap<>() );
        }
    }

    private final Supplier< Map< String, float[] > > loader;
    private final LongSupplier nanoClock;
    private final Executor refreshExecutor;
    /** Non-null only when this instance created its own executor (and so shuts it down in {@link #close()}). */
    private final ThreadPoolExecutor ownedExecutor;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Snapshot snapshot;

    /** {@code refreshExecutor} null means a private daemon executor, closed with {@link #close()}. */
    CentroidSnapshotCache( final Supplier< Map< String, float[] > > loader, final LongSupplier nanoClock,
                           final Executor refreshExecutor ) {
        this.loader = loader;
        this.nanoClock = nanoClock;
        if ( refreshExecutor == null ) {
            // Core size 0 with a 5 s keep-alive: the thread exists only while a refresh runs.
            final ThreadPoolExecutor owned = new ThreadPoolExecutor( 0, 1, 5, TimeUnit.SECONDS, new SynchronousQueue<>(),
                r -> {
                    final Thread t = new Thread( r, "PageEmbeddingSimilarity-refresh" );
                    t.setDaemon( true );
                    return t;
                } );
            this.ownedExecutor = owned;
            this.refreshExecutor = owned;
        } else {
            this.ownedExecutor = null;
            this.refreshExecutor = refreshExecutor;
        }
    }

    /** Stops the background refresh thread (engine shutdown). A refresh in flight is interrupted. */
    @Override
    public void close() {
        if ( ownedExecutor != null ) ownedExecutor.shutdownNow();
    }

    /** Test seam: whether a background refresh is running. */
    boolean refreshInFlight() {
        return refreshing.get();
    }

    Snapshot current() {
        final Snapshot current = snapshot;
        if ( isFresh( current ) ) return current;
        if ( current != null && !current.centroids().isEmpty() ) {
            // Stale but servable: one thread triggers the refresh, nobody waits for it.
            if ( refreshing.compareAndSet( false, true ) ) startRefresh();
            return snapshot;
        }
        // Nothing to serve (first load, or the last load was empty or failed with no predecessor): block, one load shared.
        synchronized ( this ) {
            final Snapshot recheck = snapshot;
            if ( isFresh( recheck ) ) return recheck;
            return loadAndPublish( recheck );
        }
    }

    private void startRefresh() {
        try {
            refreshExecutor.execute( () -> {
                try {
                    synchronized ( this ) {
                        final Snapshot prev = snapshot;
                        if ( !isFresh( prev ) ) loadAndPublish( prev );
                    }
                } catch ( final RuntimeException e ) {
                    keepPrevious( e );
                } finally {
                    refreshing.set( false );
                }
            } );
        } catch ( final RejectedExecutionException e ) {
            refreshing.set( false );
            LOG.warn( "PageEmbeddingSimilarity: background refresh was rejected; serving the previous snapshot: {}",
                e.getMessage(), e );
        }
    }

    /** A refresh that threw: back off by {@link #RETRY_TTL} on the previous centroids. */
    private void keepPrevious( final RuntimeException e ) {
        LOG.warn( "PageEmbeddingSimilarity: refresh failed; keeping the previous snapshot and retrying in {}: {}",
            RETRY_TTL, e.getMessage(), e );
        synchronized ( this ) {
            final Snapshot prev = snapshot;
            snapshot = new Snapshot( prev != null ? prev.centroids() : Map.of(), nanoClock.getAsLong(),
                RETRY_TTL.toNanos(), prev != null ? prev.rankings() : new ConcurrentHashMap<>() );
        }
    }

    /** Loads and publishes; the caller holds the monitor. */
    private Snapshot loadAndPublish( final Snapshot prev ) {
        final long now = nanoClock.getAsLong();
        final Map< String, float[] > loaded = loader.get();
        final Snapshot next;
        if ( loaded == null ) {
            // The loader logged the cause; keep the previous centroids (and their rankings) until the retry window passes.
            if ( prev != null && !prev.centroids().isEmpty() ) {
                LOG.warn( "PageEmbeddingSimilarity: refresh failed; keeping the previous snapshot and retrying in {}",
                    RETRY_TTL );
            }
            next = new Snapshot( prev != null ? prev.centroids() : Map.of(), now, RETRY_TTL.toNanos(),
                prev != null ? prev.rankings() : new ConcurrentHashMap<>() );
        } else if ( loaded.isEmpty() ) {
            next = new Snapshot( loaded, now, RETRY_TTL.toNanos() );
        } else {
            next = new Snapshot( loaded, now, CACHE_TTL.toNanos() );
        }
        snapshot = next;
        return next;
    }

    private boolean isFresh( final Snapshot s ) {
        return s != null && nanoClock.getAsLong() - s.loadedAtNanos() < s.ttlNanos();
    }
}
