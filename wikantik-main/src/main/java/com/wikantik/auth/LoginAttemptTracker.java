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

import java.time.Duration;

/**
 * Per-login record of recent failed login attempts, used by {@link DefaultAuthenticationManager} to slow down
 * brute-force guessing. Each failed attempt is timestamped and expires on its own once it is strictly older than the
 * window (a sliding count). The delay is {@code min(2^count, max)} milliseconds, and zero when there are no recent
 * failures. Attempts are pruned when a delay is computed, not when they are counted or recorded.
 */
final class LoginAttemptTracker {

    private static final int MAX_SHIFT = 62;

    private final long maxDelayMillis;
    private final SlidingWindowCounter attempts;

    LoginAttemptTracker( final long windowMillis, final long maxDelayMillis, final Ticker ticker ) {
        this.maxDelayMillis = maxDelayMillis;
        this.attempts = new SlidingWindowCounter( Duration.ofMillis( windowMillis ), ticker );
    }

    /** Records a failed attempt for {@code login} now. */
    void recordFailure( final String login ) {
        attempts.record( login );
    }

    /** Prunes expired attempts of {@code login} and returns the delay in milliseconds to apply (0 if none). */
    long delayMillis( final String login ) {
        final int count = attempts.count( login );
        // Shift by at most 62: 1L << 63 is negative and the shift distance wraps at 64, which would drop the delay.
        return count > 0 ? Math.min( 1L << Math.min( count, MAX_SHIFT ), maxDelayMillis ) : 0L;
    }

    /** Forgets every recorded attempt of {@code login}. */
    void clear( final String login ) {
        attempts.clear( login );
    }

    /** Number of recorded attempts for {@code login}, without pruning. */
    int count( final String login ) {
        return attempts.size( login );
    }
}
