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
package com.wikantik.auth.apikeys;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * What {@link ApiKeyService} found for each credential in the last minute, "nobody" included. A hit does no database work;
 * a miss that finds a record also has its {@code last_used_at} written, on another thread. A lookup that throws is not kept.
 */
final class VerifiedKeys {

    private static final Logger LOG = LogManager.getLogger( VerifiedKeys.class );

    /** Short TTL: a key revoked on another container keeps working at most this long. (Operator chose short-TTL-only.) */
    static final long TTL_SECONDS = 60L;

    private final Cache< String, Optional< ApiKeyService.Record > > found = Caffeine.newBuilder()
            .expireAfterWrite( Duration.ofSeconds( TTL_SECONDS ) )
            .maximumSize( 10_000 )
            .recordStats()
            .build();

    /** From a record's id to its entry, so that a revocation here takes effect at once. */
    private final ConcurrentHashMap< Integer, String > entryOf = new ConcurrentHashMap<>();

    /** Off-request-thread last_used_at writer so the metadata UPDATE never blocks a worker. */
    private final ExecutorService touchExecutor = Executors.newSingleThreadExecutor( r -> {
        final Thread t = new Thread( r, "apikey-touch" );
        t.setDaemon( true );
        return t;
    } );

    private final IntConsumer touch;
    private volatile BooleanSupplier touchGate = () -> true;

    /** @param touch writes the time of the last use of the record with this id */
    VerifiedKeys( final IntConsumer touch ) {
        this.touch = touch;
    }

    void setTouchGate( final BooleanSupplier touchGate ) {
        this.touchGate = Objects.requireNonNull( touchGate, "touchGate" );
    }

    Optional< ApiKeyService.Record > get( final String credential, final Supplier< Optional< ApiKeyService.Record > > lookup ) {
        return found.get( credential, k -> {
            final Optional< ApiKeyService.Record > looked = lookup.get();
            looked.ifPresent( rec -> {
                entryOf.put( rec.id(), k );
                if ( touchGate.getAsBoolean() ) {
                    touchExecutor.submit( () -> touch.accept( rec.id() ) );
                } else {
                    LOG.debug( "API key last-used touch dropped: container is not active" );
                }
            } );
            return looked;
        } );
    }

    void forget( final String credential ) {
        found.invalidate( credential );
    }

    void forget( final int id ) {
        final String credential = entryOf.remove( id );
        if ( credential != null ) {
            found.invalidate( credential );
        }
    }

    void forgetEveryRecord() {
        entryOf.values().forEach( found::invalidate );
        entryOf.clear();
    }

    CacheStats stats() {
        return found.stats();
    }
}
