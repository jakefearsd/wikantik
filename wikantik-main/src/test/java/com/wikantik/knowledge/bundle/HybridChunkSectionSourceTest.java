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

import com.wikantik.knowledge.chunking.ContentChunkRepository.MentionableChunk;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class HybridChunkSectionSourceTest {

    private static final UUID A1 = UUID.fromString( "00000000-0000-0000-0000-0000000000a1" );
    private static final UUID A2 = UUID.fromString( "00000000-0000-0000-0000-0000000000a2" );
    private static final UUID B1 = UUID.fromString( "00000000-0000-0000-0000-0000000000b1" );

    private static MentionableChunk chunk( final UUID id, final String page, final List< String > hp, final String text ) {
        return new MentionableChunk( id, page, 0, hp, text );
    }

    @Test
    void groupsToSectionsKeepingBestFusedChunkPerSection() {
        // Fused order A1, A2, B1. A1 and A2 are the same section (PageA > Intro) → A2 deduped.
        final Map< UUID, MentionableChunk > byId = new LinkedHashMap<>();
        byId.put( A1, chunk( A1, "PageA", List.of( "Intro" ), "first chunk of intro" ) );
        byId.put( A2, chunk( A2, "PageA", List.of( "Intro" ), "second chunk of intro" ) );
        byId.put( B1, chunk( B1, "PageB", List.of( "Details" ), "details chunk" ) );
        final Map< String, Double > denseCosById = Map.of( A1.toString(), 0.8, B1.toString(), 0.5 );

        final List< CandidateSection > out = HybridChunkSectionSource.groupToSections(
            List.of( A1.toString(), A2.toString(), B1.toString() ), byId, denseCosById );

        assertEquals( 2, out.size() );
        assertEquals( "PageA", out.get( 0 ).slug() );
        assertEquals( List.of( "Intro" ), out.get( 0 ).headingPath() );
        assertEquals( "first chunk of intro", out.get( 0 ).text() );   // best-fused chunk wins, not A2
        assertEquals( "PageB", out.get( 1 ).slug() );
        // Section score is the best-fused chunk's real dense cosine (not a fused-rank proxy).
        assertEquals( 0.8, out.get( 0 ).denseScore(), 1e-9 );
        assertEquals( 0.5, out.get( 1 ).denseScore(), 1e-9 );
    }

    @Test
    void skipsFusedIdsMissingFromHydration() {
        final Map< UUID, MentionableChunk > byId = new LinkedHashMap<>();
        byId.put( B1, chunk( B1, "PageB", List.of( "Details" ), "details" ) );
        final Map< String, Double > denseCosById = Map.of( B1.toString(), 0.5 );
        // A1 is in the fused order but absent from byId (e.g. dropped during hydration) → skipped.
        final List< CandidateSection > out = HybridChunkSectionSource.groupToSections(
            List.of( A1.toString(), B1.toString() ), byId, denseCosById );
        assertEquals( 1, out.size() );
        assertEquals( "PageB", out.get( 0 ).slug() );
    }

    @Test
    void bm25OnlyChunkAbsentFromDenseMapScoresZero() {
        final Map< UUID, MentionableChunk > byId = new LinkedHashMap<>();
        byId.put( B1, chunk( B1, "PageB", List.of( "Details" ), "details chunk" ) );
        // B1 has no entry in denseCosById (a BM25-only match) → denseScore defaults to 0.0.
        final List< CandidateSection > out = HybridChunkSectionSource.groupToSections(
            List.of( B1.toString() ), byId, Map.of() );
        assertEquals( 1, out.size() );
        assertEquals( 0.0, out.get( 0 ).denseScore(), 1e-9 );
    }

    @Test
    void sectionScoreIsItsBestChunkNotItsFirstFused() {
        final UUID c1 = UUID.fromString( "00000000-0000-0000-0000-0000000000c1" );
        final UUID c2 = UUID.fromString( "00000000-0000-0000-0000-0000000000c2" );
        final UUID c3 = UUID.fromString( "00000000-0000-0000-0000-0000000000c3" );
        final Map< UUID, MentionableChunk > byId = new LinkedHashMap<>();
        byId.put( c1, chunk( c1, "PageA", List.of( "Intro" ), "c1 text" ) );
        byId.put( c2, chunk( c2, "PageA", List.of( "Intro" ), "c2 text" ) );
        byId.put( c3, chunk( c3, "PageB", List.of( "Details" ), "c3 text" ) );
        final Map< String, Double > cos = Map.of( c1.toString(), 0.50, c2.toString(), 0.70, c3.toString(), 0.60 );

        final List< CandidateSection > out = HybridChunkSectionSource.groupToSections(
            List.of( c1.toString(), c2.toString(), c3.toString() ), byId, cos );

        assertEquals( 2, out.size() );
        assertEquals( "PageA", out.get( 0 ).slug() );
        assertEquals( "c1 text", out.get( 0 ).text() );
        assertEquals( 0.70, out.get( 0 ).denseScore(), 1e-9 );
        assertEquals( "PageB", out.get( 1 ).slug() );
        assertEquals( 0.60, out.get( 1 ).denseScore(), 1e-9 );
    }

    @Test
    void pooledIndexesListTheAnchorFirst() {
        final UUID c1 = UUID.fromString( "00000000-0000-0000-0000-0000000000c1" );
        final UUID c2 = UUID.fromString( "00000000-0000-0000-0000-0000000000c2" );
        final UUID c3 = UUID.fromString( "00000000-0000-0000-0000-0000000000c3" );
        final Map< UUID, MentionableChunk > byId = new LinkedHashMap<>();
        byId.put( A1, new MentionableChunk( A1, "PageA", 4, List.of( "Intro" ), "anchor" ) );
        byId.put( c1, new MentionableChunk( c1, "PageA", 2, List.of( "Intro" ), "earlier" ) );
        byId.put( c2, new MentionableChunk( c2, "PageA", 5, List.of( "Intro" ), "later" ) );
        byId.put( c3, new MentionableChunk( c3, "PageB", 0, List.of( "Details" ), "other" ) );

        final Map< SectionKey, List< Integer > > pooled = HybridChunkSectionSource.pooledIndexes(
            List.of( A1.toString(), c3.toString(), c1.toString(), c2.toString(), A1.toString() ), byId );

        assertEquals( List.of( 4, 2, 5 ), pooled.get( new SectionKey( "PageA", List.of( "Intro" ) ) ),
            "the first-fused chunk leads, then the others in fused order, no repeats" );
        assertEquals( List.of( 0 ), pooled.get( new SectionKey( "PageB", List.of( "Details" ) ) ) );
    }
}
