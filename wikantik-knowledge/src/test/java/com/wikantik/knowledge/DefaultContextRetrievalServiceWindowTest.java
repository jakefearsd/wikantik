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
        assertEquals( 0, sm.fullSearches(), "only the windowed search and a lookup by name, no full search" );
    }

    /** B8: the lookup's DEBUG line says how many of the looked-up pages had a lexical result at all. */
    @Test
    void theWindowLookupLogsHowManyPagesItFound() {
        final var svc = service( FakeHybridSearch.enabledReturning( List.of( "Page590", "Page0", "Page1" ) ) );
        try ( com.wikantik.testing.LogCapture log = new com.wikantik.testing.LogCapture(
                DefaultContextRetrievalService.class, org.apache.logging.log4j.Level.DEBUG ) ) {
            svc.retrieve( new ContextQuery( "q", 3, 3, null ) );
            final List< String > lines = log.events().stream()
                    .map( e -> e.getMessage().getFormattedMessage() )
                    .filter( m -> m.startsWith( "Retrieval window full" ) ).toList();
            assertEquals( 1, lines.size(), "one lookup line: " + lines );
            assertTrue( lines.get( 0 ).contains( "1 found" ), lines.get( 0 ) );
        }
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

    // ---- parity of the windowed path with the full list, hybrid stage enabled ----

    private static final int PARITY_MATCHES = 400;

    private DefaultContextRetrievalService hybridService( final FakeSearchManager manager, final int truncate,
                                                          final List< String > denseOrder ) {
        final FakePageManager pages = new FakePageManager();
        final List< SearchResult > results = new ArrayList<>();
        for ( int i = 0; i < PARITY_MATCHES; i++ ) {
            pages.addPage( "Page" + i, "---\ncluster: x\n---\n\nbody", "a", new Date() );
            results.add( FakeSearchResult.of( "Page" + i, PARITY_MATCHES - i ) );
        }
        pages.addPage( "Ghost", "---\ncluster: x\n---\n\nbody", "a", new Date() );
        manager.setResults( results );

        final var embedder = org.mockito.Mockito.mock( com.wikantik.search.hybrid.QueryEmbedder.class );
        org.mockito.Mockito.when( embedder.embed( org.mockito.ArgumentMatchers.anyString() ) )
                .thenReturn( java.util.Optional.of( new float[]{ 1f } ) );
        final var dense = org.mockito.Mockito.mock( com.wikantik.search.hybrid.DenseRetriever.class );
        final List< com.wikantik.search.hybrid.ScoredPage > scored = new ArrayList<>();
        for ( int i = 0; i < denseOrder.size(); i++ ) {
            scored.add( new com.wikantik.search.hybrid.ScoredPage( denseOrder.get( i ), 1.0 - i * 0.01 ) );
        }
        org.mockito.Mockito.when( dense.retrieveWithChunks( org.mockito.ArgumentMatchers.any() ) )
                .thenReturn( new com.wikantik.search.hybrid.DenseRetriever.Result( scored, List.of() ) );
        final var hybrid = new com.wikantik.search.hybrid.HybridSearchService( embedder, dense,
                new com.wikantik.search.hybrid.HybridFuser( 60, 1.5, 1.5, truncate ), true );

        final var engine = FakeEngine.create();
        final java.util.Properties props = new java.util.Properties();
        props.setProperty( "wikantik.search.hybrid.rrf.truncate", Integer.toString( truncate ) );
        org.mockito.Mockito.when( engine.getWikiProperties() ).thenReturn( props );
        return DefaultContextRetrievalService.builder().engine( engine ).searchManager( manager ).hybridSearch( hybrid )
                .chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pages ).fmCache( null )
                .publicBaseUrl( "" ).ontologyQuery( null ).build();
    }

    /** A manager that ignores the bound, i.e. what the full list would give. */
    private static FakeSearchManager unboundedManager() {
        return new FakeSearchManager() {
            @Override
            public java.util.Collection< SearchResult > findPages( final String q, final com.wikantik.api.core.Context c, final int max ) {
                return findPages( q, c );
            }
        };
    }

    private static List< String > describe( final RetrievalResult r ) {
        return r.pages().stream().map( p -> p.name() + "@" + p.score() ).toList();
    }

    private static final List< List< String > > DENSE_ORDERS = List.of(
            List.of( "Page9", "Page10", "Page11", "Page167", "Ghost" ),
            List.of( "Page167", "Ghost", "Page250", "Page0" ),
            List.of( "Ghost", "Page399", "Page5" ),
            List.of( "Page3", "Page2", "Page1", "Page0" ) );

    @Test
    void theWindowedPageEqualsTheFullListPageWithTheHybridStageOnAtTheDefaultDepth() {
        for ( final List< String > denseOrder : DENSE_ORDERS ) {
            final FakeSearchManager windowed = new FakeSearchManager();
            final RetrievalResult bounded = hybridService( windowed, 20, denseOrder ).retrieve( new ContextQuery( "q", 5, 3, null ) );
            final RetrievalResult full = hybridService( unboundedManager(), 20, denseOrder ).retrieve( new ContextQuery( "q", 5, 3, null ) );

            assertEquals( describe( full ), describe( bounded ), "dense order " + denseOrder );
            assertTrue( windowed.lastMaxResults() > 0 && windowed.lastMaxResults() < PARITY_MATCHES, "a window was used" );
            assertEquals( 0, windowed.fullSearches(), "no full search for " + denseOrder );
        }
    }

    @Test
    void theWindowedPageEqualsTheFullListPageWhenTheFuserCountsEveryLexicalRank() {
        for ( final List< String > denseOrder : DENSE_ORDERS ) {
            final RetrievalResult bounded = hybridService( new FakeSearchManager(), 0, denseOrder ).retrieve( new ContextQuery( "q", 5, 3, null ) );
            final RetrievalResult full = hybridService( unboundedManager(), 0, denseOrder ).retrieve( new ContextQuery( "q", 5, 3, null ) );

            assertEquals( describe( full ), describe( bounded ), "dense order " + denseOrder );
        }
    }

    @Test
    void aTruncateOfZeroTakesTheWholeListBecauseEveryRankCounts() {
        final FakeSearchManager manager = new FakeSearchManager();
        hybridService( manager, 0, List.of( "Page167" ) ).retrieve( new ContextQuery( "q", 5, 3, null ) );

        assertEquals( -1, manager.lastMaxResults() );
    }

    @Test
    void theWindowReadsTheTruncateTheFuserIsWiredWithEvenWhenASystemPropertyDiffers() {
        final String key = "wikantik.search.hybrid.rrf.truncate";
        final java.util.Properties props = new java.util.Properties();
        props.setProperty( key, "20" );
        System.setProperty( key, "0" );
        try {
            final int window = LexicalWindow.fromProperties( props ).sizeFor( new ContextQuery( "q", 5, 3, null ) );

            assertTrue( window > 0, "the fuser is wired from the properties (truncate 20), so the window is bounded: " + window );
        } finally {
            System.clearProperty( key );
        }
    }
}
