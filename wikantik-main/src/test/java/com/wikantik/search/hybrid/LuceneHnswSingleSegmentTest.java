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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf O1 (2026-12-18): the HNSW index must serve from ONE segment (one graph walk per query, not one per
 * segment), without changing which chunks a query returns, and a background merge must never lose or
 * resurrect a concurrent save.
 */
class LuceneHnswSingleSegmentTest {

    private static final int DIM = 16;
    private static final HnswParams PARAMS = new HnswParams( 16, 64, 100 );

    private static float[] randomUnit( final Random rnd, final int dim ) {
        final float[] v = new float[ dim ];
        double n = 0;
        for ( int i = 0; i < dim; i++ ) {
            v[ i ] = ( float ) rnd.nextGaussian();
            n += v[ i ] * v[ i ];
        }
        final float inv = ( float ) ( 1.0 / Math.sqrt( n ) );
        for ( int i = 0; i < dim; i++ ) v[ i ] *= inv;
        return v;
    }

    private static double cosine( final float[] a, final float[] b ) {
        double d = 0;
        for ( int i = 0; i < a.length; i++ ) d += a[ i ] * b[ i ];
        return d;
    }

    private static List< UUID > exactTop( final Map< UUID, float[] > corpus, final float[] q, final int k ) {
        final List< Map.Entry< UUID, float[] > > all = new ArrayList<>( corpus.entrySet() );
        all.sort( Comparator.comparingDouble( ( Map.Entry< UUID, float[] > e ) -> -cosine( q, e.getValue() ) ) );
        final List< UUID > out = new ArrayList<>();
        for ( int i = 0; i < Math.min( k, all.size() ); i++ ) out.add( all.get( i ).getKey() );
        return out;
    }

    private static Map< UUID, float[] > fixtureCorpus( final int n, final long seed ) {
        final Random rnd = new Random( seed );
        final Map< UUID, float[] > corpus = new HashMap<>();
        for ( int i = 0; i < n; i++ ) {
            corpus.put( new UUID( rnd.nextLong(), rnd.nextLong() ), randomUnit( rnd, DIM ) );
        }
        return corpus;
    }

