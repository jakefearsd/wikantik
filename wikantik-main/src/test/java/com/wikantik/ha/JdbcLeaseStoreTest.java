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
package com.wikantik.ha;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.guard.GuardedDataSource;
import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@RequiresPostgres
class JdbcLeaseStoreTest {

    private static final Duration LEASE = Duration.ofSeconds( 30 );
    private static final Duration WINDOW = Duration.ofMinutes( 30 );

    private DataSource ds;
    private JdbcLeaseStore store;

    @BeforeEach
    void reset() throws Exception {
        ds = PostgresTestDb.createDataSource();
        store = new JdbcLeaseStore( ds );
        // The row is seeded by migration V101; nothing truncates ha_lease, so reset it in place.
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, "
                + "last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, "
                + "expires=now(), renewed=now() WHERE name='active'", ps -> { } );
    }

    private void expire() throws Exception {
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET expires = now() - interval '1 second' WHERE name='active'",
                ps -> { } );
    }

    private AcquireResult acquire( final String who, final long seen ) throws Exception {
        return store.acquire( who, seen, "2.9.0", LEASE, WINDOW );
    }

    @Test
    void firstAcquireIsPlannedAndEpochOne() throws Exception {
        assertEquals( new AcquireResult.Acquired( 1, TakeoverKind.PLANNED ), acquire( "a", 0 ) );
        final LeaseRow row = store.read();
        assertEquals( "a", row.holder() );
        assertFalse( row.released() );
        assertEquals( "2.9.0", row.holderVersion() );
        assertEquals( TakeoverKind.PLANNED, row.takeoverKind() );
        assertFalse( row.expired() );
    }

    @Test
    void acquireFailsWhileHeldAndUnexpired() throws Exception {
        acquire( "a", 0 );
        assertInstanceOf( AcquireResult.Lost.class, acquire( "b", 1 ) );
    }

    @Test
    void staleEpochLoses() throws Exception {
        acquire( "a", 0 );
        expire();
        assertInstanceOf( AcquireResult.Lost.class, acquire( "b", 0 ) );
    }

    @Test
    void acquireAfterExpiryIsUnplanned() throws Exception {
        store.acquire( "a", 0, "2.9.0", Duration.ofSeconds( 1 ), WINDOW );
        while ( !store.read().expired() ) Thread.sleep( 100 );
        assertEquals( new AcquireResult.Acquired( 2, TakeoverKind.UNPLANNED ), acquire( "b", 1 ) );
        final Boolean set = Jdbc.unguarded( ds ).queryOne(
                "SELECT last_unplanned_takeover IS NOT NULL FROM ha_lease WHERE name='active'", ps -> { },
                rs -> rs.getBoolean( 1 ) ).orElseThrow();
        assertTrue( set );
    }

    @Test
    void acquireAfterReleaseIsPlannedAndImmediate() throws Exception {
        acquire( "a", 0 );
        assertTrue( store.release( "a", 1 ) );
        assertEquals( new AcquireResult.Acquired( 2, TakeoverKind.PLANNED ), acquire( "b", 1 ) );
    }

    @Test
    void renewSucceedsAfterExpiryWithSameHolderAndEpoch() throws Exception {
        acquire( "a", 0 );
        expire();
        assertTrue( store.read().expired() );
        assertTrue( store.renew( "a", 1, LEASE ) );
        assertFalse( store.read().expired() );
    }

    @Test
    void renewFailsAfterTakeover() throws Exception {
        acquire( "a", 0 );
        expire();
        acquire( "b", 1 );
        assertFalse( store.renew( "a", 1, LEASE ) );
        assertTrue( store.renew( "b", 2, LEASE ) );
    }

    @Test
    void releaseByOtherHolderFails() throws Exception {
        acquire( "a", 0 );
        assertFalse( store.release( "b", 1 ) );
        assertFalse( store.read().released() );
    }

    @Test
    void holdBlocksAcquire() throws Exception {
        acquire( "a", 0 );
        store.setHold( true );
        store.release( "a", 1 );
        assertInstanceOf( AcquireResult.Lost.class, acquire( "b", 1 ) );
        final LeaseRow row = store.read();
        assertEquals( 1, row.epoch() );
        assertTrue( row.released() );
        assertTrue( row.hold() );
    }

    @Test
    void secondUnplannedInsideWindowSetsHoldInstead() throws Exception {
        acquire( "a", 0 );
        expire();
        assertEquals( new AcquireResult.Acquired( 2, TakeoverKind.UNPLANNED ), acquire( "b", 1 ) );
        expire();
        assertEquals( new AcquireResult.Suppressed( 2 ), acquire( "a", 2 ) );
        final LeaseRow row = store.read();
        assertEquals( "b", row.holder() );
        assertEquals( 2, row.epoch() );
        assertTrue( row.hold() );
    }

    @Test
    void plannedHandoverDoesNotCountTowardTheWindow() throws Exception {
        acquire( "a", 0 );
        expire();
        final Duration shortWindow = Duration.ofSeconds( 1 );
        assertEquals( new AcquireResult.Acquired( 2, TakeoverKind.UNPLANNED ),
                store.acquire( "b", 1, "v", LEASE, shortWindow ) );
        Thread.sleep( 1100 );
        store.release( "b", 2 );
        assertEquals( new AcquireResult.Acquired( 3, TakeoverKind.PLANNED ),
                store.acquire( "a", 2, "v", LEASE, shortWindow ) );
        expire();
        assertEquals( new AcquireResult.Acquired( 4, TakeoverKind.UNPLANNED ),
                store.acquire( "b", 3, "v", LEASE, shortWindow ) );
    }

    @Test
    void twoContendersExactlyOneWins() throws Exception {
        final CyclicBarrier barrier = new CyclicBarrier( 2 );
        final ExecutorService pool = Executors.newFixedThreadPool( 2 );
        try {
            final Future< AcquireResult > fa = pool.submit( contender( barrier, "a" ) );
            final Future< AcquireResult > fb = pool.submit( contender( barrier, "b" ) );
            final AcquireResult ra = fa.get();
            final AcquireResult rb = fb.get();
            final long wins = java.util.stream.Stream.of( ra, rb )
                    .filter( r -> r instanceof AcquireResult.Acquired ).count();
            final long losses = java.util.stream.Stream.of( ra, rb )
                    .filter( r -> r instanceof AcquireResult.Lost ).count();
            assertEquals( 1, wins );
            assertEquals( 1, losses );
            assertEquals( 1, store.read().epoch() );
        } finally {
            pool.shutdownNow();
        }
    }

    private Callable< AcquireResult > contender( final CyclicBarrier barrier, final String who ) {
        return () -> {
            barrier.await();
            return acquire( who, 0 );
        };
    }

    @Test
    void writesSucceedOnAReadOnlySessionDefault() throws Exception {
        final WriteGuard closed = new WriteGuard() {
            @Override public boolean isOpen() { return false; }
            @Override public String describe() { return "closed for test"; }
        };
        final JdbcLeaseStore guarded = new JdbcLeaseStore( new GuardedDataSource( ds, closed ) );
        assertEquals( new AcquireResult.Acquired( 1, TakeoverKind.PLANNED ),
                guarded.acquire( "a", 0, "2.9.0", LEASE, WINDOW ) );
    }
}
