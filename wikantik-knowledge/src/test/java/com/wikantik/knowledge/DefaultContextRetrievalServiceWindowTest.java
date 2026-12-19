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
package com.wikantik.knowledge;

import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.knowledge.testfakes.FakeEngine;
import com.wikantik.knowledge.testfakes.FakeHybridSearch;
import com.wikantik.knowledge.testfakes.FakePageManager;
import com.wikantik.knowledge.testfakes.FakeSearchManager;
import com.wikantik.knowledge.testfakes.FakeSearchResult;
import com.wikantik.api.search.SearchResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Retrieval asks the lexical search for a window of matches, not all of them, when the page it returns is
 * decided by the head of the list; and the page is the same as the one the whole list would give.
 */
class DefaultContextRetrievalServiceWindowTest {

    private static final int MATCHES = 600;

    private final FakePageManager pm = new FakePageManager();
    private final FakeSearchManager sm = new FakeSearchManager();

    private DefaultContextRetrievalService service( final com.wikantik.search.hybrid.HybridSearchService hybrid ) {
        final List< SearchResult > results = new ArrayList<>();
        for ( int i = 0; i < MATCHES; i++ ) {
            pm.addPage( "Page" + i, "---\ncluster: x\n---\n\nbody", "a", new Date() );
            results.add( FakeSearchResult.of( "Page" + i, MATCHES - i ) );
        }
        sm.setResults( results );
        return DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid )
                .chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null )
                .publicBaseUrl( "" ).ontologyQuery( null ).build();
    }

    private static List< String > names( final RetrievalResult r ) {
        return r.pages().stream().map( p -> p.name() ).toList();
    }

    @Test
    void anUnfilteredQueryAsksForAWindowAndGetsTheSamePagesAsTheFullList() {
        final var svc = service( null );

        final RetrievalResult result = svc.retrieve( new ContextQuery( "q", 5, 3, null ) );

        assertEquals( List.of( "Page0", "Page1", "Page2", "Page3", "Page4" ), names( result ) );
        assertEquals( ( double ) MATCHES, result.pages().get( 0 ).score(), 0.0 );
        final int asked = sm.lastMaxResults();
        assertTrue( asked >= 25 && asked < MATCHES, "asked for " + asked + " of " + MATCHES );
    }

    @Test
    void theWindowIsDeeperThanTheRrfDepthPlusThePage() {
        final var svc = service( null );

        svc.retrieve( new ContextQuery( "q", 20, 1, null ) );

        assertTrue( sm.lastMaxResults() >= 40, "asked for " + sm.lastMaxResults() );
    }

    @Test
    void aFilteredQueryTakesTheWholeList() {
        final var svc = service( null );

        final RetrievalResult result = svc.retrieve(
                new ContextQuery( "q", 5, 3, new PageListFilter( "x", null, null, null, null, null, 50, 0 ) ) );

        assertEquals( -1, sm.lastMaxResults(), "no window for a filtered query" );
        assertEquals( MATCHES, result.totalMatched(), "the filtered total stays exact" );
    }

    @Test
    void aQueryRequiringDenseEvidenceTakesTheWholeList() {
        final var svc = service( null );

        svc.retrieve( new ContextQuery( "q", 5, 3, null, true ) );

        assertEquals( -1, sm.lastMaxResults() );
    }

    @Test
    void aPageTheDensePassPromotesFromBeyondTheWindowKeepsItsLexicalScore() {
        final var svc = service( FakeHybridSearch.enabledReturning( List.of( "Page590", "Page0", "Page1" ) ) );

        final RetrievalResult result = svc.retrieve( new ContextQuery( "q", 3, 3, null ) );

        assertEquals( List.of( "Page590", "Page0", "Page1" ), names( result ) );
        assertEquals( 10.0, result.pages().get( 0 ).score(), 0.0, "its lexical score, not the score of a page missing from the list" );
    }

    @Test
    void aShortListIsNeverCutAndKeepsItsExactCount() {
        pm.addPage( "A", "---\ncluster: x\n---\n\nbody", "a", new Date() );
        pm.addPage( "B", "---\ncluster: x\n---\n\nbody", "a", new Date() );
        sm.setResults( List.of( FakeSearchResult.of( "A", 2 ), FakeSearchResult.of( "B", 1 ) ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( null )
                .chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null )
                .publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( new ContextQuery( "q", 5, 3, null ) );

        assertEquals( List.of( "A", "B" ), names( result ) );
        assertEquals( 2, result.totalMatched() );
    }
}
