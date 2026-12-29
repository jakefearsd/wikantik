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

import com.wikantik.knowledge.chunking.ContentChunkRepository;
import com.wikantik.knowledge.chunking.ContentChunkRepository.MentionableChunk;
import com.wikantik.search.hybrid.ChunkVectorIndex;
import com.wikantik.search.hybrid.HybridFuser;
import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.QueryEmbedder;
import com.wikantik.search.hybrid.ScoredChunk;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exercises {@link HybridChunkSectionSource#candidates} and {@link HybridChunkSectionSource#debugRankings}
 * end-to-end with mocked dense/BM25 rankers and a real {@link HybridFuser}. The pure
 * grouping helper is covered separately by {@link HybridChunkSectionSourceTest}.
 */
class HybridChunkSectionSourceCandidatesTest {

    private static final UUID A1 = UUID.fromString( "00000000-0000-0000-0000-0000000000a1" );
    private static final UUID B1 = UUID.fromString( "00000000-0000-0000-0000-0000000000b1" );
    private static final double EXPECTED_MAX_DENSE_SCORE = 0.9;

    private static MentionableChunk chunk( final UUID id, final String page, final String head, final String text ) {
        return new MentionableChunk( id, page, 0, List.of( head ), text );
    }

    private static ScoredChunk scored( final UUID id, final String page, final double score ) {
        return new ScoredChunk( id, page, score );
    }

    private static HybridFuser fuser() {
        return new HybridFuser( 60, 0.5, 0.5, 0 );
    }

    @Test
    void candidates_fusesDenseAndBm25_andGroupsToSections() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 0.9 ), scored( B1, "PageB", 0.8 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 5.0 ), scored( B1, "PageB", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of(
            chunk( A1, "PageA", "Intro", "a1 text" ), chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final SectionCandidates candidates = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50 ).candidates( "query" );
        final List< CandidateSection > out = candidates.sections();

        // A1 ranks first in both lists → fuses ahead of B1; one section per (slug, heading).
        assertEquals( 2, out.size() );
        assertEquals( "PageA", out.get( 0 ).slug() );
        assertEquals( "a1 text", out.get( 0 ).text() );
        assertEquals( "PageB", out.get( 1 ).slug() );
        // Section score is each section's best-fused chunk's real dense cosine, not a rank proxy.
        assertEquals( 0.9, out.get( 0 ).denseScore(), 1e-9 );
        assertEquals( 0.8, out.get( 1 ).denseScore(), 1e-9 );
        assertTrue( candidates.denseCosineScale(), "hybrid path scores are real cosines" );
    }

    @Test
    void candidates_denseUnavailable_fallsBackToBm25Only() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.empty() );   // dense unavailable
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of( scored( B1, "PageB", 5.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of( chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final List< CandidateSection > out = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50 ).candidates( "query" ).sections();

        assertEquals( 1, out.size() );
        assertEquals( "PageB", out.get( 0 ).slug() );
        // BM25-only match has no entry in the dense-cosine map → denseScore defaults to 0.0.
        assertEquals( 0.0, out.get( 0 ).denseScore(), 1e-9 );
        verify( dense, org.mockito.Mockito.never() ).topKChunks( any(), anyInt() );
    }

    @Test
    void candidates_bothEmpty_returnsEmpty() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.empty() );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of() );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );

        final List< CandidateSection > out = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50 ).candidates( "query" ).sections();

        assertTrue( out.isEmpty() );
        verify( repo, org.mockito.Mockito.never() ).findByIds( anyList() );
    }

    @Test
    void debugRankings_returnsDenseAndBm25_sortedScoreDesc() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        // intentionally unsorted input → toDebugRanks must sort score-desc
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 0.3 ), scored( B1, "PageB", 0.9 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of( scored( B1, "PageB", 1.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );

        final Map< String, List< HybridChunkSectionSource.DebugRank > > ranks =
            new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50 ).debugRankings( "q", 25 );

        assertEquals( java.util.Set.of( "dense", "bm25" ), ranks.keySet() );
        assertEquals( B1.toString(), ranks.get( "dense" ).get( 0 ).chunkId() );    // 0.9 sorts first
        assertEquals( 0.9, ranks.get( "dense" ).get( 0 ).score(), 1e-9 );
        assertEquals( A1.toString(), ranks.get( "dense" ).get( 1 ).chunkId() );
        assertEquals( 1, ranks.get( "bm25" ).size() );

        // the requested k is forwarded to both rankers (the truncation lever for the sweep)
        verify( dense ).topKChunks( any(), eq( 25 ) );
        verify( bm25 ).topKChunks( anyString(), eq( 25 ) );
    }

    @Test
    void debugRankings_nonPositiveK_usesTopK() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of() );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of() );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );

        new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 77 ).debugRankings( "q", 0 );

        final ArgumentCaptor< Integer > k = ArgumentCaptor.forClass( Integer.class );
        verify( dense ).topKChunks( any(), k.capture() );
        assertEquals( 77, k.getValue(), "k<=0 falls back to the configured topK" );
    }

    @Test
    void topSimilarityIsMaxDenseCosineBeforeFusion() {
        // dense index returns scored chunks; the max score must surface even though
        // the fused section order uses the rank proxy.
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 0.9 ), scored( B1, "PageB", 0.8 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 5.0 ), scored( B1, "PageB", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of(
            chunk( A1, "PageA", "Intro", "a1 text" ), chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final SectionCandidates c = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50 ).candidates( "deploy" );
        assertEquals( EXPECTED_MAX_DENSE_SCORE, c.topSimilarity(), 1e-9 );
    }

    @Test
    void noDenseRankingYieldsMinusOne() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.empty() );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of( scored( B1, "PageB", 5.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of( chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final SectionCandidates c = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50 ).candidates( "deploy" );
        assertEquals( -1.0, c.topSimilarity() );
    }

    @Test
    void lexicalOnlyReportsUnknownScale() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of( scored( A1, "PageA", 0.9 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 5.0 ), scored( B1, "PageB", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of(
            chunk( A1, "PageA", "Intro", "a1 text" ), chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final SectionCandidates c = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50, true ).candidates( "query" );

        assertEquals( -1.0, c.topSimilarity() );
        assertFalse( c.denseCosineScale() );
        assertEquals( 2, c.sections().size() );
    }

    @Test
    void lexicalOnlySkipsNothingWhenEmbedderIsDown() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.empty() );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of( scored( B1, "PageB", 5.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of( chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final SectionCandidates c = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, fuser(), 50, true ).candidates( "query" );

        assertEquals( 1, c.sections().size() );
        assertEquals( -1.0, c.topSimilarity() );
    }

    private static final UUID X1 = UUID.fromString( "00000000-0000-0000-0000-0000000000c1" );

    /** Dense ranks A,B; BM25 ranks B,X,A: weights 0.5/1.5 put A first, weights 1.0/1.0 put B first. */
    private static HybridChunkSectionSource shortQuerySource( final ShortQueryFusion shortQuery ) {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 0.9 ), scored( B1, "PageB", 0.8 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( B1, "PageB", 5.0 ), scored( X1, "PageX", 4.0 ), scored( A1, "PageA", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of(
            chunk( A1, "PageA", "Intro", "a1 text" ), chunk( B1, "PageB", "Details", "b1 text" ),
            chunk( X1, "PageX", "Other", "x1 text" ) ) );
        final HybridFuser normal = new HybridFuser( 60, 0.5, 1.5, 0 );
        return shortQuery == null
            ? new HybridChunkSectionSource( embedder, dense, bm25, repo, normal, 50 )
            : new HybridChunkSectionSource( embedder, dense, bm25, repo, normal, 50, shortQuery );
    }

    private static String firstSlug( final SectionCandidates c ) {
        return c.sections().get( 0 ).slug();
    }

    @Test
    void shortQueryUsesTheShortQueryWeights() {
        final HybridChunkSectionSource source =
            shortQuerySource( new ShortQueryFusion( true, 3, new HybridFuser( 60, 1.0, 1.0, 0 ) ) );

        assertEquals( "PageB", firstSlug( source.candidates( "two terms" ) ) );
        assertEquals( "PageA", firstSlug( source.candidates( "five terms in this query" ) ) );
    }

    @Test
    void shortQueryDisabled_isIdentical() {
        final HybridChunkSectionSource sixArg = shortQuerySource( null );
        final HybridChunkSectionSource sevenArg = shortQuerySource( ShortQueryFusion.disabled() );

        for ( final String q : List.of( "two terms", "five terms in this query" ) ) {
            assertEquals( sixArg.candidates( q ), sevenArg.candidates( q ), q );
        }
        assertEquals( "PageA", firstSlug( sixArg.candidates( "two terms" ) ) );
    }

    private static UUID uuid( final int n ) {
        return UUID.fromString( String.format( "00000000-0000-0000-0000-%012d", n ) );
    }

    @Test
    void pageFilterAppliesBeforeFusionTruncation() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final List< ScoredChunk > denseRanked = new java.util.ArrayList<>();
        final List< ScoredChunk > bm25Ranked = new java.util.ArrayList<>();
        final List< MentionableChunk > stored = new java.util.ArrayList<>();
        for ( int i = 1; i <= 30; i++ ) {
            final String page = i <= 20 ? "Out" + i : "In" + i;
            denseRanked.add( scored( uuid( i ), page, 0.9 - 0.01 * i ) );
            bm25Ranked.add( scored( uuid( i ), page, 40.0 - i ) );
            stored.add( chunk( uuid( i ), page, "H", "text " + i ) );
        }
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( denseRanked );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( bm25Ranked );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( stored );
        final HybridChunkSectionSource source = new HybridChunkSectionSource(
            embedder, dense, bm25, repo, new HybridFuser( 60, 0.5, 0.5, 20 ), 50 );

        final List< CandidateSection > unfiltered = source.candidates( "q", null ).sections();
        final List< CandidateSection > filtered = source.candidates( "q", slug -> slug.startsWith( "In" ) ).sections();

        assertTrue( unfiltered.stream().noneMatch( s -> s.slug().startsWith( "In" ) ),
            "ranks beyond the fusion truncation contribute nothing without the filter" );
        assertFalse( filtered.isEmpty(), "in-scope sections come back once the filter runs first" );
        assertTrue( filtered.stream().allMatch( s -> s.slug().startsWith( "In" ) ) );
        assertEquals( "In21", filtered.get( 0 ).slug() );
    }

    @Test
    void pageFilterTopSimilarityIsInScope() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 0.80 ), scored( B1, "PageB", 0.62 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 5.0 ), scored( B1, "PageB", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of(
            chunk( A1, "PageA", "Intro", "a1 text" ), chunk( B1, "PageB", "Details", "b1 text" ) ) );

        final SectionCandidates c = new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50 )
            .candidates( "q", "PageB"::equals );

        assertEquals( 0.62, c.topSimilarity(), 1e-9 );
        assertEquals( 1, c.sections().size() );
        assertEquals( "PageB", c.sections().get( 0 ).slug() );
        assertEquals( List.of( new SectionKey( "PageB", List.of( "Details" ) ) ),
            List.copyOf( c.pooledChunkIndexes().keySet() ) );
    }

    @Test
    void nullPageFilter_isIdentical() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 0.9 ), scored( B1, "PageB", 0.8 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "PageA", 5.0 ), scored( B1, "PageB", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of(
            chunk( A1, "PageA", "Intro", "a1 text" ), chunk( B1, "PageB", "Details", "b1 text" ) ) );
        final HybridChunkSectionSource source = new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50 );

        assertEquals( source.candidates( "query" ), source.candidates( "query", null ) );
    }

    @Test
    void denseHitsAllOutOfScopeReportZeroSimilarityNotUnavailable() {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of( scored( A1, "PageA", 0.9 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of( scored( B1, "PageB", 3.0 ) ) );
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        when( repo.findByIds( anyList() ) ).thenReturn( List.of( chunk( B1, "PageB", "Details", "b1 text" ) ) );
        final HybridChunkSectionSource source = new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50 );

        final SectionCandidates scoped = source.candidates( "query", "PageB"::equals );
        assertEquals( 1, scoped.sections().size() );
        assertEquals( 0.0, scoped.topSimilarity(), 1e-9 );
        assertEquals( EXPECTED_MAX_DENSE_SCORE, source.candidates( "query" ).topSimilarity(), 1e-9 );

        final HybridChunkSectionSource lexical =
            new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50, true );
        assertEquals( -1.0, lexical.candidates( "query", "PageB"::equals ).topSimilarity(), 1e-9 );
    }

    private static final UUID N1 = UUID.fromString( "00000000-0000-0000-0000-0000000000c1" );
    private static final UUID N2 = UUID.fromString( "00000000-0000-0000-0000-0000000000c2" );

    /** Dense and BM25 both find only PageA; the chunk store holds sections whose headings start with SA-91 and SA-92. */
    private static HybridChunkSectionSource identifierSource( final ContentChunkRepository repo, final boolean lexical ) {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of( scored( A1, "PageA", 0.3 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of( scored( A1, "PageA", 3.0 ) ) );
        final List< MentionableChunk > stored = List.of( chunk( A1, "PageA", "Intro", "a1 text" ),
            chunk( N1, "Log", "SA-91: Backups", "sa 91" ), chunk( N2, "Log", "SA-92: Agents", "sa 92" ) );
        when( repo.findByIds( anyList() ) ).thenAnswer( inv -> {
            final List< UUID > ids = inv.getArgument( 0 );
            return stored.stream().filter( c -> ids.contains( c.id() ) ).toList();
        } );
        when( repo.findSectionStartsByHeading( anyList(), anyInt() ) ).thenAnswer( inv -> {
            final List< String > patterns = inv.getArgument( 0 );
            return stored.stream().filter( c -> patterns.stream().anyMatch(
                p -> java.util.regex.Pattern.compile( p ).matcher( c.headingPath().get( 0 ) ).find() ) ).toList();
        } );
        return new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50, lexical );
    }

    private static List< String > texts( final SectionCandidates c ) {
        return c.sections().stream().map( CandidateSection::text ).toList();
    }

    @Test
    void aSectionNamedByTheQuerysIdentifierLeadsEvenWhenNeitherRankerFoundIt() {
        for ( final boolean lexical : new boolean[]{ false, true } ) {
            final SectionCandidates c =
                identifierSource( mock( ContentChunkRepository.class ), lexical ).candidates( "SA-92" );
            assertEquals( List.of( "sa 92", "a1 text" ), texts( c ) );
        }
    }

    @Test
    void severalIdentifiersLeadInTheQuerysOrder() {
        assertEquals( List.of( "sa 92", "sa 91", "a1 text" ),
            texts( identifierSource( mock( ContentChunkRepository.class ), false ).candidates( "SA-92 or sa-91?" ) ) );
    }

    @Test
    void aNamedSectionOutsideThePageFilterIsNotReturned() {
        assertEquals( List.of( "a1 text" ), texts( identifierSource( mock( ContentChunkRepository.class ), false )
            .candidates( "SA-92", "PageA"::equals ) ) );
    }

    @Test
    void aQueryWithoutAnIdentifierNeverSearchesHeadings() {
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        assertEquals( List.of( "a1 text" ), texts( identifierSource( repo, false ).candidates( "agent backups" ) ) );
        verify( repo, org.mockito.Mockito.never() ).findSectionStartsByHeading( anyList(), anyInt() );
    }

    @Test
    void aFailedHeadingLookupKeepsTheOrdinaryRanking() {
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        final HybridChunkSectionSource source = identifierSource( repo, false );
        org.mockito.Mockito.doThrow( new RuntimeException( "db down" ) )
            .when( repo ).findSectionStartsByHeading( anyList(), anyInt() );
        assertEquals( List.of( "a1 text" ), texts( source.candidates( "SA-92" ) ) );
    }

    private static final UUID H1 = UUID.fromString( "00000000-0000-0000-0000-0000000000d1" );
    private static final UUID H2 = UUID.fromString( "00000000-0000-0000-0000-0000000000d2" );

    /** Both rankers put HostDocker3 before the second section of HostDocker2; HybridRetrieval is in neither. */
    private static HybridChunkSectionSource pageNameSource( final ContentChunkRepository repo ) {
        final QueryEmbedder embedder = mock( QueryEmbedder.class );
        when( embedder.embed( anyString() ) ).thenReturn( Optional.of( new float[]{ 0.1f } ) );
        final ChunkVectorIndex dense = mock( ChunkVectorIndex.class );
        when( dense.topKChunks( any(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "HostDocker3", 0.7 ), scored( H2, "HostDocker2", 0.6 ) ) );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.topKChunks( anyString(), anyInt() ) ).thenReturn( List.of(
            scored( A1, "HostDocker3", 5.0 ), scored( H2, "HostDocker2", 4.0 ) ) );
        final List< MentionableChunk > stored = List.of( chunk( A1, "HostDocker3", "Ports", "d3" ),
            chunk( H2, "HostDocker2", "Ports", "d2" ), chunk( H1, "HybridRetrieval", "Overview", "hr" ) );
        when( repo.findByIds( anyList() ) ).thenAnswer( inv -> {
            final List< UUID > ids = inv.getArgument( 0 );
            return stored.stream().filter( c -> ids.contains( c.id() ) ).toList();
        } );
        when( repo.listChunkIdsForPage( "HybridRetrieval" ) ).thenReturn( List.of( H1, N1 ) );
        return new HybridChunkSectionSource( embedder, dense, bm25, repo, fuser(), 50 );
    }

    @Test
    void aPageNamedInTheQueryLeadsWithItsBestRankedSection() {
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        final List< CandidateSection > out = pageNameSource( repo ).candidates( "HostDocker2 ports in use" ).sections();

        assertEquals( List.of( "HostDocker2", "HostDocker3" ), out.stream().map( CandidateSection::slug ).toList() );
        assertEquals( 0.6, out.get( 0 ).denseScore(), 1e-9, "the section keeps its real similarity" );
        verify( repo, org.mockito.Mockito.never() ).listChunkIdsForPage( anyString() );
    }

    @Test
    void aNamedPageNoRankerFoundLeadsWithItsFirstSection() {
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        final List< CandidateSection > out = pageNameSource( repo ).candidates( "HybridRetrieval" ).sections();

        assertEquals( "HybridRetrieval", out.get( 0 ).slug() );
        assertEquals( 3, out.size() );
    }

    @Test
    void aNamedPageOutsideTheFilterIsNeitherLookedUpNorServed() {
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        final List< CandidateSection > out = pageNameSource( repo )
            .candidates( "HybridRetrieval", slug -> !"HybridRetrieval".equals( slug ) ).sections();

        assertTrue( out.stream().noneMatch( s -> "HybridRetrieval".equals( s.slug() ) ) );
        verify( repo, org.mockito.Mockito.never() ).listChunkIdsForPage( anyString() );
    }

    @Test
    void aClassNameThatIsNoPageLeavesTheRankingAlone() {
        final HybridChunkSectionSource source = pageNameSource( mock( ContentChunkRepository.class ) );
        assertEquals( source.candidates( "ports" ).sections(), source.candidates( "ConfigSurfaceDriftTest" ).sections() );
    }

    @Test
    void aFailedPageLookupServesTheOrdinaryRanking() {
        final ContentChunkRepository repo = mock( ContentChunkRepository.class );
        final HybridChunkSectionSource source = pageNameSource( repo );
        when( repo.listChunkIdsForPage( "HybridRetrieval" ) ).thenThrow( new RuntimeException( "db down" ) );

        assertEquals( "HostDocker3", source.candidates( "HybridRetrieval" ).sections().get( 0 ).slug() );
    }
}
