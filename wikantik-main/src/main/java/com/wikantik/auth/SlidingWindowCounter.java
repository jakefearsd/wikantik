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

/**
 * Per-key sliding-window event counter. Each recorded event is timestamped from an injectable {@link Ticker} and
 * expires on its own once it is strictly older than the window (an event exactly one window old still counts).
 * Expired events are pruned by {@link #count(String)}; {@link #size(String)} reads without pruning. A {@code null}
 * key is allowed and is tracked separately from every real key.
 */
public final class SlidingWindowCounter {

    /** Stand-in key for null (Caffeine rejects null keys); cannot collide with a real key. */
    private static final String NULL_KEY = "\u0000null";

    private final long windowNanos;
    private final Ticker ticker;
    /** Per-key event timestamps (ticker nanos), oldest first. The cache only bounds memory for idle keys. */
    private final Cache< String, Deque< Long > > events;

    public SlidingWindowCounter( final Duration window, final Ticker ticker ) {
        this.windowNanos = window.toNanos();
        this.ticker = ticker;
        // Slack beyond the window so Caffeine never drops a bucket that still holds a countable event.
        this.events = Caffeine.newBuilder()
                .ticker( ticker )
                .expireAfterWrite( window.plusMinutes( 1 ) )
                .build();
    }

    public SlidingWindowCounter( final Duration window ) {
        this( window, Ticker.systemTicker() );
    }

    /** Records an event for {@code key} now. */
    public void record( final String key ) {
        events.asMap().compute( key( key ), ( k, deque ) -> {
            final Deque< Long > d = deque == null ? new ArrayDeque<>() : deque;
            d.addLast( ticker.read() );
            return d;
        } );
    }

    /** Prunes expired events of {@code key} and returns how many remain. */
    public int count( final String key ) {
        final long now = ticker.read();
        final int[] count = { 0 };
        events.asMap().computeIfPresent( key( key ), ( k, deque ) -> {
            while( !deque.isEmpty() && now - deque.peekFirst() > windowNanos ) {
                deque.removeFirst();
            }
            count[ 0 ] = deque.size();
            return deque.isEmpty() ? null : deque;
        } );
        return count[ 0 ];
    }

    /** Number of events held for {@code key}, expired or not: reads without pruning. */
    public int size( final String key ) {
        final Deque< Long > deque = events.getIfPresent( key( key ) );
        return deque == null ? 0 : deque.size();
    }

    /** Forgets every event of {@code key}. */
    public void clear( final String key ) {
        events.invalidate( key( key ) );
    }

    private static String key( final String key ) {
        return key == null ? NULL_KEY : key;
    }
}
