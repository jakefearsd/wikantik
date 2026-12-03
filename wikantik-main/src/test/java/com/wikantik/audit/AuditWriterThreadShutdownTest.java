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
package com.wikantik.audit;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shutdown writes everything that was queued, retries included, and never waits forever. */
class AuditWriterThreadShutdownTest {

    private static AuditEntry entry( final String type ) {
        return AuditEntry.builder().eventTime( Instant.now() ).category( AuditCategory.ADMIN )
                .eventType( type ).actorType( "TEST" ).outcome( AuditOutcome.SUCCESS ).build();
    }

    @Test
    void drainWritesEveryQueuedEntry() throws Exception {
        final InMemoryAuditRepository repo = new InMemoryAuditRepository();
        final DefaultAuditService service = new DefaultAuditService( repo, 5_000 );
        for ( int i = 0; i < 1_000; i++ ) service.record( entry( "e" + i ) );
        final AuditWriterThread writer = new AuditWriterThread( service, repo, 1L );
        writer.start();

        assertTrue( writer.shutdownAndDrain( Duration.ofSeconds( 10 ) ) );

        final List< PersistedAuditEntry > rows = repo.query( null );
        assertEquals( 1_000, rows.size() );
        for ( int i = 0; i < rows.size(); i++ ) assertEquals( "e" + i, rows.get( i ).entry().eventType() );
    }

    /** First append interrupts the writer thread itself, then fails: the retry must still happen. */
    private static final class InterruptingRepository implements AuditRepository {
        final List< AuditEntry > persisted = new ArrayList<>();
        final AtomicBoolean first = new AtomicBoolean( true );
        volatile Thread writer;

        @Override public ChainHead chainHead() { return new ChainHead( 0L, AuditChainHasher.GENESIS_PREV_HASH ); }
        @Override public synchronized void append( final List< AuditEntry > entries ) {
            if ( first.getAndSet( false ) ) {
                writer.interrupt();
                throw new IllegalStateException( "audit append failed once" );
            }
            persisted.addAll( entries );
        }
        @Override public List< PersistedAuditEntry > query( final AuditQuery q ) { return List.of(); }
        @Override public Optional< Long > verifyChain( final long a, final long b ) { return Optional.empty(); }
    }

    @Test
    void drainRetriesAfterAnInterrupt() {
        final InterruptingRepository repo = new InterruptingRepository();
        final DefaultAuditService service = new DefaultAuditService( repo, 100 );
        service.record( entry( "x" ) );
        final AuditWriterThread writer = new AuditWriterThread( service, repo, 1L );
        repo.writer = writer;
        writer.start();

        assertTrue( writer.shutdownAndDrain( Duration.ofSeconds( 10 ) ) );

        synchronized ( repo ) {
            assertEquals( 1, repo.persisted.size() );
        }
    }

    @Test
    void shutdownIsBoundedWhenTheRepositoryHangs() throws Exception {
        final CountDownLatch release = new CountDownLatch( 1 );
        final CountDownLatch entered = new CountDownLatch( 1 );
        final AuditRepository hanging = new AuditRepository() {
            @Override public ChainHead chainHead() { return new ChainHead( 0L, AuditChainHasher.GENESIS_PREV_HASH ); }
            @Override public void append( final List< AuditEntry > entries ) {
                entered.countDown();
                try {
                    release.await();
                } catch ( final InterruptedException e ) {
                    Thread.currentThread().interrupt();
                }
            }
            @Override public List< PersistedAuditEntry > query( final AuditQuery q ) { return List.of(); }
            @Override public Optional< Long > verifyChain( final long a, final long b ) { return Optional.empty(); }
        };
        final DefaultAuditService service = new DefaultAuditService( hanging, 100 );
        service.record( entry( "a" ) );
        final AuditWriterThread writer = new AuditWriterThread( service, hanging, 1L );
        writer.start();
        try {
            assertTrue( entered.await( 5, java.util.concurrent.TimeUnit.SECONDS ) );
            final long t0 = System.nanoTime();
            assertFalse( writer.shutdownAndDrain( Duration.ofMillis( 500 ) ) );
            assertTrue( Duration.ofNanos( System.nanoTime() - t0 ).toMillis() < 2_000 );
        } finally {
            release.countDown();
            writer.join( 5_000 );
        }
    }

    @Test
    void shutdownReportsLossWhenTheRepositoryAlwaysFails() {
        final java.util.concurrent.atomic.AtomicReference< AuditWriterThread > ref = new java.util.concurrent.atomic.AtomicReference<>();
        // The repository fails only once shutdown has begun, so every drop happens after running went false.
        final AuditRepository failing = new AuditRepository() {
            @Override public ChainHead chainHead() { return new ChainHead( 0L, AuditChainHasher.GENESIS_PREV_HASH ); }
            @Override public void append( final List< AuditEntry > entries ) {
                final long give = System.nanoTime() + 10_000_000_000L;
                while ( ( ref.get() == null || !ref.get().isStopping() ) && System.nanoTime() < give ) Thread.onSpinWait();
                throw new IllegalStateException( "down" );
            }
            @Override public List< PersistedAuditEntry > query( final AuditQuery q ) { return List.of(); }
            @Override public Optional< Long > verifyChain( final long a, final long b ) { return Optional.empty(); }
        };
        final DefaultAuditService service = new DefaultAuditService( failing, 100 );
        for ( int i = 0; i < 5; i++ ) service.record( entry( "f" + i ) );
        final AuditWriterThread writer = new AuditWriterThread( service, failing, 1L );
        ref.set( writer );
        writer.start();

        final long t0 = System.nanoTime();
        assertFalse( writer.shutdownAndDrain( Duration.ofSeconds( 2 ) ) );
        assertTrue( Duration.ofNanos( System.nanoTime() - t0 ).toMillis() < 2_500 );
        // no log-capture helper for this logger is used here, so the summary ERROR itself is not asserted
    }
}
