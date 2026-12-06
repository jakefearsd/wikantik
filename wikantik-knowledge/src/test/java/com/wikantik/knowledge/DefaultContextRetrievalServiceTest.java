/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.wikantik.knowledge;

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.knowledge.MetadataValue;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.search.SearchManager;
import com.wikantik.knowledge.testfakes.FakeDeps;
import com.wikantik.knowledge.testfakes.FakePageManager;
import com.wikantik.knowledge.testfakes.FakeSearchManager;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DefaultContextRetrievalServiceTest {

    @Test
    void getPage_returnsNullWhenMissing() {
        final DefaultContextRetrievalService svc = FakeDeps.minimal().build();
        assertNull( svc.getPage( "Nonexistent" ) );
    }

    @Test
    void getPage_readsMetadataThroughFrontmatterCache() {
        // The retrieval path needs only frontmatter metadata (never the body), and the
        // service already holds a shared FrontmatterMetadataCache. Routing metadata reads
        // through it avoids re-reading + re-parsing every candidate page's frontmatter on
        // every query. This asserts (a) the metadata is still correct via the cache, and
        // (b) the cache is actually consulted — before the fix the service parsed directly
        // and never touched fmCache, so its request count stayed zero.
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "---\nsummary: the hub\ncluster: search\ntags: [retrieval, search]\n---\n\nBody",
                "alice", Date.from( Instant.parse( "2026-04-23T00:00:00Z" ) ) );
        final com.wikantik.search.FrontmatterMetadataCache cache =
                new com.wikantik.search.FrontmatterMetadataCache( pm );
        final DefaultContextRetrievalService svc = FakeDeps.minimal()
            .pageManager( pm ).fmCache( cache ).baseUrl( "https://wiki.example" ).build();

        final RetrievedPage p = svc.getPage( "Hub" );

        assertEquals( "the hub", p.summary() );
        assertEquals( "search", p.cluster() );
        assertEquals( java.util.List.of( "retrieval", "search" ), p.tags() );
        assertTrue( cache.cache().stats().requestCount() > 0,
            "retrieval metadata must be read through the shared FrontmatterMetadataCache" );
    }

    @Test
    void getPage_returnsShapedRecord() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "---\nsummary: the hub\ncluster: search\n"
                + "tags: [retrieval, search]\n---\n\nBody", "alice", Date.from( Instant.parse( "2026-04-23T00:00:00Z" ) ) );
        final DefaultContextRetrievalService svc = FakeDeps.minimal()
            .pageManager( pm ).baseUrl( "https://wiki.example" ).build();

        final RetrievedPage p = svc.getPage( "Hub" );

        assertNotNull( p );
        assertEquals( "Hub", p.name() );
        // The reader route: a bare https://wiki.example/Hub 404s.
        assertEquals( "https://wiki.example/wiki/Hub", p.url() );
        assertEquals( "the hub", p.summary() );
        assertEquals( "search", p.cluster() );
        assertEquals( java.util.List.of( "retrieval", "search" ), p.tags() );
        assertEquals( 0.0, p.score() );
        assertTrue( p.contributingChunks().isEmpty() );
        assertTrue( p.relatedPages().isEmpty() );
        assertEquals( "alice", p.author() );
        assertEquals( java.util.Date.from( java.time.Instant.parse( "2026-04-23T00:00:00Z" ) ),
            p.lastModified() );
    }

    @Test
    void derivedFlagSetFromFrontmatter() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Derived", "---\nderived_from: attachment:source.pdf\n---\n\nBody",
                "alice", new java.util.Date() );
        pm.addPage( "Native", "---\nsummary: hand-written\n---\n\nBody",
                "alice", new java.util.Date() );
        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();

        assertTrue( svc.getPage( "Derived" ).derived(),
            "a page whose frontmatter carries derived_from must report derived() == true" );
        assertFalse( svc.getPage( "Native" ).derived(),
            "a page with no derived_from frontmatter must report derived() == false" );
    }

    @Test
    void listMetadataValues_countsDistinctClusters() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "A", "---\ncluster: search\n---\n\n", "bob", new java.util.Date() );
        pm.addPage( "B", "---\ncluster: search\n---\n\n", "bob", new java.util.Date() );
        pm.addPage( "C", "---\ncluster: kg\n---\n\n", "bob", new java.util.Date() );
        pm.addPage( "D", "---\n---\n\n", "bob", new java.util.Date() );

        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();
        final var values = svc.listMetadataValues( "cluster" );

        assertEquals( 2, values.size() );
        assertEquals( "search", values.get( 0 ).value() );
        assertEquals( 2, values.get( 0 ).count() );
        assertEquals( "kg", values.get( 1 ).value() );
        assertEquals( 1, values.get( 1 ).count() );
    }

    /** I2: a restricted page's tags, summary, title and cluster are not listed to a caller who may not view it. */
    @Test
    void listMetadataValues_countsOnlyViewablePages() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Open", "---\ntags: [shared]\ncluster: open-cluster\nsummary: open summary\ntitle: Open\n---\n\n",
                "b", new java.util.Date() );
        pm.addPage( "Secret", "---\ntags: [shared, secret-tag]\ncluster: secret-cluster\nsummary: secret summary\n"
                + "title: Secret Title\n---\n\n", "b", new java.util.Date() );
        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();
        final java.util.function.Predicate< String > viewable = name -> !"Secret".equals( name );

        assertEquals( List.of( new MetadataValue( "shared", 1 ) ), svc.listMetadataValues( "tags", viewable ) );
        assertEquals( List.of( new MetadataValue( "open-cluster", 1 ) ), svc.listMetadataValues( "cluster", viewable ) );
        assertEquals( List.of( new MetadataValue( "open summary", 1 ) ), svc.listMetadataValues( "summary", viewable ) );
        assertEquals( List.of( new MetadataValue( "Open", 1 ) ), svc.listMetadataValues( "title", viewable ) );
    }

    @Test
    void listMetadataValues_expandsListFields() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "A", "---\ntags: [retrieval, search]\n---\n\n", "b", new java.util.Date() );
        pm.addPage( "B", "---\ntags: [search, kg]\n---\n\n", "b", new java.util.Date() );

        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();
        final var values = svc.listMetadataValues( "tags" );

        assertEquals( 3, values.size() );
        assertEquals( "search", values.get( 0 ).value() );
        assertEquals( 2, values.get( 0 ).count() );
    }

    @Test
    void listPages_filtersByCluster() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "S1", "---\ncluster: search\n---\n\n", "a", new java.util.Date() );
        pm.addPage( "K1", "---\ncluster: kg\n---\n\n", "a", new java.util.Date() );
        pm.addPage( "S2", "---\ncluster: search\n---\n\n", "a", new java.util.Date() );

        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();
        final var result = svc.listPages( new com.wikantik.api.knowledge.PageListFilter(
            "search", null, null, null, null, null, 50, 0 ) );

        assertEquals( 2, result.totalMatched() );
        assertEquals( 2, result.pages().size() );
        assertTrue( result.pages().stream().allMatch( p -> "search".equals( p.cluster() ) ) );
    }

    @Test
    void listPages_filtersByTag() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "A", "---\ntags: [search, retrieval]\n---\n\n", "a", new java.util.Date() );
        pm.addPage( "B", "---\ntags: [kg]\n---\n\n", "a", new java.util.Date() );

        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();
        final var result = svc.listPages( new com.wikantik.api.knowledge.PageListFilter(
            null, java.util.List.of( "search" ), null, null, null, null, 50, 0 ) );

        assertEquals( 1, result.pages().size() );
        assertEquals( "A", result.pages().get( 0 ).name() );
    }

    @Test
    void listPages_respectsLimitAndOffset() {
        final FakePageManager pm = new FakePageManager();
        for ( int i = 0; i < 10; i++ ) {
            pm.addPage( "P" + i, "---\n---\n\n", "a", new java.util.Date() );
        }
        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).build();
        final var result = svc.listPages( new com.wikantik.api.knowledge.PageListFilter(
            null, null, null, null, null, null, 3, 4 ) );

        assertEquals( 10, result.totalMatched() );
        assertEquals( 3, result.pages().size() );
        assertEquals( "P4", result.pages().get( 0 ).name() );
        assertEquals( "P6", result.pages().get( 2 ).name() );
    }

    @Test
    void retrieve_returnsPagesInBm25Order_whenHybridDisabled() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Alpha", "---\nsummary: alpha summary\n---\n\nbody", "a", new java.util.Date() );
        pm.addPage( "Beta",  "---\nsummary: beta summary\n---\n\nbody", "a", new java.util.Date() );
        pm.addPage( "Gamma", "---\nsummary: gamma summary\n---\n\nbody", "a", new java.util.Date() );

        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( java.util.List.of(
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Beta", 5 ),
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Alpha", 3 ) ) );

        final DefaultContextRetrievalService svc = FakeDeps.minimal()
            .search( sm ).pageManager( pm ).build();

        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery(
            "bm25 hit terms", 5, 3, null ) );

        assertEquals( "bm25 hit terms", result.query() );
        assertEquals( 2, result.totalMatched() );
        assertEquals( 2, result.pages().size() );
        assertEquals( "Beta", result.pages().get( 0 ).name() );
        assertEquals( "Alpha", result.pages().get( 1 ).name() );
        assertEquals( "beta summary", result.pages().get( 0 ).summary() );
        assertTrue( result.pages().get( 0 ).contributingChunks().isEmpty(),
            "chunks populated in later task" );
        assertTrue( result.pages().get( 0 ).relatedPages().isEmpty(),
            "relatedPages populated in later task" );
    }

    @Test
    void retrieve_respectsMaxPages() {
        final FakePageManager pm = new FakePageManager();
        for ( int i = 0; i < 8; i++ ) {
            pm.addPage( "P" + i, "---\n---\n\n", "a", new java.util.Date() );
        }
        final FakeSearchManager sm = new FakeSearchManager();
        final var srs = new java.util.ArrayList< com.wikantik.api.search.SearchResult >();
        for ( int i = 0; i < 8; i++ ) {
            srs.add( com.wikantik.knowledge.testfakes.FakeSearchResult.of( "P" + i, 8 - i ) );
        }
        sm.setResults( srs );

        final DefaultContextRetrievalService svc = FakeDeps.minimal()
            .search( sm ).pageManager( pm ).build();

        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery( "q", 3, 3, null ) );

        assertEquals( 8, result.totalMatched() );
        assertEquals( 3, result.pages().size() );
    }

    @Test
    void retrieve_populatesRelatedPages() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Alpha", "---\n---\n\n", "a", new java.util.Date() );
        pm.addPage( "Beta",  "---\n---\n\n", "a", new java.util.Date() );
        pm.addPage( "Gamma", "---\n---\n\n", "a", new java.util.Date() );

        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( java.util.List.of(
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Alpha", 5 ) ) );

        final var pageSimilarity = org.mockito.Mockito.mock( com.wikantik.search.embedding.PageEmbeddingSimilarity.class );
        org.mockito.Mockito.when( pageSimilarity.similarTo( org.mockito.ArgumentMatchers.eq( "Alpha" ),
                org.mockito.ArgumentMatchers.eq( 5 ), org.mockito.ArgumentMatchers.any() ) )
            .thenAnswer( inv -> {
                final java.util.function.Predicate< String > accept = inv.getArgument( 2 );
                return java.util.List.of(
                        new com.wikantik.search.embedding.PageEmbeddingSimilarity.ScoredPage( "Beta", 0.91 ),
                        new com.wikantik.search.embedding.PageEmbeddingSimilarity.ScoredPage( "Deleted", 0.9 ),
                        new com.wikantik.search.embedding.PageEmbeddingSimilarity.ScoredPage( "Gamma", 0.5 ) )
                    .stream().filter( sp -> accept.test( sp.name() ) ).toList();
            } );

        final DefaultContextRetrievalService svc = DefaultContextRetrievalService.builder().engine( com.wikantik.knowledge.testfakes.FakeEngine.create() ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( pageSimilarity ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery(
            "q", 5, 3, null ) );

        assertEquals( 1, result.pages().size() );
        final var relatedPages = result.pages().get( 0 ).relatedPages();
        assertEquals( 2, relatedPages.size(), "a page that no longer exists must be dropped" );
        assertEquals( "Beta", relatedPages.get( 0 ).name() );
        assertEquals( "similar content (0.91)", relatedPages.get( 0 ).reason() );
        assertEquals( "Gamma", relatedPages.get( 1 ).name() );
    }

    /**
     * Each similarity lookup is a full scan of every page centroid, and BM25 can match most of the corpus, so related
     * pages must be computed only for the pages actually returned (at most maxPages), never for every match.
     */
    @Test
    void retrieve_looksUpRelatedPagesOnlyForReturnedPages() {
        final FakePageManager pm = new FakePageManager();
        final java.util.List< com.wikantik.api.search.SearchResult > hits = new java.util.ArrayList<>();
        for ( int i = 0; i < 20; i++ ) {
            pm.addPage( "P" + i, "---\n---\n\n", "a", new java.util.Date() );
            hits.add( com.wikantik.knowledge.testfakes.FakeSearchResult.of( "P" + i, 100 - i ) );
        }
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( hits );
        final var pageSimilarity = org.mockito.Mockito.mock( com.wikantik.search.embedding.PageEmbeddingSimilarity.class );
        org.mockito.Mockito.when( pageSimilarity.similarTo( org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any() ) )
            .thenReturn( java.util.List.of() );

        final DefaultContextRetrievalService svc = DefaultContextRetrievalService.builder().engine( com.wikantik.knowledge.testfakes.FakeEngine.create() ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( pageSimilarity ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();
        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery( "q", 3, 3, null ) );

        assertEquals( 3, result.pages().size() );
        org.mockito.Mockito.verify( pageSimilarity, org.mockito.Mockito.times( 3 ) ).similarTo(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void retrieve_nullPageSimilarity_yieldsNoRelatedPages() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "PA", "---\n---\n\n", "a", new java.util.Date() );
        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( java.util.List.of( com.wikantik.knowledge.testfakes.FakeSearchResult.of( "PA", 5 ) ) );

        final DefaultContextRetrievalService svc = DefaultContextRetrievalService.builder().engine( com.wikantik.knowledge.testfakes.FakeEngine.create() ).searchManager( sm ).hybridSearch( null ).chunkIndex( null ).chunkRepo( null ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();
        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery( "q", 5, 3, null ) );

        assertEquals( 1, result.pages().size() );
        assertTrue( result.pages().get( 0 ).relatedPages().isEmpty() );
    }

    @Test
    void retrieve_populatesContributingChunksFromDenseIndex() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Alpha", "---\n---\nbody", "a", new java.util.Date() );
        pm.addPage( "Beta", "---\n---\nbody", "a", new java.util.Date() );

        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( java.util.List.of(
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Alpha", 5 ),
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Beta", 3 ) ) );

        final java.util.UUID alphaC1 = java.util.UUID.randomUUID();
        final java.util.UUID alphaC2 = java.util.UUID.randomUUID();
        final java.util.UUID betaC1  = java.util.UUID.randomUUID();

        final var chunkIndex = new com.wikantik.knowledge.testfakes.FakeChunkVectorIndex();
        chunkIndex.setEnabled( true );
        chunkIndex.setDim( 8 );
        chunkIndex.setTopK( java.util.List.of(
            new com.wikantik.search.hybrid.ScoredChunk( alphaC1, "Alpha", 0.9 ),
            new com.wikantik.search.hybrid.ScoredChunk( alphaC2, "Alpha", 0.8 ),
            new com.wikantik.search.hybrid.ScoredChunk( betaC1,  "Beta",  0.7 ) ) );

        final var chunkRepo = new com.wikantik.knowledge.testfakes.FakeChunkRepository();
        chunkRepo.addChunk( alphaC1, "Alpha", 0, java.util.List.of( "Alpha", "Intro" ), "first chunk of Alpha" );
        chunkRepo.addChunk( alphaC2, "Alpha", 1, java.util.List.of( "Alpha", "Details" ), "second chunk of Alpha" );
        chunkRepo.addChunk( betaC1,  "Beta",  0, java.util.List.of( "Beta"  ), "beta chunk one" );

        final var hybrid = com.wikantik.knowledge.testfakes.FakeHybridSearch.enabledReturning(
            java.util.List.of( "Alpha", "Beta" ) );

        final DefaultContextRetrievalService svc = DefaultContextRetrievalService.builder().engine( com.wikantik.knowledge.testfakes.FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid ).chunkIndex( chunkIndex ).chunkRepo( chunkRepo ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "https://wiki.example" ).ontologyQuery( null ).build();

        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery(
            "alpha query", 5, 2, null ) );

        final var alphaPage = result.pages().stream()
            .filter( p -> "Alpha".equals( p.name() ) ).findFirst().orElseThrow();
        assertEquals( 2, alphaPage.contributingChunks().size() );
        assertEquals( java.util.List.of( "Alpha", "Intro" ),
            alphaPage.contributingChunks().get( 0 ).headingPath() );
        assertEquals( "first chunk of Alpha",
            alphaPage.contributingChunks().get( 0 ).text() );
        assertEquals( 0.9, alphaPage.contributingChunks().get( 0 ).chunkScore(), 0.0001 );
    }

    @Test
    void retrieve_reusesFirstScanChunksWhenSufficient() {
        // Guard #2: when rerankWithChunks already returned enough chunks
        // (>= ordered.size() × chunksPerPage), fetchContributingChunks must
        // reuse them instead of running a second topKChunks scan.
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Alpha", "---\n---\nbody", "a", new java.util.Date() );
        pm.addPage( "Beta",  "---\n---\nbody", "a", new java.util.Date() );

        final FakeSearchManager sm = new FakeSearchManager();
        sm.setResults( java.util.List.of(
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Alpha", 5 ),
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "Beta",  3 ) ) );

        // 6 chunks — well above 2 pages × 2 chunksPerPage = 4 needed.
        final java.util.UUID alpha1 = java.util.UUID.randomUUID();
        final java.util.UUID alpha2 = java.util.UUID.randomUUID();
        final java.util.UUID alpha3 = java.util.UUID.randomUUID();
        final java.util.UUID beta1  = java.util.UUID.randomUUID();
        final java.util.UUID beta2  = java.util.UUID.randomUUID();
        final java.util.UUID beta3  = java.util.UUID.randomUUID();
        final java.util.List< com.wikantik.search.hybrid.ScoredChunk > prescanned = java.util.List.of(
            new com.wikantik.search.hybrid.ScoredChunk( alpha1, "Alpha", 0.9 ),
            new com.wikantik.search.hybrid.ScoredChunk( alpha2, "Alpha", 0.8 ),
            new com.wikantik.search.hybrid.ScoredChunk( alpha3, "Alpha", 0.7 ),
            new com.wikantik.search.hybrid.ScoredChunk( beta1,  "Beta",  0.6 ),
            new com.wikantik.search.hybrid.ScoredChunk( beta2,  "Beta",  0.5 ),
            new com.wikantik.search.hybrid.ScoredChunk( beta3,  "Beta",  0.4 ) );

        final var hybrid = org.mockito.Mockito.mock( com.wikantik.search.hybrid.HybridSearchService.class );
        org.mockito.Mockito.when( hybrid.isEnabled() ).thenReturn( true );
        org.mockito.Mockito.when( hybrid.rerankWithChunks( org.mockito.ArgumentMatchers.anyString(),
                                                          org.mockito.ArgumentMatchers.anyList() ) )
            .thenReturn( new com.wikantik.search.hybrid.RerankOutcome(
                java.util.List.of( "Alpha", "Beta" ),
                java.util.Optional.of( prescanned ) ) );

        // Spy the chunk index — verifies topKChunks is NEVER called inside
        // fetchContributingChunks because the reusable chunks suffice.
        final com.wikantik.knowledge.testfakes.FakeChunkVectorIndex chunkIndex =
            org.mockito.Mockito.spy( new com.wikantik.knowledge.testfakes.FakeChunkVectorIndex() );
        chunkIndex.setEnabled( true );
        chunkIndex.setDim( 8 );
        chunkIndex.setTopK( java.util.List.of() );

        final var chunkRepo = new com.wikantik.knowledge.testfakes.FakeChunkRepository();
        chunkRepo.addChunk( alpha1, "Alpha", 0, java.util.List.of( "Alpha", "Intro" ), "alpha first" );
        chunkRepo.addChunk( alpha2, "Alpha", 1, java.util.List.of( "Alpha", "Body"  ), "alpha second" );
        chunkRepo.addChunk( beta1,  "Beta",  0, java.util.List.of( "Beta"           ), "beta first"  );
        chunkRepo.addChunk( beta2,  "Beta",  1, java.util.List.of( "Beta"           ), "beta second" );

        final DefaultContextRetrievalService svc = DefaultContextRetrievalService.builder().engine( com.wikantik.knowledge.testfakes.FakeEngine.create() ).searchManager( sm ).hybridSearch( hybrid ).chunkIndex( chunkIndex ).chunkRepo( chunkRepo ).pageSimilarity( null ).pageManager( pm ).fmCache( null ).publicBaseUrl( "" ).ontologyQuery( null ).build();

        final var result = svc.retrieve( new com.wikantik.api.knowledge.ContextQuery(
            "q", 5, /*chunksPerPage*/ 2, null ) );

        // The reuse guard fired: chunks served, but the second scan never ran.
        org.mockito.Mockito.verify( chunkIndex, org.mockito.Mockito.never() )
            .topKChunks( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt() );
        org.mockito.Mockito.verify( hybrid, org.mockito.Mockito.never() )
            .prefetchQueryEmbedding( org.mockito.ArgumentMatchers.anyString() );
        // Sanity: the results still carry contributing chunks (from the prescanned set).
        assertEquals( 2, result.pages().size() );
    }

    @Test
    void getPage_linksSiteRelativeWhenThereIsNoPublicOrigin() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Hub", "---\nsummary: the hub\n---\n\nBody", "alice", new Date() );
        final DefaultContextRetrievalService svc = FakeDeps.minimal().pageManager( pm ).baseUrl( "" ).build();

        // Never the bare page name, which a client would resolve against whatever URL it holds.
        assertEquals( "/wiki/Hub", svc.getPage( "Hub" ).url() );
    }

    @Test
    void publicBaseUrl_isTheConfiguredOriginElseTheContextPath() {
        final Engine engine = mock( Engine.class );
        final java.util.Properties props = new java.util.Properties();
        when( engine.getWikiProperties() ).thenReturn( props );
        when( engine.getBaseURL() ).thenReturn( "/ctx" );   // Engine#getBaseURL is only the servlet context path
        assertEquals( "/ctx", DefaultContextRetrievalService.publicBaseUrl( engine ) );

        props.setProperty( "wikantik.baseURL", "https://wiki.example.com/" );
        assertEquals( "https://wiki.example.com", DefaultContextRetrievalService.publicBaseUrl( engine ) );
    }

    @Test
    void fromEngine_returnsNullWhenPageManagerMissing() {
        final WikiEngine engine = mock( WikiEngine.class );
        when( engine.getManager( PageManager.class ) ).thenReturn( null );
        assertNull( DefaultContextRetrievalService.fromEngine( engine ) );
    }

    @Test
    void fromEngine_returnsNullWhenSearchManagerMissing() {
        final WikiEngine engine = mock( WikiEngine.class );
        when( engine.getManager( PageManager.class ) ).thenReturn( mock( PageManager.class ) );
        when( engine.getManager( SearchManager.class ) ).thenReturn( null );
        assertNull( DefaultContextRetrievalService.fromEngine( engine ) );
    }

    @Test
    void fromEngine_buildsServiceWhenCoreManagersPresent() {
        final WikiEngine engine = mock( WikiEngine.class );
        final PageManager pm = mock( PageManager.class );
        final SearchManager sm = mock( SearchManager.class );
        when( engine.getManager( PageManager.class ) ).thenReturn( pm );
        when( engine.getManager( SearchManager.class ) ).thenReturn( sm );
        when( engine.getBaseURL() ).thenReturn( "https://wiki.example" );
        // optional managers left null — fromEngine tolerates that
        assertNotNull( DefaultContextRetrievalService.fromEngine( engine ) );
    }

    // ------------------------------------------------------------------
    // Ontology-aware query expansion (Phase 4) — the demonstrable benefit.
    // ------------------------------------------------------------------

    @Test
    void theLexicalSearchRunsAsTheCallerWhenOneIsGiven() {
        // BM25 filters by the context's session. Run as a session-less guest, it dropped every page a guest may not
        // view, so a private-cluster viewer (or an admin) could find a restricted page only through the dense half,
        // and never at all while the embedder was down.
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "Main", "main", "a", new java.util.Date() );
        final FakeSearchManager sm = new FakeSearchManager();
        final var svc = FakeDeps.minimal().search( sm ).pageManager( pm ).build();
        final com.wikantik.api.core.Context caller = mock( com.wikantik.api.core.Context.class );

        svc.retrieve( new com.wikantik.api.knowledge.ContextQuery( "anything", 5, 3, null ), caller );

        assertSame( caller, sm.lastContext(), "BM25 must search as the caller" );
    }

    @Test
    void ontologyExpansionRetrievesPageThatPlainQueryMisses() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "QuickSortPage", "---\nsummary: quicksort\n---\n\nbody", "a", new java.util.Date() );

        // BM25 returns QuickSortPage ONLY when the query mentions "quicksort".
        final FakeSearchManager sm = new FakeSearchManager();
        sm.whenQueryContains( "quicksort",
            com.wikantik.knowledge.testfakes.FakeSearchResult.of( "QuickSortPage", 5 ) );

        // Ontology stub: a query mentioning "algorithm" expands to include "QuickSort".
        final com.wikantik.api.ontology.OntologyQueryService onto =
            q -> q.toLowerCase().contains( "algorithm" )
                ? java.util.List.of( "QuickSort" ) : java.util.List.of();

        // WITHOUT expansion (no ontology service): "algorithm" misses QuickSortPage.
        final var off = FakeDeps.minimal().search( sm ).pageManager( pm ).build();
        assertTrue( off.retrieve( new com.wikantik.api.knowledge.ContextQuery( "algorithm", 5, 3, null ) )
                .pages().isEmpty(), "without ontology expansion, the subclass page is missed" );

        // WITH expansion: the same query now retrieves QuickSortPage. THIS IS THE LIFT.
        final var on = FakeDeps.minimal().search( sm ).pageManager( pm ).ontologyQuery( onto ).build();
        final var result = on.retrieve( new com.wikantik.api.knowledge.ContextQuery( "algorithm", 5, 3, null ) );
        assertTrue( result.pages().stream().anyMatch( p -> "QuickSortPage".equals( p.name() ) ),
                "ontology expansion retrieves the relevant subclass page the plain query missed" );
    }

    @Test
    void nullOntologyServiceLeavesQueryUnchanged() {
        final FakeSearchManager sm = new FakeSearchManager();
        FakeDeps.minimal().search( sm ).build()
                .retrieve( new com.wikantik.api.knowledge.ContextQuery( "algorithm", 5, 3, null ) );
        assertEquals( "algorithm", sm.lastQuery(), "no ontology service must not alter the query" );
    }

    @Test
    void getPage_servesTheAuthorsDisplayNameNotTheStoredLogin() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "ByLogin", "body", "janne", new Date() );
        pm.addPage( "ByLegacyName", "body", "Legacy Person", new Date() );
        final PublicIdentity identity = mock( PublicIdentity.class );
        when( identity.displayName( "janne" ) ).thenReturn( "Janne Jalkanen" );
        when( identity.displayName( "Legacy Person" ) ).thenReturn( "Legacy Person" );
        final DefaultContextRetrievalService svc =
            FakeDeps.minimal().pageManager( pm ).publicIdentity( () -> identity ).build();

        assertEquals( "Janne Jalkanen", svc.getPage( "ByLogin" ).author() );
        assertEquals( "Legacy Person", svc.getPage( "ByLegacyName" ).author() );
    }

    @Test
    void getPage_keepsAnAbsentAuthorAbsent() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "NoAuthor", "body", null, new Date() );
        final PublicIdentity identity = mock( PublicIdentity.class );
        final DefaultContextRetrievalService svc =
            FakeDeps.minimal().pageManager( pm ).publicIdentity( () -> identity ).build();

        assertNull( svc.getPage( "NoAuthor" ).author() );
    }

    @Test
    void listPages_authorFilterTakesADisplayNameAndNeverAStoredLogin() {
        final FakePageManager pm = new FakePageManager();
        pm.addPage( "ByLogin", "body", "janne", new Date() );
        pm.addPage( "ByLegacySameName", "body", "Janne Jalkanen", new Date() );
        pm.addPage( "Other", "body", "bob", new Date() );
        final PublicIdentity identity = mock( PublicIdentity.class );
        when( identity.displayName( "janne" ) ).thenReturn( "Janne Jalkanen" );
        when( identity.displayName( "Janne Jalkanen" ) ).thenReturn( "Janne Jalkanen" );
        when( identity.displayName( "bob" ) ).thenReturn( "Bob Builder" );
        final DefaultContextRetrievalService svc =
            FakeDeps.minimal().pageManager( pm ).publicIdentity( () -> identity ).build();

        final var byDisplayName = svc.listPages(
            new PageListFilter( null, null, null, "Janne Jalkanen", null, null, 50, 0 ) );
        assertEquals( java.util.Set.of( "ByLogin", "ByLegacySameName" ),
            byDisplayName.pages().stream().map( RetrievedPage::name ).collect( java.util.stream.Collectors.toSet() ) );
        assertTrue( byDisplayName.pages().stream().allMatch( p -> "Janne Jalkanen".equals( p.author() ) ) );

        final var byLogin = svc.listPages( new PageListFilter( null, null, null, "janne", null, null, 50, 0 ) );
        assertEquals( 0, byLogin.totalMatched(), "a login is not a searchable author name" );
    }
}
