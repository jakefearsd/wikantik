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

import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.MetadataValue;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.search.SearchResult;
import com.wikantik.knowledge.testfakes.FakeDeps;
import com.wikantik.knowledge.testfakes.FakeEngine;
import com.wikantik.knowledge.testfakes.FakeHybridSearch;
import com.wikantik.knowledge.testfakes.FakePageManager;
import com.wikantik.knowledge.testfakes.FakeSearchManager;
import com.wikantik.knowledge.testfakes.FakeSearchResult;
import com.wikantik.search.SearchManager;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Construction, degrade paths, filtering and hybrid-fusion handling of {@link DefaultContextRetrievalService}. */
class DefaultContextRetrievalServiceBehaviourTest {

    private static ContextQuery query( final String q, final int maxPages, final PageListFilter filter ) {
        return new ContextQuery( q, maxPages, 3, filter );
    }

    private static ContextQuery denseQuery( final String q, final int maxPages ) {
        return new ContextQuery( q, maxPages, 3, null, true );
    }

    private static FakePageManager pagesWithCluster( final String... nameAndCluster ) {
        final FakePageManager pm = new FakePageManager();
        for ( int i = 0; i < nameAndCluster.length; i += 2 ) {
            pm.addPage( nameAndCluster[ i ], "---\ncluster: " + nameAndCluster[ i + 1 ] + "\n---\n\nbody", "a", new Date() );
        }
        return pm;
    }

    // ---- construction ----

