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

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins the login throttle's semantics: sliding per-attempt expiry, count-derived delay, per-login clearing. */
class LoginAttemptTrackerTest {

    private static final long WINDOW_MS = 10 * 60 * 1_000L;
    private static final long MAX_DELAY_MS = 20_000L;

    private final AtomicLong nanos = new AtomicLong();
    private final Ticker ticker = nanos::get;
    private final LoginAttemptTracker tracker = new LoginAttemptTracker( WINDOW_MS, MAX_DELAY_MS, ticker );

    private void advanceMs( final long ms ) {
        nanos.addAndGet( TimeUnit.MILLISECONDS.toNanos( ms ) );
    }

    @Test
    void eachFailedAttemptExpiresOnItsOwnAfterTheWindow() {
        tracker.recordFailure( "jan" );
        advanceMs( 4 * 60_000 );
        tracker.recordFailure( "jan" );
        advanceMs( 4 * 60_000 );
        tracker.recordFailure( "jan" );
        assertEquals( 3, tracker.count( "jan" ) );

        advanceMs( 2 * 60_000 + 1 );            // first attempt is now older than the window, the others are not
        assertEquals( 4L, tracker.delayMillis( "jan" ), "2^2 ms: two attempts remain" );
        assertEquals( 2, tracker.count( "jan" ) );

        advanceMs( 4 * 60_000 );                // second attempt expires
        assertEquals( 2L, tracker.delayMillis( "jan" ) );
        assertEquals( 1, tracker.count( "jan" ) );

        advanceMs( 4 * 60_000 );                // third expires
        assertEquals( 0L, tracker.delayMillis( "jan" ) );
        assertEquals( 0, tracker.count( "jan" ) );
    }

    @Test
    void anAttemptExactlyAtTheWindowEdgeIsStillCounted() {
        tracker.recordFailure( "jan" );
        advanceMs( WINDOW_MS );
        tracker.delayMillis( "jan" );
        assertEquals( 1, tracker.count( "jan" ), "expiry is strictly older than the window" );
        advanceMs( 1 );
        tracker.delayMillis( "jan" );
        assertEquals( 0, tracker.count( "jan" ) );
    }

    @Test
    void countIsNotPrunedUntilTheDelayIsComputed() {
        tracker.recordFailure( "jan" );
        advanceMs( WINDOW_MS + 5 );
        assertEquals( 1, tracker.count( "jan" ), "pruning happens when a login is delayed, as before" );
    }

    @Test
    void delayIsZeroWithNoFailuresThenTwoToTheCountCappedAtTheMaximum() {
        assertEquals( 0L, tracker.delayMillis( "jan" ) );
        tracker.recordFailure( "jan" );
        assertEquals( 2L, tracker.delayMillis( "jan" ) );
        tracker.recordFailure( "jan" );
        assertEquals( 4L, tracker.delayMillis( "jan" ) );
        for( int i = 0; i < 8; i++ ) {
            tracker.recordFailure( "jan" );
        }
        assertEquals( 1024L, tracker.delayMillis( "jan" ) );        // 10 attempts
        for( int i = 0; i < 6; i++ ) {
            tracker.recordFailure( "jan" );
        }
        assertEquals( MAX_DELAY_MS, tracker.delayMillis( "jan" ) ); // 2^16 ms capped
    }

    @Test
    void theDelayStaysAtTheMaximumHoweverManyAttemptsPileUp() {
        // 1L << 63 is negative and 1L << 64 is 1: a shift on the raw count would drop the throttle for a fast guesser
        for ( int n = 1; n <= 130; n++ ) {
            tracker.recordFailure( "victim" );
            if ( n >= 20 ) {
                assertEquals( MAX_DELAY_MS, tracker.delayMillis( "victim" ), "after " + n + " attempts" );
            }
        }
    }

    @Test
    void clearingRemovesOnlyThatLoginsAttempts() {
        tracker.recordFailure( "jan" );
        tracker.recordFailure( "jan" );
        tracker.recordFailure( "admin" );

        tracker.clear( "jan" );

        assertEquals( 0, tracker.count( "jan" ) );
        assertEquals( 1, tracker.count( "admin" ) );
        assertEquals( 0L, tracker.delayMillis( "jan" ) );
    }

    @Test
    void unknownLoginHasNoAttempts() {
        assertEquals( 0, tracker.count( "nobody" ) );
        tracker.clear( "nobody" );
    }

    @Test
    void aNullLoginNameIsTrackedLikeAnyOther() {
        tracker.recordFailure( null );
        assertEquals( 1, tracker.count( null ) );
        assertEquals( 0, tracker.count( "" ) );
        tracker.clear( null );
        assertEquals( 0, tracker.count( null ) );
    }
}
