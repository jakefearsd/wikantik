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
package com.wikantik.jdbc;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * A small time-bounded memo for expensive read-only database aggregates (admin dashboards). A value is reused for at
 * most {@code ttl}; {@link #invalidateAll()} drops everything at once, for the writes this JVM makes itself. The TTL
 * is what bounds staleness against writes this JVM cannot observe (the other container of an active/standby pair), so
 * pick it as the staleness the panel can tolerate.
 *
 * <p>Concurrent callers share a single load at a time (loads are serialised per memo; they are rare and slow). A load that
 * throws caches nothing and the exception reaches the caller that triggered it. A value whose load began before an
 * {@code invalidateAll()} is never served after it. The memo is bounded: past {@code maxEntries} it is cleared.</p>
 */
public final class TtlMemo< K, V > {

    private record Entry< V >( V value, long expiresAtNanos, long generation ) {}

    private final long ttlNanos;
    private final int maxEntries;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap< K, Entry< V > > entries = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    private final Object loadLock = new Object();

    public TtlMemo( final Duration ttl, final int maxEntries ) {
        this( ttl, maxEntries, System::nanoTime );
    }

    /** Test seam: an injectable clock. */
    public TtlMemo( final Duration ttl, final int maxEntries, final LongSupplier nanoClock ) {
        if ( ttl.isNegative() || maxEntries < 1 ) throw new IllegalArgumentException( "ttl must be >= 0 and maxEntries >= 1" );
        this.ttlNanos = ttl.toNanos();
        this.maxEntries = maxEntries;
        this.nanoClock = nanoClock;
    }

    /** The memoised value for {@code key}, loading it with {@code loader} when absent, expired or invalidated. */
    public V get( final K key, final Supplier< V > loader ) {
        final Entry< V > hit = entries.get( key );
        if ( isLive( hit ) ) return hit.value();
        synchronized ( loadLock ) {
            final Entry< V > again = entries.get( key );
            if ( isLive( again ) ) return again.value();   // another caller loaded it while we waited
            final long gen = generation.get();
            final V value = loader.get();
            if ( entries.size() >= maxEntries ) entries.clear();
            entries.put( key, new Entry<>( value, nanoClock.getAsLong() + ttlNanos, gen ) );
            return value;
        }
    }

    private boolean isLive( final Entry< V > e ) {
        return e != null && e.generation() == generation.get() && nanoClock.getAsLong() - e.expiresAtNanos() < 0;
    }

    /** Forgets every value; the next {@link #get} of any key reloads. */
    public void invalidateAll() {
        generation.incrementAndGet();
        entries.clear();
    }
}
