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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Stale-while-revalidate behaviour of {@link PageEmbeddingSimilarity}: no reader waits for a refresh, a failed
 * refresh keeps the previous snapshot, and only the first load blocks. Latches only, bounded timeouts.
 */
class PageEmbeddingSimilarityRefreshTest {

    private static final long WAIT_SECONDS = 20;

    private final AtomicLong clock = new AtomicLong();
    private final ExecutorService background = Executors.newCachedThreadPool( r -> {
        final Thread t = new Thread( r, "test-refresh" );
        t.setDaemon( true );
        return t;
    } );

    private static Map< String, float[] > centroids( final String... pages ) {
        final Map< String, float[] > m = new java.util.HashMap<>();
        for ( final String p : pages ) m.put( p, new float[]{ 1f, 0f } );
        return m;
    }

    private void expire() {
        clock.addAndGet( PageEmbeddingSimilarity.CACHE_TTL.toNanos() + 1 );
    }

    @Test
    void readerDuringARefreshIsNotBlockedAndGetsThePreviousSnapshot() throws Exception {
        final CountDownLatch refreshStarted = new CountDownLatch( 1 );
        final CountDownLatch releaseRefresh = new CountDownLatch( 1 );
        final AtomicInteger loads = new AtomicInteger();
        final Supplier< Map< String, float[] > > loader = () -> {
            if ( loads.incrementAndGet() == 1 ) return centroids( "Alpha", "Beta" );
            refreshStarted.countDown();
            await( releaseRefresh );
            return centroids( "Alpha", "Beta", "Gamma" );
        };
        final PageEmbeddingSimilarity sim = new PageEmbeddingSimilarity( loader, clock::get, background );
        assertEquals( 1, sim.similarTo( "Alpha", 5, n -> true ).size() );

        expire();
        // Triggers the refresh; must return at once with the old snapshot although the loader is parked.
        final Future< List< PageEmbeddingSimilarity.ScoredPage > > trigger =
            background.submit( () -> sim.similarTo( "Alpha", 5, n -> true ) );
        assertTrue( refreshStarted.await( WAIT_SECONDS, TimeUnit.SECONDS ) );
        assertEquals( 1, trigger.get( WAIT_SECONDS, TimeUnit.SECONDS ).size(), "previous snapshot served" );

        // A second reader while the refresh is still running: also not blocked, and no second load starts.
        final Future< List< PageEmbeddingSimilarity.ScoredPage > > other =
            background.submit( () -> sim.similarTo( "Alpha", 5, n -> true ) );
        assertEquals( 1, other.get( WAIT_SECONDS, TimeUnit.SECONDS ).size() );
        assertEquals( 2, loads.get(), "exactly one refresh is in flight" );

        releaseRefresh.countDown();
        awaitUntil( () -> sim.similarTo( "Alpha", 5, n -> true ).size() == 2 );
    }

    @Test
    void failedRefreshKeepsThePreviousSnapshotAndRetriesOnTheNormalCadence() throws Exception {
        final AtomicInteger loads = new AtomicInteger();
        final CountDownLatch failedRefreshDone = new CountDownLatch( 1 );
        final Supplier< Map< String, float[] > > loader = () -> {
            final int n = loads.incrementAndGet();
            if ( n == 1 ) return centroids( "Alpha", "Beta" );
            if ( n == 2 ) {
                failedRefreshDone.countDown();
                return null;   // the loader's failure contract (already logged by the loader)
            }
            return centroids( "Alpha", "Beta", "Gamma" );
        };
        final PageEmbeddingSimilarity sim = new PageEmbeddingSimilarity( loader, clock::get, background );
        assertEquals( 1, sim.similarTo( "Alpha", 5, n -> true ).size() );

        expire();
        sim.similarTo( "Alpha", 5, n -> true );   // triggers the failing refresh
        assertTrue( failedRefreshDone.await( WAIT_SECONDS, TimeUnit.SECONDS ) );
        awaitUntil( () -> loads.get() == 2 && !sim.refreshInFlight() );
        assertEquals( 1, sim.similarTo( "Alpha", 5, n -> true ).size(), "the previous snapshot survives a failed refresh" );
        assertEquals( 2, loads.get(), "no retry before the retry window" );

        clock.addAndGet( PageEmbeddingSimilarity.RETRY_TTL.toNanos() + 1 );
        sim.similarTo( "Alpha", 5, n -> true );   // retry on the normal cadence
        awaitUntil( () -> sim.similarTo( "Alpha", 5, n -> true ).size() == 2 );
    }

    @Test
    void aRefreshThatThrowsAlsoKeepsThePreviousSnapshot() throws Exception {
        final AtomicInteger loads = new AtomicInteger();
        final Supplier< Map< String, float[] > > loader = () -> {
            if ( loads.incrementAndGet() == 1 ) return centroids( "Alpha", "Beta" );
            throw new IllegalStateException( "boom" );
        };
        final PageEmbeddingSimilarity sim = new PageEmbeddingSimilarity( loader, clock::get, background );
        sim.similarTo( "Alpha", 5, n -> true );
        expire();
        sim.similarTo( "Alpha", 5, n -> true );
        awaitUntil( () -> loads.get() == 2 && !sim.refreshInFlight() );
        assertEquals( 1, sim.similarTo( "Alpha", 5, n -> true ).size() );
    }

    @Test
    void concurrentFirstCallersShareOneBlockingLoad() throws Exception {
        final CountDownLatch loading = new CountDownLatch( 1 );
        final CountDownLatch release = new CountDownLatch( 1 );
        final AtomicInteger loads = new AtomicInteger();
        final Supplier< Map< String, float[] > > loader = () -> {
            loads.incrementAndGet();
            loading.countDown();
            await( release );
            return centroids( "Alpha", "Beta" );
        };
        final PageEmbeddingSimilarity sim = new PageEmbeddingSimilarity( loader, clock::get, background );
        final Future< List< PageEmbeddingSimilarity.ScoredPage > > a = background.submit( () -> sim.similarTo( "Alpha", 5, n -> true ) );
        assertTrue( loading.await( WAIT_SECONDS, TimeUnit.SECONDS ) );
        final Future< List< PageEmbeddingSimilarity.ScoredPage > > b = background.submit( () -> sim.similarTo( "Alpha", 5, n -> true ) );
        assertFalse( b.isDone(), "there is nothing to serve yet, so the second caller waits for the shared load" );
        release.countDown();
        assertEquals( 1, a.get( WAIT_SECONDS, TimeUnit.SECONDS ).size() );
        assertEquals( 1, b.get( WAIT_SECONDS, TimeUnit.SECONDS ).size() );
        assertEquals( 1, loads.get() );
    }

    private static void await( final CountDownLatch latch ) {
        try {
            if ( !latch.await( WAIT_SECONDS, TimeUnit.SECONDS ) ) throw new IllegalStateException( "latch timed out" );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException( e );
        }
    }

    /** Bounded poll for a condition that a background thread will make true (no fixed sleep as synchronisation). */
    private static void awaitUntil( final java.util.function.BooleanSupplier condition ) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( WAIT_SECONDS );
        while ( !condition.getAsBoolean() ) {
            assertTrue( System.nanoTime() < deadline, "condition not reached in time" );
            Thread.onSpinWait();
            Thread.sleep( 1 );
        }
    }
}
