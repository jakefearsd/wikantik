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

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlatVectorTopKTest {

    private static UUID[] ids( final int n ) {
        final UUID[] ids = new UUID[ n ];
        for ( int i = 0; i < n; i++ ) {
            ids[ i ] = UUID.randomUUID();
        }
        return ids;
    }

    private static String[] pages( final int n ) {
        final String[] p = new String[ n ];
        for ( int i = 0; i < n; i++ ) {
            p[ i ] = "P" + i;
        }
        return p;
    }

    @Test
    void equalScoreDoesNotDisplaceCurrentMinimum() {
        // Three rows all scoring 1.0 against the query; k=2 keeps the first two rows seen.
        final UUID[] ids = ids( 3 );
        final float[] flat = { 1f, 0f,  1f, 0f,  1f, 0f };
        final List< ScoredChunk > top = FlatVectorTopK.topK( ids, pages( 3 ), flat, 2, new float[] { 1f, 0f }, 2 );
        assertEquals( 2, top.size() );
        final List< String > names = top.stream().map( ScoredChunk::pageName ).toList();
        assertTrue( names.contains( "P0" ) && names.contains( "P1" ), "got " + names );
        assertTrue( !names.contains( "P2" ), "later equal row must not displace: " + names );
        // Pinned current behaviour: ties come out later-row-first (min-heap pop order, reversed).
        assertEquals( List.of( "P1", "P0" ), names );
    }

    @Test
    void strictlyGreaterLaterRowDisplacesMinimum() {
        final UUID[] ids = ids( 3 );
        final float[] flat = { 1f, 0f,  2f, 0f,  3f, 0f };
        final List< ScoredChunk > top = FlatVectorTopK.topK( ids, pages( 3 ), flat, 2, new float[] { 1f, 0f }, 2 );
        assertEquals( List.of( "P2", "P1" ), top.stream().map( ScoredChunk::pageName ).toList() );
        assertEquals( ids[ 2 ], top.get( 0 ).chunkId() );
        assertEquals( 3.0, top.get( 0 ).score(), 1e-6 );
    }

    @Test
    void kLargerThanRowCountReturnsAllRowsBestFirst() {
        final UUID[] ids = ids( 3 );
        final float[] flat = { 1f, 0f,  3f, 0f,  2f, 0f };
        final List< ScoredChunk > top = FlatVectorTopK.topK( ids, pages( 3 ), flat, 2, new float[] { 1f, 0f }, 50 );
        assertEquals( List.of( "P1", "P2", "P0" ), top.stream().map( ScoredChunk::pageName ).toList() );
    }

    @Test
    void zeroQueryVectorScoresEverythingZeroAndKeepsEarliestRows() {
        final UUID[] ids = ids( 3 );
        final float[] flat = { 1f, 0f,  3f, 0f,  2f, 0f };
        final List< ScoredChunk > top = FlatVectorTopK.topK( ids, pages( 3 ), flat, 2, new float[] { 0f, 0f }, 2 );
        assertEquals( 2, top.size() );
        for ( final ScoredChunk c : top ) {
            assertEquals( 0.0, c.score(), 0.0 );
        }
        // All scores tie, so the first k rows are retained (pinned current behaviour).
        assertEquals( List.of( "P1", "P0" ), top.stream().map( ScoredChunk::pageName ).toList() );
    }

    @Test
    void emptyBufferYieldsEmptyResult() {
        assertTrue( FlatVectorTopK.topK( new UUID[ 0 ], new String[ 0 ], new float[ 0 ], 2, new float[] { 1f, 0f }, 5 ).isEmpty() );
    }
}