    private static void awaitSegments( final LuceneHnswChunkVectorIndex idx, final int want ) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 30_000;
        while ( idx.segmentCount() != want && System.currentTimeMillis() < deadline ) {
            Thread.sleep( 20 );
        }
        assertEquals( want, idx.segmentCount(), "segment count did not settle" );
    }

    /** Pin: today's results on a fixture corpus equal exact brute force (small corpus, ef >> k). */
    @Test
    void fixtureTopKMatchesExactBruteForce() {
        final Map< UUID, float[] > corpus = fixtureCorpus( 400, 42L );
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( DIM, PARAMS, 50 );
        corpus.forEach( ( id, v ) -> idx.addOrReplace( id, "P" + id.getLeastSignificantBits() % 7, v ) );
        idx.commitAndRefresh();
        final Random rnd = new Random( 7 );
        for ( int q = 0; q < 20; q++ ) {
            final float[] qv = randomUnit( rnd, DIM );
            final List< UUID > got = idx.topKChunks( qv, 10 ).stream().map( ScoredChunk::chunkId ).toList();
            assertEquals( exactTop( corpus, qv, 10 ), got, "top-10 changed for query " + q );
        }
    }

    /** Mechanism: a burst of small saves ends up in one segment, results unchanged. */
    @Test
    void upsertBurstSettlesToOneSegmentWithUnchangedResults() throws Exception {
        final Map< UUID, float[] > corpus = fixtureCorpus( 400, 43L );
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( DIM, PARAMS, 50 );
        final List< Map.Entry< UUID, float[] > > entries = new ArrayList<>( corpus.entrySet() );
        for ( int i = 0; i < entries.size(); i += 5 ) {   // 80 small commits, as 80 saves would
            for ( int j = i; j < Math.min( i + 5, entries.size() ); j++ ) {
                idx.addOrReplace( entries.get( j ).getKey(), "P", entries.get( j ).getValue() );
            }
            idx.commitAndRefresh();
        }
        awaitSegments( idx, 1 );
        final Random rnd = new Random( 8 );
        for ( int q = 0; q < 20; q++ ) {
            final float[] qv = randomUnit( rnd, DIM );
            assertEquals( exactTop( corpus, qv, 10 ),
                idx.topKChunks( qv, 10 ).stream().map( ScoredChunk::chunkId ).toList() );
        }
    }

    /** Mechanism: a reload through the production constructor publishes exactly one segment. */
    @Test
    void reloadPublishesOneSegment() throws Exception {
        final int dim = 512;
        final int n = 9000;   // raw vectors alone exceed Lucene's default 16 MB RAM buffer
        final Random rnd = new Random( 5 );
        final float[][] vecs = new float[ n ][];
        final UUID[] ids = new UUID[ n ];
        for ( int i = 0; i < n; i++ ) {
            vecs[ i ] = randomUnit( rnd, dim );
            ids[ i ] = new UUID( rnd.nextLong(), rnd.nextLong() );
        }
        final AtomicInteger cur = new AtomicInteger( -1 );
        final java.sql.ResultSet rs = org.mockito.Mockito.mock( java.sql.ResultSet.class );
        org.mockito.Mockito.when( rs.next() ).thenAnswer( inv -> cur.incrementAndGet() < n );
        org.mockito.Mockito.when( rs.getObject( 1, UUID.class ) ).thenAnswer( inv -> ids[ cur.get() ] );
        org.mockito.Mockito.when( rs.getString( 2 ) ).thenReturn( "Page" );
        org.mockito.Mockito.when( rs.getInt( 3 ) ).thenReturn( dim );
        org.mockito.Mockito.when( rs.getBytes( 4 ) ).thenAnswer( inv -> {
            final java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate( dim * Float.BYTES )
                .order( java.nio.ByteOrder.LITTLE_ENDIAN );
            for ( final float f : vecs[ cur.get() ] ) bb.putFloat( f );
            return bb.array();
        } );
        final java.sql.PreparedStatement ps = org.mockito.Mockito.mock( java.sql.PreparedStatement.class );
        org.mockito.Mockito.when( ps.executeQuery() ).thenReturn( rs );
        final java.sql.Connection conn = org.mockito.Mockito.mock( java.sql.Connection.class );
        org.mockito.Mockito.when( conn.prepareStatement( org.mockito.ArgumentMatchers.anyString() ) ).thenReturn( ps );
        final javax.sql.DataSource ds = org.mockito.Mockito.mock( javax.sql.DataSource.class );
        org.mockito.Mockito.when( ds.getConnection() ).thenReturn( conn );

        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( ds, "m", dim, PARAMS );
        assertEquals( n, idx.size() );
        assertEquals( 1, idx.segmentCount(), "boot reload must publish a single segment" );

        cur.set( -1 );
        assertTrue( idx.reload() );
        assertEquals( n, idx.size() );
        assertEquals( 1, idx.segmentCount(), "a reload must publish a single segment" );
        assertEquals( ids[ 17 ], idx.topKChunks( vecs[ 17 ], 1 ).get( 0 ).chunkId() );
    }

    /** A save racing the background merge is neither lost nor resurrected. */
    @Test
    void saveDuringMergeIsVisibleAndDeleteStaysGone() throws Exception {
        final Map< UUID, float[] > corpus = fixtureCorpus( 600, 44L );
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( DIM, PARAMS, 0 );
        for ( final var e : corpus.entrySet() ) idx.addOrReplace( e.getKey(), "P", e.getValue() );
        idx.commitAndRefresh();

        final Random rnd = new Random( 9 );
        final Map< UUID, float[] > added = new HashMap<>();
        final List< UUID > deleted = new ArrayList<>();
        final List< UUID > victims = new ArrayList<>( corpus.keySet() );
        for ( int i = 0; i < 120; i++ ) {
            final UUID id = new UUID( rnd.nextLong(), rnd.nextLong() );
            final float[] v = randomUnit( rnd, DIM );
            idx.addOrReplace( id, "N", v );
            added.put( id, v );
            final UUID victim = victims.get( i );
            idx.delete( victim );
            deleted.add( victim );
            assertTrue( idx.commitAndRefresh() );
            // visible immediately, exactly as before, even while a merge may be running
            assertEquals( id, idx.topKChunks( v, 1 ).get( 0 ).chunkId(), "fresh save not visible at step " + i );
            final float[] vv = corpus.get( victim );
            assertTrue( idx.topKChunks( vv, 5 ).stream().noneMatch( s -> s.chunkId().equals( victim ) ),
                "deleted chunk resurfaced at step " + i );
        }
        awaitSegments( idx, 1 );
        assertEquals( corpus.size() + added.size() - deleted.size(), idx.size() );
        for ( final var e : added.entrySet() ) {
            assertEquals( e.getKey(), idx.topKChunks( e.getValue(), 1 ).get( 0 ).chunkId() );
        }
        for ( final UUID d : deleted ) {
            assertTrue( idx.topKChunks( corpus.get( d ), 5 ).stream().noneMatch( s -> s.chunkId().equals( d ) ) );
        }
    }
}
