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
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NavDemoteSectionRerankerTest {

    private final NavDemoteSectionReranker reranker = new NavDemoteSectionReranker();

    private static CandidateSection sec( final String leaf, final String text ) {
        return new CandidateSection( "P", leaf.isEmpty() ? List.of() : List.of( "Top", leaf ), text, 0.5 );
    }

    private static CandidateSection sec( final String leaf ) {
        return sec( leaf, "Plain prose about the topic." );
    }

    @Test
    void referencesSectionMovesToTheTail() {
        final CandidateSection refs = sec( "References" );
        final CandidateSection a = sec( "A" );
        final CandidateSection b = sec( "B" );
        assertEquals( List.of( a, b, refs ), reranker.rerank( "kanban wip limits", List.of( refs, a, b ) ) );
    }

    @Test
    void navigationalHeadings() {
        for ( final String leaf : List.of( "References", "7. See Also", "**Further Reading**", "Related Pages", "Related",
                                           "Where to Go Next", "Member pages", "Start here:" ) ) {
            assertTrue( NavDemoteSectionReranker.isNavigational( sec( leaf ) ), leaf );
        }
    }

    @Test
    void ordinaryHeadingsAreNotNavigational() {
        for ( final String leaf : List.of( "Relational Model", "Starting a Sprint", "Sources of Variation",
                                           "Referenced Configuration", "" ) ) {
            assertFalse( NavDemoteSectionReranker.isNavigational( sec( leaf ) ), "'" + leaf + "'" );
        }
    }

    @Test
    void linkListBodyIsNavigational() {
        assertTrue( NavDemoteSectionReranker.isNavigational( sec( "Overview", "- [A](A)\n- [B](B)\n- [[C]]" ) ) );
        final String prose = "This paragraph explains the idea in plain words and then points to one place. ";
        final String text = prose + prose + "[Kanban](KanbanBasics)";
        assertTrue( NavDemoteSectionReranker.linkShare( text ) < 0.5 );
        assertFalse( NavDemoteSectionReranker.isNavigational( sec( "Overview", text ) ) );
        final String forty = "[abcd](efgh)" + "x".repeat( 18 );
        assertEquals( 0.4, NavDemoteSectionReranker.linkShare( forty ), 1e-9 );
        assertFalse( NavDemoteSectionReranker.isNavigational( sec( "Overview", forty ) ) );
    }

    @Test
    void queryAskingForReferencesKeepsOrder() {
        final List< CandidateSection > in = List.of( sec( "References" ), sec( "A" ) );
        for ( final String q : List.of( "sources for kanban WIP limits", "scrum references", "links about sprints" ) ) {
            assertTrue( NavDemoteSectionReranker.asksForReferences( q ), q );
            assertSame( in, reranker.rerank( q, in ), q );
        }
        assertFalse( NavDemoteSectionReranker.asksForReferences( "kanban wip limits" ) );
        assertFalse( NavDemoteSectionReranker.asksForReferences( "resourceful teams" ) );
    }

    @Test
    void noNavigationalSectionReturnsTheSameList() {
        final List< CandidateSection > in = List.of( sec( "A" ), sec( "B" ) );
        assertSame( in, reranker.rerank( "kanban", in ) );
    }

    @Test
    void demoteIsAStablePermutation() {
        final String[] leaves = { "References", "A", "Related Pages", "B", "See Also", "C", "Overview", "D" };
        final Random rnd = new Random( Fuzz.seed( 20261215L ) );
        for ( int c = 0; c < Fuzz.cases( 200 ); c++ ) {
            final List< CandidateSection > in = new ArrayList<>();
            final int n = rnd.nextInt( 12 );
            for ( int i = 0; i < n; i++ ) {
                in.add( new CandidateSection( "P" + i, List.of( "T", leaves[ rnd.nextInt( leaves.length ) ] ),
                    rnd.nextBoolean() ? "prose " + i : "[a](b)[c](d)", 0.5 ) );
            }
            final List< CandidateSection > out = reranker.rerank( "kanban", in );
            final String why = "case " + c + "; " + Fuzz.reproduce();
            assertEquals( in.size(), out.size(), why );
            final List< CandidateSection > nonNav = in.stream().filter( s -> !NavDemoteSectionReranker.isNavigational( s ) ).toList();
            final List< CandidateSection > nav = in.stream().filter( NavDemoteSectionReranker::isNavigational ).toList();
            final List< CandidateSection > expected = new ArrayList<>( nonNav );
            expected.addAll( nav );
            assertEquals( expected, out, why );
        }
    }
}
