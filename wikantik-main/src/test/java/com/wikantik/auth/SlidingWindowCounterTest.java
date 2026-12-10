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
package com.wikantik.auth;

import com.github.benmanes.caffeine.cache.Ticker;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins the sliding-window semantics: per-event expiry, strictly-older edge rule, per-key clearing, null key. */
class SlidingWindowCounterTest {

    private static final long WINDOW_MS = 10 * 60 * 1_000L;

    private final AtomicLong nanos = new AtomicLong();
    private final Ticker ticker = nanos::get;
    private final SlidingWindowCounter counter = new SlidingWindowCounter( Duration.ofMillis( WINDOW_MS ), ticker );

    private void advanceMs( final long ms ) {
        nanos.addAndGet( TimeUnit.MILLISECONDS.toNanos( ms ) );
    }

    @Test
    void eachEventExpiresOnItsOwnAfterTheWindow() {
        counter.record( "jan" );
        advanceMs( 4 * 60_000 );
        counter.record( "jan" );
        advanceMs( 4 * 60_000 );
        counter.record( "jan" );
        assertEquals( 3, counter.count( "jan" ) );

        advanceMs( 2 * 60_000 + 1 );
        assertEquals( 2, counter.count( "jan" ) );
        advanceMs( 4 * 60_000 );
        assertEquals( 1, counter.count( "jan" ) );
        advanceMs( 4 * 60_000 );
        assertEquals( 0, counter.count( "jan" ) );
        assertEquals( 0, counter.size( "jan" ), "a fully pruned key holds nothing" );
    }

    @Test
    void anEventExactlyAtTheWindowEdgeIsStillCounted() {
        counter.record( "jan" );
        advanceMs( WINDOW_MS );
        assertEquals( 1, counter.count( "jan" ), "expiry is strictly older than the window" );
        advanceMs( 1 );
        assertEquals( 0, counter.count( "jan" ) );
    }

    @Test
    void sizeDoesNotPruneButCountDoes() {
        counter.record( "jan" );
        advanceMs( WINDOW_MS + 5 );
        assertEquals( 1, counter.size( "jan" ) );
        assertEquals( 0, counter.count( "jan" ) );
        assertEquals( 0, counter.size( "jan" ) );
    }

    @Test
    void clearingRemovesOnlyThatKey() {
        counter.record( "jan" );
        counter.record( "jan" );
        counter.record( "admin" );

        counter.clear( "jan" );

        assertEquals( 0, counter.count( "jan" ) );
        assertEquals( 1, counter.count( "admin" ) );
    }

    @Test
    void unknownKeyHasNoEvents() {
        assertEquals( 0, counter.count( "nobody" ) );
        counter.clear( "nobody" );
    }

    @Test
    void aNullKeyIsTrackedLikeAnyOther() {
        counter.record( null );
        assertEquals( 1, counter.count( null ) );
        assertEquals( 0, counter.count( "" ) );
        counter.clear( null );
        assertEquals( 0, counter.count( null ) );
    }

    @Test
    void theConvenienceConstructorUsesTheSystemClock() {
        final SlidingWindowCounter real = new SlidingWindowCounter( Duration.ofHours( 1 ) );
        real.record( "k" );
        real.record( "k" );
        assertEquals( 2, real.count( "k" ) );
    }
}
