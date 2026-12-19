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
package com.wikantik.search.hybrid;

import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Review fixes I-1 and I-2 for the HNSW index: a reload is never published half-built (by a background merge or a
 * save's commit), a failed reload leaves the prior complete index serving, a save/delete racing a reload is
 * honoured afterwards, and the disposable index is never fsynced.
 */
class LuceneHnswReloadSafetyTest {

    private static final int DIM = 8;
    private static final HnswParams PARAMS = new HnswParams( 16, 64, 100 );

    /** An in-memory stand-in for content_chunk_embeddings behind a mocked DataSource. */
    private static final class FakeDb {
        final Map< UUID, float[] > table = new LinkedHashMap<>();
        volatile int blockAtRow = -1;
        volatile int failAtRow = -1;
        final CountDownLatch reached = new CountDownLatch( 1 );
        final CountDownLatch release = new CountDownLatch( 1 );

        synchronized List< Map.Entry< UUID, float[] > > snapshot() {
            return new ArrayList<>( table.entrySet() );
        }

        DataSource dataSource() throws SQLException {
            final DataSource ds = mock( DataSource.class );
            final Connection conn = mock( Connection.class );
            when( ds.getConnection() ).thenReturn( conn );
            when( conn.createArrayOf( eq( "uuid" ), any( Object[].class ) ) ).thenAnswer( inv -> {
                final java.sql.Array a = mock( java.sql.Array.class );
                when( a.getArray() ).thenReturn( inv.getArgument( 1 ) );
                return a;
            } );
            when( conn.prepareStatement( anyString() ) ).thenAnswer( inv -> statement( ( String ) inv.getArgument( 0 ) ) );
            return ds;
        }

        private PreparedStatement statement( final String sql ) throws SQLException {
            final PreparedStatement ps = mock( PreparedStatement.class );
            final AtomicReference< Object[] > ids = new AtomicReference<>();
            org.mockito.Mockito.doAnswer( inv -> {
                ids.set( ( Object[] ) ( ( java.sql.Array ) inv.getArgument( 1 ) ).getArray() );
                return null;
            } ).when( ps ).setArray( anyInt(), any( java.sql.Array.class ) );
            final boolean byIds = sql.contains( "ANY" );
            when( ps.executeQuery() ).thenAnswer( inv -> {
                final List< Map.Entry< UUID, float[] > > rows = snapshot();   // a DB snapshot, taken now
                if ( byIds ) {
                    final List< Object > wanted = List.of( ids.get() );
                    rows.removeIf( e -> !wanted.contains( e.getKey() ) );
                }
                return resultSet( rows, !byIds );
            } );
            return ps;
        }

        private ResultSet resultSet( final List< Map.Entry< UUID, float[] > > rows, final boolean gated ) throws SQLException {
            final ResultSet rs = mock( ResultSet.class );
            final AtomicInteger cur = new AtomicInteger( -1 );
            when( rs.next() ).thenAnswer( inv -> {
                final int row = cur.incrementAndGet();
                if ( gated && row == failAtRow ) throw new SQLException( "injected failure at row " + row );
                if ( gated && row == blockAtRow ) {
                    reached.countDown();
                    release.await( 60, TimeUnit.SECONDS );
                }
                return row < rows.size();
            } );
            when( rs.getObject( 1, UUID.class ) ).thenAnswer( inv -> rows.get( cur.get() ).getKey() );
            when( rs.getString( 2 ) ).thenReturn( "Page" );
            when( rs.getInt( 3 ) ).thenReturn( DIM );
            when( rs.getBytes( 4 ) ).thenAnswer( inv -> {
                final ByteBuffer bb = ByteBuffer.allocate( DIM * Float.BYTES ).order( ByteOrder.LITTLE_ENDIAN );
                for ( final float f : rows.get( cur.get() ).getValue() ) bb.putFloat( f );
                return bb.array();
            } );
            return rs;
        }
    }

    private static float[] randomUnit( final Random rnd ) {
        final float[] v = new float[ DIM ];
        double n = 0;
        for ( int i = 0; i < DIM; i++ ) {
            v[ i ] = ( float ) rnd.nextGaussian();
            n += v[ i ] * v[ i ];
        }
        for ( int i = 0; i < DIM; i++ ) v[ i ] /= ( float ) Math.sqrt( n );
        return v;
    }

    private static List< UUID > fill( final FakeDb db, final int n, final long seed ) {
        final Random rnd = new Random( seed );
        final List< UUID > ids = new ArrayList<>();
        for ( int i = 0; i < n; i++ ) {
            final UUID id = new UUID( rnd.nextLong(), rnd.nextLong() );
            db.table.put( id, randomUnit( rnd ) );
            ids.add( id );
        }
        return ids;
    }

    private static Thread reloadInThread( final LuceneHnswChunkVectorIndex idx ) {
        final Thread t = new Thread( idx::reload, "test-reload" );
        t.start();
        return t;
    }

    /** I-1: a debounced merge firing mid-reload must not publish the wiped / half-loaded state. */
    @Test
    void mergeFiringDuringReloadDoesNotPublishPartialState() throws Exception {
        final FakeDb db = new FakeDb();
        fill( db, 40, 1L );
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( db.dataSource(), "m", DIM, PARAMS );
        assertEquals( 40, idx.size() );
        idx.mergeDelayForTesting( 100 );
        final Random rnd = new Random( 2 );
        for ( int i = 0; i < 3; i++ ) {          // small segments: arms the debounced merge
            idx.addOrReplace( UUID.randomUUID(), "Extra", randomUnit( rnd ) );
            idx.commitAndRefresh();
        }
        assertEquals( 43, idx.size() );

        db.blockAtRow = 10;
        final Thread reload = reloadInThread( idx );
        assertTrue( db.reached.await( 30, TimeUnit.SECONDS ), "reload never reached the blocked row" );
        Thread.sleep( 800 );                       // the 100 ms merge fires (and retries) inside this window
        assertEquals( 43, idx.size(), "a merge published the half-loaded reload" );
        assertTrue( idx.isReady() );
        db.release.countDown();
        reload.join( 60_000 );
        assertEquals( 40, idx.size() );
    }

    /** I-1: a reload that fails partway leaves searches on the previous complete index, even after later commits. */
    @Test
    void failedReloadLeavesThePreviousIndexServing() throws Exception {
        final FakeDb db = new FakeDb();
        final List< UUID > ids = fill( db, 40, 3L );
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( db.dataSource(), "m", DIM, PARAMS );
        assertEquals( 40, idx.size() );

        db.failAtRow = 15;
        assertFalse( idx.reload() );
        idx.commitAndRefresh();                    // what the next save (or merge) does
        assertEquals( 40, idx.size(), "the failed reload's partial state became visible" );
        assertTrue( idx.isReady() );
        assertEquals( ids.get( 7 ), idx.topKChunks( db.table.get( ids.get( 7 ) ), 1 ).get( 0 ).chunkId() );

        db.failAtRow = -1;
        assertTrue( idx.reload() );
        assertEquals( 40, idx.size() );
    }

    /** Review focus: a save and a delete landing during a reload are visible / gone right after it. */
    @Test
    void saveAndDeleteDuringReloadAreHonouredAfterIt() throws Exception {
        final FakeDb db = new FakeDb();
        final List< UUID > ids = fill( db, 40, 4L );
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( db.dataSource(), "m", DIM, PARAMS );

        db.blockAtRow = 10;
        final Thread reload = reloadInThread( idx );
        assertTrue( db.reached.await( 30, TimeUnit.SECONDS ) );

        final UUID fresh = new UUID( 7, 7 );
        final float[] freshVec = randomUnit( new Random( 99 ) );
        final UUID victim = ids.get( 30 );        // not yet streamed by the blocked reload
        final float[] victimVec = db.table.get( victim );
        synchronized ( db ) {
            db.table.put( fresh, freshVec );
            db.table.remove( victim );
        }
        idx.upsertChunks( List.of( fresh, victim ) );
        db.release.countDown();
        reload.join( 60_000 );
        idx.upsertChunks( List.of() );             // no-op; the replay already ran when the reload ended

        assertEquals( fresh, idx.topKChunks( freshVec, 1 ).get( 0 ).chunkId(), "the save was lost" );
        assertTrue( idx.topKChunks( victimVec, 5 ).stream().noneMatch( s -> s.chunkId().equals( victim ) ),
            "the delete was undone by the reload" );
        assertEquals( 40, idx.size() );
    }

    /**
     * A1: a reload still streaming rows when the index is closed (a standby's catch-up at shutdown) stops: it does not
     * log every remaining row as "corrupt vector bytes", it is reported once, and {@code close()} returns promptly.
     */
    @Test
    void closeDuringReloadAbandonsItQuietly( @TempDir final Path work ) throws Exception {
        final FakeDb db = new FakeDb();
        fill( db, 40, 6L );
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( db.dataSource(), "m", DIM, PARAMS, work );
        assertEquals( 40, idx.size() );

        db.blockAtRow = 10;
        try ( LogCapture log = new LogCapture( LuceneHnswChunkVectorIndex.class, Level.DEBUG ) ) {
            final Thread reload = reloadInThread( idx );
            assertTrue( db.reached.await( 30, TimeUnit.SECONDS ), "reload never reached the blocked row" );
            final long[] closeMillis = { -1 };
            final Thread closer = new Thread( () -> {
                final long t0 = System.nanoTime();
                idx.close();
                closeMillis[ 0 ] = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - t0 );
            }, "test-close" );
            closer.start();
            Thread.sleep( 300 );                   // close() is now under way while the reload is parked mid-stream
            db.release.countDown();
            closer.join( 30_000 );
            reload.join( 30_000 );
            assertFalse( closer.isAlive(), "close() never returned" );
            assertFalse( reload.isAlive(), "the reload never ended" );
            assertTrue( closeMillis[ 0 ] >= 0 && closeMillis[ 0 ] < 12_000, "close() took " + closeMillis[ 0 ] + " ms" );

            final List< String > lines = log.events().stream()
                .map( LogEvent::getMessage ).map( org.apache.logging.log4j.message.Message::getFormattedMessage ).toList();
            assertTrue( lines.stream().noneMatch( l -> l.contains( "corrupt" ) ),
                "a closed index was reported as corrupt vector bytes: " + lines.size() + " line(s), first " + lines );
            assertTrue( lines.size() <= 1, "the abandoned reload must log at most one line: " + lines );
            assertTrue( log.at( Level.WARN ).isEmpty(), "an abandoned reload at shutdown is not a warning: " + lines );
        }
    }

    /** A1 rider (Task 1 m-1): a writer that is closed under a live index makes a save's commit answer false, not throw. */
    @Test
    void commitOnAClosedWriterAnswersFalse() throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( DIM, PARAMS );
        idx.addOrReplace( UUID.randomUUID(), "P", randomUnit( new Random( 8 ) ) );
        assertTrue( idx.commitAndRefresh() );
        final Field f = LuceneHnswChunkVectorIndex.class.getDeclaredField( "writer" );
        f.setAccessible( true );
        ( ( org.apache.lucene.index.IndexWriter ) f.get( idx ) ).rollback();   // as if a reopen had failed
        assertFalse( idx.commitAndRefresh(), "a closed writer must take the reload fallback" );
        idx.close();
    }

    /** A1 guard: a row whose bytes really are corrupt is still skipped with its WARN. */
    @Test
    void genuinelyCorruptVectorStillWarns() throws Exception {
        final UUID bad = UUID.randomUUID();
        final ResultSet rs = mock( ResultSet.class );
        when( rs.next() ).thenReturn( true, false );
        when( rs.getObject( 1, UUID.class ) ).thenReturn( bad );
        when( rs.getString( 2 ) ).thenReturn( "PageBad" );
        when( rs.getInt( 3 ) ).thenReturn( DIM );
        when( rs.getBytes( 4 ) ).thenReturn( new byte[ Float.BYTES ] );   // one float, not DIM
        final PreparedStatement ps = mock( PreparedStatement.class );
        when( ps.executeQuery() ).thenReturn( rs );
        final Connection conn = mock( Connection.class );
        when( conn.prepareStatement( anyString() ) ).thenReturn( ps );
        final DataSource ds = mock( DataSource.class );
        when( ds.getConnection() ).thenReturn( conn );

        try ( LogCapture log = new LogCapture( LuceneHnswChunkVectorIndex.class, Level.WARN ) ) {
            final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( ds, "m", DIM, PARAMS );
            assertEquals( 0, idx.size() );
            assertTrue( log.at( Level.WARN ).stream()
                    .anyMatch( e -> e.getMessage().getFormattedMessage().contains( "corrupt vector bytes" )
                        && e.getMessage().getFormattedMessage().contains( bad.toString() ) ),
                "the corrupt row lost its WARN" );
            idx.close();
        }
    }

    /** I-2: Lucene asks for fsyncs; the directory swallows them, and the commit-on-close write is off. */
    @Test
    void theMappedDirectoryNeverFsyncs( @TempDir final Path work ) throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( DIM, PARAMS, 50, work );
        final Random rnd = new Random( 5 );
        for ( int i = 0; i < 20; i++ ) idx.addOrReplace( UUID.randomUUID(), "P", randomUnit( rnd ) );
        assertTrue( idx.commitAndRefresh() );

        final Field f = LuceneHnswChunkVectorIndex.class.getDeclaredField( "directory" );
        f.setAccessible( true );
        final Object dir = f.get( idx );
        assertEquals( "NoSyncDirectory", dir.getClass().getSimpleName(), "index directory must not fsync" );
        final Method m = dir.getClass().getDeclaredMethod( "suppressedSyncs" );
        m.setAccessible( true );
        assertTrue( ( Long ) m.invoke( dir ) > 0, "Lucene's sync requests must have reached (and been dropped by) the directory" );
        idx.close();
    }
}
