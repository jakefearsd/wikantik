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
package com.wikantik.knowledge.bundle;

import com.wikantik.testing.Fuzz;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class PageCapSectionRerankerTest {

    private final PageCapSectionReranker reranker = new PageCapSectionReranker( 3 );

    private static CandidateSection sec( final String page, final int n ) {
        return new CandidateSection( page, List.of( "Top", "S" + n ), "text " + page + n, 0.5 );
    }

    @Test
    void fourthSectionMovesBehindTheNextPage() {
        final CandidateSection a1 = sec( "A", 1 ), a2 = sec( "A", 2 ), a3 = sec( "A", 3 ), a4 = sec( "A", 4 );
        final CandidateSection b1 = sec( "B", 1 );
        assertEquals( List.of( a1, a2, a3, b1, a4 ), reranker.rerank( "q", List.of( a1, a2, a3, a4, b1 ) ) );
    }

    @Test
    void overflowKeepsOriginalOrder() {
        final CandidateSection a1 = sec( "A", 1 ), a2 = sec( "A", 2 ), a3 = sec( "A", 3 ), a4 = sec( "A", 4 );
        final CandidateSection a5 = sec( "A", 5 ), a6 = sec( "A", 6 ), b1 = sec( "B", 1 );
        assertEquals( List.of( a1, a2, a3, b1, a4, a5, a6 ),
            reranker.rerank( "q", List.of( a1, a2, a3, a4, a5, b1, a6 ) ) );
    }

    @Test
    void onePageKeepsItsOrder() {
        final List< CandidateSection > in = new ArrayList<>();
        for ( int i = 0; i < 10; i++ ) {
            in.add( sec( "A", i ) );
        }
        assertSame( in, reranker.rerank( "q", in ) );
    }

    @Test
    void fewerSectionsPerPageThanTheCapIsUnchanged() {
        final List< CandidateSection > in = List.of( sec( "A", 1 ), sec( "B", 1 ), sec( "A", 2 ), sec( "C", 1 ) );
        assertSame( in, reranker.rerank( "q", in ) );
    }

    @Test
    void nonPositiveMaxFallsBackToThree() {
        final List< CandidateSection > in = List.of( sec( "A", 1 ), sec( "A", 2 ), sec( "A", 3 ), sec( "A", 4 ), sec( "B", 1 ) );
        for ( final int max : new int[] { 0, -5 } ) {
            assertEquals( List.of( in.get( 0 ), in.get( 1 ), in.get( 2 ), in.get( 4 ), in.get( 3 ) ),
                new PageCapSectionReranker( max ).rerank( "q", in ), "max " + max );
        }
    }

    @Test
    void nullInputGivesEmptyList() {
        assertEquals( List.of(), reranker.rerank( "q", null ) );
    }

    @Test
    void neverDrops() {
        final Random rnd = new Random( Fuzz.seed( 20261216L ) );
        for ( int c = 0; c < Fuzz.cases( 200 ); c++ ) {
            final List< CandidateSection > in = new ArrayList<>();
            final int n = rnd.nextInt( 20 );
            for ( int i = 0; i < n; i++ ) {
                in.add( sec( "P" + rnd.nextInt( 4 ), i ) );
            }
            final List< CandidateSection > out = reranker.rerank( "q", in );
            final String why = "case " + c + "; " + Fuzz.reproduce();
            assertEquals( in.size(), out.size(), why );
            assertEquals( new ArrayList<>( in ).stream().map( CandidateSection::text ).sorted().toList(),
                out.stream().map( CandidateSection::text ).sorted().toList(), why );
            assertEquals( byPage( in ), byPage( out ), why );
        }
    }

    private static Map< String, List< String > > byPage( final List< CandidateSection > list ) {
        final Map< String, List< String > > m = new HashMap<>();
        for ( final CandidateSection s : list ) {
            m.computeIfAbsent( s.slug(), k -> new ArrayList<>() ).add( s.text() );
        }
        return m;
    }
}
