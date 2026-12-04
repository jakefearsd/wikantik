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
        final long deadline = System.nanoTime() + Duration.ofSeconds( 15 ).toNanos();
        while ( !store.read().expired() ) {
            assertTrue( System.nanoTime() < deadline, "lease never expired" );
            Thread.sleep( 100 );
        }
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
    void releaseKeepsTheHolderVersionAndStampsTheReleaseInstantOnTheDatabaseClock() throws Exception {
        acquire( "a", 0 );
        final LeaseRow before = store.read();
        assertTrue( store.release( "a", 1 ) );
        final LeaseRow row = store.read();
        assertTrue( row.released() );
        assertEquals( "2.9.0", row.holderVersion(), "the young-version rule reads holder_version after a release" );
        assertTrue( row.now() != null && before.now() != null, "a read carries the database's now()" );
        assertFalse( row.expires().isBefore( before.now() ), "expires is the release instant (after the read before)" );
        assertFalse( row.expires().isAfter( row.now() ), "and not after the read that follows it" );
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
    void clearingTheHoldResetsTheWindowSoTheNextAcquireProceeds() throws Exception {
        acquire( "a", 0 );
        expire();
        assertEquals( new AcquireResult.Acquired( 2, TakeoverKind.UNPLANNED ), acquire( "b", 1 ) );
        expire();
        assertEquals( new AcquireResult.Suppressed( 2 ), acquire( "a", 2 ) );
        assertTrue( store.read().hold() );
        store.setHold( false );
        assertFalse( store.read().hold() );
        assertEquals( new AcquireResult.Acquired( 3, TakeoverKind.UNPLANNED ), acquire( "a", 2 ) );
    }

    @Test
    void clearingWhenNoHoldIsSetLeavesTheWindowAlone() throws Exception {
        acquire( "a", 0 );
        expire();
        assertEquals( new AcquireResult.Acquired( 2, TakeoverKind.UNPLANNED ), acquire( "b", 1 ) );
        assertFalse( store.read().hold() );
        store.setHold( false );                // an idempotent DELETE /admin/ha/hold with no hold set
        expire();
        assertEquals( new AcquireResult.Suppressed( 2 ), acquire( "a", 2 ),
                "the window of the unplanned takeover still holds" );
    }

    @Test
    void settingTheHoldLeavesTheWindowAlone() throws Exception {
        acquire( "a", 0 );
        expire();
        acquire( "b", 1 );
        final Object before = Jdbc.unguarded( ds ).queryOne( "SELECT last_unplanned_takeover FROM ha_lease "
                + "WHERE name='active'", ps -> { }, rs -> rs.getTimestamp( 1 ) ).orElse( null );
        assertNotNull( before );
        store.setHold( true );
        final Object after = Jdbc.unguarded( ds ).queryOne( "SELECT last_unplanned_takeover FROM ha_lease "
                + "WHERE name='active'", ps -> { }, rs -> rs.getTimestamp( 1 ) ).orElse( null );
        assertEquals( before, after );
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
        // A plain delegating DataSource (not a GuardedDataSource, so Jdbc.unguarded cannot unwrap it) whose
        // every connection starts with a read-only session default.
        final DataSource readOnly = ( DataSource ) java.lang.reflect.Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class< ? >[] { DataSource.class }, ( proxy, m, args ) -> {
                    try {
                        final Object r = m.invoke( ds, args );
                        if ( "getConnection".equals( m.getName() ) ) {
                            try ( java.sql.Statement st = ( ( java.sql.Connection ) r ).createStatement() ) {
                                st.execute( "SET default_transaction_read_only = on" );
                            }
                        }
                        return r;
                    } catch ( final java.lang.reflect.InvocationTargetException e ) {
                        throw e.getCause();
                    }
                } );
        final java.sql.SQLException refused = assertThrows( java.sql.SQLException.class,
                () -> new Jdbc( readOnly ).update( "UPDATE ha_lease SET hold = false WHERE name='active'", ps -> { } ) );
        assertEquals( "25006", refused.getSQLState() );

        final JdbcLeaseStore ro = new JdbcLeaseStore( readOnly );
        assertEquals( new AcquireResult.Acquired( 1, TakeoverKind.PLANNED ),
                ro.acquire( "a", 0, "2.9.0", LEASE, WINDOW ) );
        assertTrue( ro.renew( "a", 1, LEASE ) );
    }

    @Test
    void acquireBlocksOnAConcurrentWriterAndThenLoses() throws Exception {
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try ( java.sql.Connection other = ds.getConnection() ) {
            other.setAutoCommit( false );
            try ( java.sql.Statement st = other.createStatement() ) {
                st.execute( "UPDATE ha_lease SET epoch = 1, holder = 'a' WHERE name = 'active'" );
            }
            final Future< AcquireResult > pending = pool.submit( () -> acquire( "b", 0 ) );
            final long deadline = System.nanoTime() + Duration.ofSeconds( 10 ).toNanos();
            boolean blocked = false;
            while ( !blocked && System.nanoTime() < deadline ) {
                blocked = Jdbc.unguarded( ds ).queryOne(
                        "SELECT count(*) > 0 FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                        + "AND query LIKE 'WITH cur AS%'", ps -> { }, rs -> rs.getBoolean( 1 ) ).orElse( false );
                if ( !blocked ) Thread.sleep( 50 );
            }
            assertTrue( blocked, "acquire never blocked on the row lock" );
            other.commit();
            assertInstanceOf( AcquireResult.Lost.class, pending.get( 10, java.util.concurrent.TimeUnit.SECONDS ) );
        } finally {
            pool.shutdownNow();
        }
        final LeaseRow row = store.read();
        assertEquals( 1, row.epoch() );
        assertEquals( "a", row.holder() );
    }
}