    @Test
    void constructionRequiresEngineSearchManagerAndPageManager() {
        final Engine engine = FakeEngine.create();
        final SearchManager sm = new FakeSearchManager();
        final PageManager pm = new FakePageManager();
        final var noEngine = assertThrows( IllegalArgumentException.class,
                () -> DefaultContextRetrievalService.builder().engine( null ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build() );
        assertTrue( noEngine.getMessage().contains( "engine" ), noEngine.getMessage() );
        final var noSearch = assertThrows( IllegalArgumentException.class,
                () -> DefaultContextRetrievalService.builder().engine( engine ).searchManager( null ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build() );
        assertTrue( noSearch.getMessage().contains( "searchManager" ), noSearch.getMessage() );
        final var noPages = assertThrows( IllegalArgumentException.class,
                () -> DefaultContextRetrievalService.builder().engine( engine ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( null ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build() );
        assertTrue( noPages.getMessage().contains( "pageManager" ), noPages.getMessage() );
    }

    @Test
    void aNullPublicBaseUrlLinksSiteRelative() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "body", "alice", new Date() );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( new FakeSearchManager() ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( null ).ontologyQuery( null ).build();
        assertEquals( "/wiki/Hub", svc.getPage( "Hub" ).url() );
    }

    @Test
    void aConfiguredPublicBaseUrlPrefixesThePageLink() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "body", "alice", new Date() );
        final var svc = FakeDeps.minimal().pageManager( pm ).baseUrl( "https://wiki.example.com" ).build();
        assertEquals( "https://wiki.example.com/wiki/Hub", svc.getPage( "Hub" ).url() );
    }

    @Test
    void aNullPublicIdentityLeavesTheStoredAuthorAsIs() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "body", "alice", new Date() );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( new FakeSearchManager() ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).publicIdentity( null ).build();
        assertEquals( "alice", svc.getPage( "Hub" ).author() );
    }

    @Test
    void theSuppliedPublicIdentityResolvesTheAuthorAtCallTime() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "body", "alice", new Date() );
        final PublicIdentity identity = mock( PublicIdentity.class );
        when( identity.userIdForLogin( "alice" ) ).thenReturn( Optional.of( "uid-1" ) );
        when( identity.displayName( "alice" ) ).thenReturn( "Alice Example" );
        final var svc = FakeDeps.minimal().pageManager( pm ).publicIdentity( () -> identity ).build();
        assertEquals( "Alice Example", svc.getPage( "Hub" ).author() );
    }

    // ---- retrieve ----

    @Test
    void retrieveRefusesANullQuery() {
        final var svc = FakeDeps.minimal().build();
        final var e = assertThrows( IllegalArgumentException.class, () -> svc.retrieve( null ) );
        assertTrue( e.getMessage().contains( "query" ), e.getMessage() );
    }

    @Test
    void retrieveAppliesTheStructuralFilterAndTotalMatchedCountsOnlyThePagesThatPassIt() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x", "Beta", "y", "Gamma", "x" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 3 ), FakeSearchResult.of( "Beta", 2 ),
                FakeSearchResult.of( "Gamma", 1 ) ) );
        final var svc = FakeDeps.minimal().search( sm ).pageManager( pm ).build();

        final RetrievalResult result = svc.retrieve( new ContextQuery( "q", 10, 3,
                new PageListFilter( "x", null, null, null, null, null, 50, 0 ), true ) );

        assertEquals( List.of( "Alpha", "Gamma" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 2, result.totalMatched(), "totalMatched counts the filtered matches, before the maxPages cap" );
    }

    /** E18 leftover: an unmatched cluster filter must not report the unfiltered lexical count. */
    @Test
    void retrieveWithAFilterMatchingNothingReportsZeroTotal() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x", "Beta", "y" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 3 ), FakeSearchResult.of( "Beta", 2 ) ) );
        final var svc = FakeDeps.minimal().search( sm ).pageManager( pm ).build();
        final RetrievalResult result = svc.retrieve( query( "q", 10,
                new PageListFilter( "nope", null, null, null, null, null, 50, 0 ) ) );
        assertTrue( result.pages().isEmpty() );
        assertEquals( 0, result.totalMatched() );
    }

    @Test
    void retrieveTotalMatchedCountsFilteredMatchesBeyondTheMaxPagesCap() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x", "Beta", "x", "Gamma", "x", "Delta", "y" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 4 ), FakeSearchResult.of( "Beta", 3 ),
                FakeSearchResult.of( "Gamma", 2 ), FakeSearchResult.of( "Delta", 1 ) ) );
        final var svc = FakeDeps.minimal().search( sm ).pageManager( pm ).build();
        final RetrievalResult result = svc.retrieve( query( "q", 1,
                new PageListFilter( "x", null, null, null, null, null, 50, 0 ) ) );
        assertEquals( 1, result.pages().size() );
        assertEquals( 3, result.totalMatched() );
    }

    @Test
    void retrieveSkipsASearchResultThatHasNoPage() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x" );
        final SearchResult orphan = mock( SearchResult.class );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( orphan, FakeSearchResult.of( "Alpha", 3 ) ) );
        final var svc = FakeDeps.minimal().search( sm ).pageManager( pm ).build();

        final RetrievalResult result = svc.retrieve( query( "q", 10, null ) );

        assertEquals( List.of( "Alpha" ), result.pages().stream().map( p -> p.name() ).toList() );
    }

    @Test
    void aSearchFailureYieldsAnEmptyResultThatStillEchoesTheQuery() throws Exception {
        final SearchManager sm = mock( SearchManager.class );
        when( sm.findPages( anyString(), any() ) ).thenThrow( new IllegalStateException( "index closed" ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( new FakePageManager() ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( query( "needle", 5, null ) );

        assertEquals( "needle", result.query() );
        assertTrue( result.pages().isEmpty() );
        assertEquals( 0, result.totalMatched() );
    }

    @Test
    void aMalformedQueryFailureRootedInALuceneParseExceptionAlsoYieldsAnEmptyResult() throws Exception {
        final SearchManager sm = mock( SearchManager.class );
        when( sm.findPages( anyString(), any() ) ).thenThrow( new RuntimeException( "wrapped",
                new org.apache.lucene.queryparser.classic.ParseException( "Cannot parse 'a AND'" ) ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( new FakePageManager() ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( query( "a AND", 5, null ) );

        assertEquals( "a AND", result.query() );
        assertTrue( result.pages().isEmpty() );
    }

    @Test
    void withNoMainPageTheLexicalSearchRunsWithoutAContext() {
        final FakeSearchManager sm = new FakeSearchManager();
        FakeDeps.minimal().search( sm ).build().retrieve( query( "q", 5, null ) );
        assertNull( sm.lastContext() );
    }

    @Test
    void aNullLexicalResultCollectionIsTreatedAsNoMatches() throws Exception {
        final SearchManager sm = mock( SearchManager.class );
        when( sm.findPages( anyString(), any() ) ).thenReturn( null );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( new FakePageManager() ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();
        final RetrievalResult result = svc.retrieve( query( "q", 5, null ) );
        assertTrue( result.pages().isEmpty() );
        assertEquals( 0, result.totalMatched() );
    }

    @Test
    void ontologyExpansionAppendsEveryTermToTheQuery() {
        final FakeSearchManager sm = new FakeSearchManager();
        FakeDeps.minimal().search( sm ).ontologyQuery( q -> List.of( "QuickSort", "MergeSort" ) ).build()
                .retrieve( query( "algorithm", 5, null ) );
        assertEquals( "algorithm QuickSort MergeSort", sm.lastQuery() );
    }

    @Test
    void anOntologyServiceWithNothingToAddLeavesTheQueryAlone() {
        final FakeSearchManager sm = new FakeSearchManager();
        FakeDeps.minimal().search( sm ).ontologyQuery( q -> List.of() ).build().retrieve( query( "algorithm", 5, null ) );
        assertEquals( "algorithm", sm.lastQuery() );
    }

    // ---- hybrid fusion ----

    @Test
    void aDenseOnlyPageTheFusionAddsIsLoadedFromThePageStoreAtScoreZero() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x", "Gamma", "y" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 7 ) ) );
        final var hybrid = FakeHybridSearch.enabledReturning( List.of( "Gamma", "Alpha" ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( query( "q", 10, null ) );

        assertEquals( List.of( "Gamma", "Alpha" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 0.0, result.pages().get( 0 ).score(), 0.0 );
        assertEquals( "y", result.pages().get( 0 ).cluster() );
        assertEquals( 7.0, result.pages().get( 1 ).score(), 0.0, "a lexical hit keeps its lexical score" );
        assertEquals( 2, result.totalMatched() );
    }

    @Test
    void aFusedPageThatNoLongerExistsIsDropped() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 7 ) ) );
        final var hybrid = FakeHybridSearch.enabledReturning( List.of( "Ghost", "Alpha" ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( query( "q", 10, null ) );

        assertEquals( List.of( "Alpha" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 1, result.totalMatched() );
    }

    @Test
    void anUnchangedFusionOrderKeepsTheLexicalResultsAsTheyAre() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x", "Beta", "x" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 7 ), FakeSearchResult.of( "Beta", 5 ) ) );
        final var hybrid = FakeHybridSearch.enabledReturning( List.of( "Alpha", "Beta" ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( query( "q", 10, null ) );

        assertEquals( List.of( "Alpha", "Beta" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 7.0, result.pages().get( 0 ).score(), 0.0 );
    }

    @Test
    void aResultWithoutAPageDoesNotReachTheFusionStep() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x" );
        final SearchResult orphan = mock( SearchResult.class );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( orphan, FakeSearchResult.of( "Alpha", 7 ) ) );
        final var hybrid = FakeHybridSearch.enabledReturning( List.of( "Alpha" ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( query( "q", 10, null ) );

        assertEquals( List.of( "Alpha" ), result.pages().stream().map( p -> p.name() ).toList() );
    }

    // ---- getPage / listMetadataValues ----

    @Test
    void getPageOfANullOrBlankNameIsNullWithoutTouchingTheStore() {
        final PageManager pm = mock( PageManager.class );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( new FakeSearchManager() ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();
        assertNull( svc.getPage( null ) );
        assertNull( svc.getPage( "" ) );
        assertNull( svc.getPage( "   " ) );
        org.mockito.Mockito.verifyNoInteractions( pm );
    }

    @Test
    void listMetadataValuesOfANullOrBlankFieldIsEmptyWithoutScanningPages() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( new FakeSearchManager() ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();
        assertEquals( List.of(), svc.listMetadataValues( null, s -> true ) );
        assertEquals( List.of(), svc.listMetadataValues( " ", s -> true ) );
        org.mockito.Mockito.verify( pm, org.mockito.Mockito.never() ).getAllPages();
    }

    @Test
    void listMetadataValuesDegradesToEmptyWhenThePageStoreFails() throws Exception {
        final PageManager pm = mock( PageManager.class );
        when( pm.getAllPages() ).thenThrow( new ProviderException( "disk gone" ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( new FakeSearchManager() ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();
        assertEquals( List.of(), svc.listMetadataValues( "cluster", s -> true ) );
    }

    @Test
    void listMetadataValuesSortsByDescendingCount() {
        final FakePageManager pm = pagesWithCluster( "A", "rare", "B", "common", "C", "common", "D", "common", "E", "mid", "F", "mid" );
        final var svc = FakeDeps.minimal().pageManager( pm ).build();
        final List< MetadataValue > values = svc.listMetadataValues( "cluster", s -> true );
        assertEquals( List.of( new MetadataValue( "common", 3 ), new MetadataValue( "mid", 2 ), new MetadataValue( "rare", 1 ) ), values );
    }

    // ---- inline tag memoisation ----

    @Test
    void theStructuralIndexIsResolvedOnceAndReusedAcrossLookups() {
        final com.wikantik.api.pagegraph.StructuralIndexService index = mock( com.wikantik.api.pagegraph.StructuralIndexService.class );
        when( index.resolveCanonicalIdFromSlug( anyString() ) ).thenReturn( Optional.empty() );
        final AtomicInteger resolutions = new AtomicInteger();
        final Function< String, Optional< List< String > > > lookup =
                EngineWiring.indexedInlineTags( () -> { resolutions.incrementAndGet(); return index; } );

        lookup.apply( "A" );
        lookup.apply( "B" );
        lookup.apply( "C" );

        assertEquals( 1, resolutions.get(), "a non-null index is memoised, so the supplier is not asked per page" );
    }

    // ---- chunk-less pages and top chunk similarity ----

    /** A service whose dense index holds one chunk per entry of {@code scoreByPage} (page name to chunk score). */
    private static DefaultContextRetrievalService serviceWithChunks( final List< String > lexicalOrder,
                                                                     final java.util.Map< String, Double > scoreByPage ) {
        return serviceWithChunks( new FakePageManager(), null, lexicalOrder, scoreByPage );
    }

    private static DefaultContextRetrievalService serviceWithChunks( final FakePageManager pm,
                                                                     final com.wikantik.search.FrontmatterMetadataCache fmCache,
                                                                     final List< String > lexicalOrder,
                                                                     final java.util.Map< String, Double > scoreByPage ) {
        final FakeSearchManager sm = new FakeSearchManager();
        final java.util.List< SearchResult > results = new java.util.ArrayList<>();
        int rank = lexicalOrder.size();
        for ( final String name : lexicalOrder ) {
            pm.addPage( name, "---\n---\nbody", "a", new Date() );
            results.add( FakeSearchResult.of( name, rank-- ) );
        }
        sm.setResults( results );
        final var chunkIndex = new com.wikantik.knowledge.testfakes.FakeChunkVectorIndex();
        chunkIndex.setEnabled( true );
        chunkIndex.setDim( 8 );
        final var chunkRepo = new com.wikantik.knowledge.testfakes.FakeChunkRepository();
        final java.util.List< com.wikantik.search.hybrid.ScoredChunk > scored = new java.util.ArrayList<>();
        for ( final var e : scoreByPage.entrySet() ) {
            final java.util.UUID id = java.util.UUID.randomUUID();
            scored.add( new com.wikantik.search.hybrid.ScoredChunk( id, e.getKey(), e.getValue() ) );
            chunkRepo.addChunk( id, e.getKey(), 0, List.of( e.getKey() ), "chunk of " + e.getKey() );
        }
        chunkIndex.setTopK( scored );
        return DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm )
                .hybridSearch( FakeHybridSearch.enabledReturning( lexicalOrder ) ).chunkIndex( chunkIndex )
                .chunkRepo( chunkRepo ).pageSimilarity( null ).pageManager( pm ).fmCache( fmCache ).publicBaseUrl( "" )
                .ontologyQuery( null ).build();
    }

    @Test
    void chunklessPageIsSkippedAndTheSlotRefilled() {
        final var svc = serviceWithChunks( List.of( "A", "B", "C" ), java.util.Map.of( "A", 0.5, "C", 0.4 ) );

        final RetrievalResult result = svc.retrieve( denseQuery( "q", 2 ) );

        assertEquals( List.of( "A", "C" ), result.pages().stream().map( p -> p.name() ).toList() );
    }

    @Test
    void chunklessPageIsKeptWhenDenseEvidenceIsNotRequired() {
        final var svc = serviceWithChunks( List.of( "A", "B", "C" ), java.util.Map.of( "A", 0.5, "C", 0.4 ) );

        final RetrievalResult result = svc.retrieve( query( "q", 2, null ) );

        assertEquals( List.of( "A", "B" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 0.5, result.topChunkSimilarity(), 1e-9 );
    }

    @Test
    void unfilteredScanStopsAtTheFirstMatchPastAFullSetEvenWhenTheRestAreChunkless() {
        final var fmCache = mock( com.wikantik.search.FrontmatterMetadataCache.class );
        when( fmCache.get( anyString(), any() ) ).thenReturn( java.util.Map.of() );
        final List< String > names = new java.util.ArrayList<>( List.of( "A" ) );
        for ( int i = 0; i < 20; i++ ) names.add( "Noise" + i );
        final var svc = serviceWithChunks( new FakePageManager(), fmCache, names, java.util.Map.of( "A", 0.5 ) );

        final RetrievalResult result = svc.retrieve( denseQuery( "q", 1 ) );

        assertEquals( List.of( "A" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 21, result.totalMatched() );
        org.mockito.Mockito.verify( fmCache, org.mockito.Mockito.atMost( 2 ) ).get( anyString(), any() );
    }

    @Test
    void denseDownKeepsLexicalPages() {
        final var svc = serviceWithChunks( List.of( "A", "B" ), java.util.Map.of() );

        final RetrievalResult result = svc.retrieve( query( "q", 5, null ) );

        assertEquals( List.of( "A", "B" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( -1.0, result.topChunkSimilarity(), 0.0 );
    }

    @Test
    void topChunkSimilarityIsTheBestReturnedChunk() {
        final var svc = serviceWithChunks( List.of( "A", "B" ), java.util.Map.of( "A", 0.41, "B", 0.66 ) );

        final RetrievalResult result = svc.retrieve( query( "q", 5, null ) );

        assertEquals( 0.66, result.topChunkSimilarity(), 1e-9 );
    }

    @Test
    void filteredTotalStillCountsPassingMatches() {
        final FakePageManager pm = pagesWithCluster( "Alpha", "x", "Beta", "y", "Gamma", "x" );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( List.of( FakeSearchResult.of( "Alpha", 3 ), FakeSearchResult.of( "Beta", 2 ),
                FakeSearchResult.of( "Gamma", 1 ) ) );
        final var chunkIndex = new com.wikantik.knowledge.testfakes.FakeChunkVectorIndex();
        chunkIndex.setEnabled( true );
        chunkIndex.setDim( 8 );
        final var chunkRepo = new com.wikantik.knowledge.testfakes.FakeChunkRepository();
        final java.util.UUID id = java.util.UUID.randomUUID();
        chunkRepo.addChunk( id, "Gamma", 0, List.of( "Gamma" ), "chunk of Gamma" );
        chunkIndex.setTopK( List.of( new com.wikantik.search.hybrid.ScoredChunk( id, "Gamma", 0.7 ) ) );
        final var svc = DefaultContextRetrievalService.builder().engine( FakeEngine.create() ).searchManager( sm )
                .hybridSearch( FakeHybridSearch.enabledReturning( List.of( "Alpha", "Beta", "Gamma" ) ) )
                .chunkIndex( chunkIndex ).chunkRepo( chunkRepo ).pageSimilarity( null ).pageManager( pm )
                .fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final RetrievalResult result = svc.retrieve( new ContextQuery( "q", 10, 3,
                new PageListFilter( "x", null, null, null, null, null, 50, 0 ), true ) );

        assertEquals( List.of( "Gamma" ), result.pages().stream().map( p -> p.name() ).toList() );
        assertEquals( 2, result.totalMatched() );
    }

    @SuppressWarnings( "unused" )
    private static Collection< SearchResult > unused() {
        return List.of();
    }
}
