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

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;

/**
 * Per-login record of recent failed login attempts, used by {@link DefaultAuthenticationManager} to slow down
 * brute-force guessing. Each failed attempt is timestamped and expires on its own once it is strictly older than the
 * window (a sliding count). The delay is {@code min(2^count, max)} milliseconds, and zero when there are no recent
 * failures. Attempts are pruned when a delay is computed, not when they are counted or recorded.
 */
final class LoginAttemptTracker {

    /** Stand-in key for a null login name (Caffeine rejects null keys); cannot collide with a real name. */
    private static final String NULL_LOGIN = "\u0000null";

    private final long windowNanos;
    private final long maxDelayMillis;
    private final Ticker ticker;
    /** Per-login attempt timestamps (ticker nanos), oldest first. The cache only bounds memory for idle logins. */
    private final Cache< String, Deque< Long > > attempts;

    LoginAttemptTracker( final long windowMillis, final long maxDelayMillis, final Ticker ticker ) {
        this.windowNanos = TimeUnit.MILLISECONDS.toNanos( windowMillis );
        this.maxDelayMillis = maxDelayMillis;
        this.ticker = ticker;
        // Slack beyond the window so Caffeine never drops a bucket that still holds a countable attempt.
        this.attempts = Caffeine.newBuilder()
                .ticker( ticker )
                .expireAfterWrite( Duration.ofNanos( windowNanos ).plusMinutes( 1 ) )
                .build();
    }

    /** Records a failed attempt for {@code login} now. */
    void recordFailure( final String login ) {
        attempts.asMap().compute( key( login ), ( k, deque ) -> {
            final Deque< Long > d = deque == null ? new ArrayDeque<>() : deque;
            d.addLast( ticker.read() );
            return d;
        } );
    }

    private static final int MAX_SHIFT = 62;

    /** Prunes expired attempts of {@code login} and returns the delay in milliseconds to apply (0 if none). */
    long delayMillis( final String login ) {
        final long now = ticker.read();
        final int[] count = { 0 };
        attempts.asMap().computeIfPresent( key( login ), ( k, deque ) -> {
            while( !deque.isEmpty() && now - deque.peekFirst() > windowNanos ) {
                deque.removeFirst();
            }
            count[ 0 ] = deque.size();
            return deque.isEmpty() ? null : deque;
        } );
        // Shift by at most 62: 1L << 63 is negative and the shift distance wraps at 64, which would drop the delay.
        return count[ 0 ] > 0 ? Math.min( 1L << Math.min( count[ 0 ], MAX_SHIFT ), maxDelayMillis ) : 0L;
    }

    /** Forgets every recorded attempt of {@code login}. */
    void clear( final String login ) {
        attempts.invalidate( key( login ) );
    }

    /** Number of recorded attempts for {@code login}, without pruning. */
    int count( final String login ) {
        final Deque< Long > deque = attempts.getIfPresent( key( login ) );
        return deque == null ? 0 : deque.size();
    }

    private static String key( final String login ) {
        return login == null ? NULL_LOGIN : login;
    }
}
