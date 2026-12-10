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
package com.wikantik.http.ratelimit;

import com.github.benmanes.caffeine.cache.Ticker;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class SlidingWindowRateLimiterTest {

    private static final class FakeTicker implements Ticker {
        private long nanos = 0L;
        @Override public long read() { return nanos; }
        void advance( final Duration d ) { nanos += d.toNanos(); }
        void set( final long ns ) { nanos = ns; }
    }

    /**
     * Testable rate limiter with a controllable clock.
     */
    private static SlidingWindowRateLimiter createWithClock( final int globalLimit, final int perClientLimit,
                                                    final AtomicLong clock ) {
        final FakeTicker ticker = new FakeTicker();
        ticker.set( clock.get() );
        // We wrap AtomicLong into a delegating ticker that reads the AtomicLong on each call
        final Ticker delegating = () -> clock.get();
        return new SlidingWindowRateLimiter( globalLimit, perClientLimit, 10000, delegating );
    }

    @Test
    void testGlobalLimitEnforced() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 3, 0, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-b" ) );
        assertTrue( limiter.tryAcquire( "client-c" ) );
        // 4th call exceeds global limit of 3
        assertFalse( limiter.tryAcquire( "client-d" ) );
    }

    @Test
    void testPerClientLimitEnforced() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 1, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        // Same client, 2nd call exceeds per-client limit
        assertFalse( limiter.tryAcquire( "client-a" ) );
        // Different client should still pass
        assertTrue( limiter.tryAcquire( "client-b" ) );
    }

    @Test
    void testDisabledWhenBothZero() {
        final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter( 0, 0 );

        for ( int i = 0; i < 100; i++ ) {
            assertTrue( limiter.tryAcquire( "client-" + i ) );
        }
    }

    @Test
    void testWindowSlidesAfterOneSecond() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 2, 0, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-b" ) );
        assertFalse( limiter.tryAcquire( "client-c" ) );

        // Advance clock past 1-second window
        clock.set( 1_000_000_001L );

        // Old entries should be evicted, new requests allowed
        assertTrue( limiter.tryAcquire( "client-d" ) );
        assertTrue( limiter.tryAcquire( "client-e" ) );
        assertFalse( limiter.tryAcquire( "client-f" ) );
    }

    @Test
    void testPerClientWindowSlides() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 1, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertFalse( limiter.tryAcquire( "client-a" ) );

        // Advance past window
        clock.set( 1_000_000_001L );
        assertTrue( limiter.tryAcquire( "client-a" ) );
    }

    @Test
    void testBothLimitsEnforced() {
        final AtomicLong clock = new AtomicLong( 0 );
        // Global=3, per-client=1
        final SlidingWindowRateLimiter limiter = createWithClock( 3, 1, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        // client-a is now rate limited per-client
        assertFalse( limiter.tryAcquire( "client-a" ) );
        // Different clients still allowed up to global limit
        assertTrue( limiter.tryAcquire( "client-b" ) );
        assertTrue( limiter.tryAcquire( "client-c" ) );
        // Global limit reached
        assertFalse( limiter.tryAcquire( "client-d" ) );
    }

    @Test
    void testNullClientIdThrowsNpe() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 10, 2, clock );

        // ConcurrentHashMap does not allow null keys, so null clientId throws NPE
        assertThrows( NullPointerException.class, () -> limiter.tryAcquire( null ) );
    }

    @Test
    void testNegativeLimitsDisable() {
        final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter( -1, -5 );

        // Negative limits should be treated the same as 0 (disabled)
        for ( int i = 0; i < 100; i++ ) {
            assertTrue( limiter.tryAcquire( "client-a" ) );
        }
    }

    @Test
    void testGlobalLimitOnlyIgnoresPerClient() {
        final AtomicLong clock = new AtomicLong( 0 );
        // Only global limit, no per-client limit
        final SlidingWindowRateLimiter limiter = createWithClock( 5, 0, clock );

        // Same client can make all 5 calls
        for ( int i = 0; i < 5; i++ ) {
            assertTrue( limiter.tryAcquire( "client-a" ) );
        }
        assertFalse( limiter.tryAcquire( "client-a" ) );
    }

    @Test
    void testPerClientOnlyIgnoresGlobal() {
        final AtomicLong clock = new AtomicLong( 0 );
        // No global limit, per-client limit of 2
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 2, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertFalse( limiter.tryAcquire( "client-a" ) );

        // Many different clients should all get their own budget
        for ( int i = 0; i < 50; i++ ) {
            assertTrue( limiter.tryAcquire( "client-" + i ) );
        }
    }

    @Test
    void testCleanupStaleBucketsRemovedAfterTimeout() {
        // This test exercises the cleanupStaleEntries path by making
        // enough calls that the 1-in-100 probability cleanup triggers
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 1000, 1000, clock );

        // Make a request from a client
        assertTrue( limiter.tryAcquire( "stale-client" ) );

        // Advance clock past the stale threshold (60 seconds = 60_000_000_000 ns)
        clock.set( 61_000_000_000L );

        // Make many requests to increase probability of cleanup trigger (1 in 100)
        // With 200 calls, probability of at least one cleanup is 1-(99/100)^200 ≈ 87%
        for ( int i = 0; i < 200; i++ ) {
            limiter.tryAcquire( "active-client-" + i );
        }

        // The stale bucket should eventually be cleaned up. We verify indirectly
        // by checking that the limiter still functions correctly.
        clock.set( 62_000_000_000L );
        assertTrue( limiter.tryAcquire( "stale-client" ),
                "Stale client should be able to acquire again after window slides" );
    }

    @Test
    void testWindowEvictionWithPerClientLimit() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 3, clock );

        // Fill up the per-client budget
        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertFalse( limiter.tryAcquire( "client-a" ) );

        // Advance half a second — oldest entries still in window
        clock.set( 500_000_000L );
        assertFalse( limiter.tryAcquire( "client-a" ) );

        // Advance past full window for first 3 entries
        clock.set( 1_000_000_001L );
        assertTrue( limiter.tryAcquire( "client-a" ) );
    }

    @Test
    void testBothLimitsGlobalHitsFirst() {
        final AtomicLong clock = new AtomicLong( 0 );
        // Global=2, per-client=5 — global limit is more restrictive
        final SlidingWindowRateLimiter limiter = createWithClock( 2, 5, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-b" ) );
        // Global limit reached even though per-client has budget
        assertFalse( limiter.tryAcquire( "client-c" ) );
    }

    @Test
    void testFailedPerClientDoesNotPolluteGlobalBucket() {
        final AtomicLong clock = new AtomicLong( 0 );
        // Global=3, per-client=1
        final SlidingWindowRateLimiter limiter = createWithClock( 3, 1, clock );

        assertTrue( limiter.tryAcquire( "client-a" ) );
        // client-a per-client limit reached — this should NOT consume global budget
        assertFalse( limiter.tryAcquire( "client-a" ) );

        // Global budget should still have 2 slots (only 1 consumed by first successful call)
        assertTrue( limiter.tryAcquire( "client-b" ) );
        assertTrue( limiter.tryAcquire( "client-c" ) );
        // Now global is full
        assertFalse( limiter.tryAcquire( "client-d" ) );
    }

    @Test
    void evictsClientEntryAfterTtl() {
        final FakeTicker ticker = new FakeTicker();
        final SlidingWindowRateLimiter rl = new SlidingWindowRateLimiter( 100, 10, 10000, ticker );

        rl.tryAcquire( "key:transient" );
        assertTrue( rl.clientCacheSize() >= 1 );

        ticker.advance( Duration.ofHours( 1 ).plus( Duration.ofMinutes( 1 ) ) );
        rl.tryAcquire( "key:other" );  // touch the cache to trigger maintenance

        rl.invalidateNow();
        assertEquals( 1, rl.clientCacheSize(),
                "Stale entry should have been evicted; only 'key:other' remains." );
    }

    @Test
    void capsCacheAtMaxClients() {
        final SlidingWindowRateLimiter rl = new SlidingWindowRateLimiter( 0, 10, 5, new FakeTicker() );
        for ( int i = 0; i < 50; i++ ) rl.tryAcquire( "client:" + i );
        rl.invalidateNow();
        assertTrue( rl.clientCacheSize() <= 5,
                "Caffeine size cap should bound the map at 5 entries; was " + rl.clientCacheSize() );
    }

    // Covers SlidingWindowRateLimiter.java:58 + 77-87 — globalLimit=0 means globalBucket
    // is null, so the global-bucket branch is skipped entirely; but a positive
    // per-client limit still gates each client to its own budget.
    @Test
    void globalDisabledStillRespectsPerClientLimit() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 2, clock );

        // Client A burns its 2-call budget.
        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertTrue( limiter.tryAcquire( "client-a" ) );
        assertFalse( limiter.tryAcquire( "client-a" ),
                "per-client limit must still apply when global limit is disabled" );

        // Other clients get their own independent budgets — global was off,
        // so client-a's calls didn't decrement any shared counter.
        assertTrue( limiter.tryAcquire( "client-b" ) );
        assertTrue( limiter.tryAcquire( "client-b" ) );
        assertFalse( limiter.tryAcquire( "client-b" ) );
    }

    @Test
    void retryAfterMsReportsWhenOldestSlotFrees() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 2, clock );
        assertEquals( 0L, limiter.retryAfterMs( "c" ), "no hint while under the limit" );
        assertTrue( limiter.tryAcquire( "c" ) );
        clock.set( 300_000_000L );
        assertTrue( limiter.tryAcquire( "c" ) );
        clock.set( 400_000_000L );
        assertFalse( limiter.tryAcquire( "c" ) );
        // oldest stamp at t=0 leaves the 1 s window at t=1000 ms; now is 400 ms
        assertEquals( 600L, limiter.retryAfterMs( "c" ) );
        clock.set( 1_000_000_000L );
        assertEquals( 0L, limiter.retryAfterMs( "c" ), "slot has freed" );
        assertTrue( limiter.tryAcquire( "c" ) );
    }

    @Test
    void retryAfterMsTakesTheLaterOfGlobalAndClientLimits() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 2, 5, clock );
        assertTrue( limiter.tryAcquire( "a" ) );
        clock.set( 500_000_000L );
        assertTrue( limiter.tryAcquire( "b" ) );
        clock.set( 600_000_000L );
        assertFalse( limiter.tryAcquire( "c" ) );
        assertEquals( 400L, limiter.retryAfterMs( "c" ) );
    }

    // ---- ported from the retired ToolsRateLimiterTest, plus the idle-expiry constructor parameter ----

    @Test
    void anEntryLeavesTheWindowAtExactlyOneSecondNotBefore() {
        final AtomicLong clock = new AtomicLong( 5_000 );
        final SlidingWindowRateLimiter limiter = createWithClock( 1, 0, clock );
        assertTrue( limiter.tryAcquire( "a" ) );
        clock.set( 5_000 + 999_999_999L );
        assertFalse( limiter.tryAcquire( "a" ), "one nanosecond inside the window is still limited" );
        clock.set( 5_000 + 1_000_000_000L );
        assertTrue( limiter.tryAcquire( "a" ), "at exactly one second the entry has left the window" );
    }

    @Test
    void perClientEntryLeavesTheWindowAtExactlyOneSecond() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 1, clock );
        assertTrue( limiter.tryAcquire( "a" ) );
        clock.set( 999_999_999L );
        assertFalse( limiter.tryAcquire( "a" ) );
        clock.set( 1_000_000_000L );
        assertTrue( limiter.tryAcquire( "a" ) );
    }

    @Test
    void limitOfNAdmitsExactlyNPerWindow() {
        for ( final int n : new int[] { 1, 2, 5 } ) {
            final AtomicLong clock = new AtomicLong( 0 );
            final SlidingWindowRateLimiter global = createWithClock( n, 0, clock );
            final SlidingWindowRateLimiter perClient = createWithClock( 0, n, clock );
            for ( int i = 0; i < n; i++ ) {
                assertTrue( global.tryAcquire( "g" + i ), "global " + n + " #" + i );
                assertTrue( perClient.tryAcquire( "c" ), "per-client " + n + " #" + i );
            }
            assertFalse( global.tryAcquire( "extra" ), "global " + n );
            assertFalse( perClient.tryAcquire( "c" ), "per-client " + n );
        }
    }

    @Test
    void aClientNamedLikeAGlobalKeyCannotDrainTheGlobalBudget() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 2, 2, clock );
        assertTrue( limiter.tryAcquire( "__global__" ) );
        assertTrue( limiter.tryAcquire( "ip:2" ) );
        assertFalse( limiter.tryAcquire( "ip:3" ) );
    }

    @Test
    void theRealTickerIsUsedByDefaultSoTheWindowEventuallyOpens() throws Exception {
        final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter( 1, 0 );
        assertTrue( limiter.tryAcquire( "a" ) );
        assertFalse( limiter.tryAcquire( "a" ) );
        Thread.sleep( 1_100 );   // sleep kept: real-ticker window expiry, no clock seam on this constructor
        assertTrue( limiter.tryAcquire( "a" ), "a second later the single slot is free again" );
    }

    @Test
    void idleClientBucketsExpireAfterTheConfiguredIdleDuration() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter( 0, 1000, 10000,
                () -> clock.get(), Duration.ofSeconds( 60 ) );
        for ( int i = 0; i < 200; i++ ) {
            assertTrue( limiter.tryAcquire( "stale-client-" + i ) );
        }
        assertEquals( 200, limiter.clientCacheSize() );

        clock.set( Duration.ofSeconds( 59 ).toNanos() );
        assertEquals( 200, limiter.clientCacheSize(), "buckets idle for less than 60 s are kept" );

        clock.set( Duration.ofSeconds( 61 ).toNanos() );
        assertEquals( 0, limiter.clientCacheSize(), "buckets idle for more than 60 s are evicted" );
    }

    @Test
    void aBusyClientKeepsItsWindowPastTheIdleExpiry() {
        // The expiry is for IDLE buckets: a client using its bucket all along must not get a fresh, empty one
        // when the bucket's age passes the expiry, which would let it through at up to twice its limit.
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter( 0, 2, 10000,
                () -> clock.get(), Duration.ofSeconds( 60 ) );
        for ( int s = 0; s <= 50; s += 10 ) {
            clock.set( Duration.ofSeconds( s ).toNanos() );
            assertTrue( limiter.tryAcquire( "busy" ), "at " + s + " s" );
        }
        clock.set( Duration.ofMillis( 59_900 ).toNanos() );
        assertTrue( limiter.tryAcquire( "busy" ) );
        assertTrue( limiter.tryAcquire( "busy" ) );
        clock.set( Duration.ofMillis( 60_100 ).toNanos() );
        assertFalse( limiter.tryAcquire( "busy" ), "two stamps from 59.9 s are still inside the one-second window" );
    }

    @Test
    void defaultIdleExpiryRemainsOneHour() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter( 0, 5, 10000, () -> clock.get() );
        assertTrue( limiter.tryAcquire( "a" ) );
        clock.set( Duration.ofMinutes( 59 ).toNanos() );
        assertEquals( 1, limiter.clientCacheSize() );
        clock.set( Duration.ofMinutes( 61 ).toNanos() );
        assertEquals( 0, limiter.clientCacheSize() );
    }

    @Test
    void retryAfterMsDoesNotCreateABucket() {
        final AtomicLong clock = new AtomicLong( 0 );
        final SlidingWindowRateLimiter limiter = createWithClock( 0, 1, clock );
        assertEquals( 0L, limiter.retryAfterMs( "never-seen" ) );
        assertEquals( 0, limiter.clientCacheSize() );
    }
}
