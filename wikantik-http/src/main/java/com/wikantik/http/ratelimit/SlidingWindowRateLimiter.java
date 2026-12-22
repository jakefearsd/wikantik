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

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

import java.time.Duration;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Sliding-window rate limiter with global and per-client limits.
 *
 * <p>Each bucket tracks request timestamps within a 1-second window. Per-client
 * buckets live in a Caffeine cache with a hard size cap and a configurable idle TTL (default 1 hour) measured from
 * the last time the client's bucket was looked up; evicted clients simply start with an empty window.
 * A limit of zero or less switches that kind of limit off, and the limiter is a no-op when both are off.</p>
 *
 * <p>Thread safety: safe to share, but the check and the recording of a request are separate steps, so under
 * heavy concurrency a limit can be overshot by about the number of racing threads. It is a throttle, not a quota.</p>
 */
public class SlidingWindowRateLimiter {

    private static final Duration DEFAULT_IDLE_EXPIRY = Duration.ofHours( 1 );
    private static final long WINDOW_NS = 1_000_000_000L;
    private static final int DEFAULT_MAX_CLIENTS = 10_000;

    private final int globalLimit;
    private final int perClientLimit;
    private final boolean disabled;
    private final Ticker ticker;

    private final ConcurrentLinkedDeque< Long > globalBucket;
    private final Cache< String, ConcurrentLinkedDeque< Long > > clientBuckets;

    public SlidingWindowRateLimiter( final int globalLimit, final int perClientLimit ) {
        this( globalLimit, perClientLimit, DEFAULT_MAX_CLIENTS, Ticker.systemTicker() );
    }

    public SlidingWindowRateLimiter( final int globalLimit, final int perClientLimit,
                           final int maxClients, final Ticker ticker ) {
        this( globalLimit, perClientLimit, maxClients, ticker, DEFAULT_IDLE_EXPIRY );
    }

    /**
     * @param idleExpiry how long a per-client bucket may go unused (no request from that client) before Caffeine evicts it
     */
    public SlidingWindowRateLimiter( final int globalLimit, final int perClientLimit,
                           final int maxClients, final Ticker ticker, final Duration idleExpiry ) {
        this.globalLimit = globalLimit;
        this.perClientLimit = perClientLimit;
        this.disabled = globalLimit <= 0 && perClientLimit <= 0;
        this.ticker = ticker;
        this.globalBucket = globalLimit > 0 ? new ConcurrentLinkedDeque<>() : null;
        this.clientBuckets = Caffeine.newBuilder()
                .maximumSize( maxClients )
                .expireAfterAccess( idleExpiry ) // idle = not read; adding stamps to the deque is not a cache write
                .ticker( ticker )
                .build();
    }

    /**
     * Attempts to acquire permission for a request from the given client.
     *
     * @param clientId identifies the client (e.g. "key:0" or "ip:10.0.0.1")
     * @return {@code true} if the request is allowed, {@code false} if rate limited
     */
    public boolean tryAcquire( final String clientId ) {
        if ( disabled ) return true;

        final long now = ticker.read();

        if ( globalBucket != null ) {
            evictOld( globalBucket, now );
            if ( globalBucket.size() >= globalLimit ) return false;
        }

        ConcurrentLinkedDeque< Long > clientDeque = null;
        if ( perClientLimit > 0 ) {
            clientDeque = clientBuckets.get( clientId, k -> new ConcurrentLinkedDeque<>() );
            evictOld( clientDeque, now );
            if ( clientDeque.size() >= perClientLimit ) return false;
        }

        if ( globalBucket != null ) globalBucket.addLast( now );
        if ( clientDeque != null )  clientDeque.addLast( now );
        return true;
    }

    /**
     * Milliseconds until a request from {@code clientId} would be admitted, read from the live window:
     * for each bucket at its limit, when its oldest stamp leaves the 1-second window; the later of the
     * global and per-client answers. {@code 0} when a slot is free now (or the limiter is disabled).
     */
    public long retryAfterMs( final String clientId ) {
        if ( disabled ) return 0L;
        final long now = ticker.read();
        long waitNs = 0L;
        if ( globalBucket != null ) {
            waitNs = Math.max( waitNs, waitNs( globalBucket, globalLimit, now ) );
        }
        if ( perClientLimit > 0 ) {
            final ConcurrentLinkedDeque< Long > d = clientBuckets.getIfPresent( clientId );
            if ( d != null ) waitNs = Math.max( waitNs, waitNs( d, perClientLimit, now ) );
        }
        return waitNs <= 0 ? 0L : ( waitNs + 999_999L ) / 1_000_000L;
    }

    private static long waitNs( final ConcurrentLinkedDeque< Long > deque, final int limit, final long now ) {
        evictOld( deque, now );
        if ( deque.size() < limit ) return 0L;
        final Long head = deque.peekFirst();
        return head == null ? 0L : head + WINDOW_NS - now;
    }

    private static void evictOld( final ConcurrentLinkedDeque< Long > deque, final long now ) {
        while ( true ) {
            final Long head = deque.peekFirst();
            if ( head == null || now - head < WINDOW_NS ) break;
            deque.pollFirst();
        }
    }

    /** Test seam: returns approximate current size of the per-client cache. */
    long clientCacheSize() {
        clientBuckets.cleanUp();
        return clientBuckets.estimatedSize();
    }

    /** Test seam: force Caffeine maintenance to run synchronously. */
    void invalidateNow() {
        clientBuckets.cleanUp();
    }
}
