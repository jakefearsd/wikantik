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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SectionExpansionTest {

    private static final List< String > PATH = List.of( "T", "A" );

    private static MentionableChunk chunk( final int index, final String text ) {
        return new MentionableChunk( UUID.randomUUID(), "Page", index, PATH, text );
    }

    private static CandidateSection candidate( final String text ) {
        return new CandidateSection( "Page", PATH, text, 0.9 );
    }

    /** Chunks 0..n-1 whose texts are {@code size} chars each, distinct per index. */
    private static List< MentionableChunk > chunks( final int n, final int size ) {
        final List< MentionableChunk > out = new ArrayList<>();
        for ( int i = 0; i < n; i++ ) {
            out.add( chunk( i, "c" + i + "-" + "x".repeat( size - 3 ) ) );
        }
        return out;
    }

    /** Served text that is not known to be the whole section. */
    private static SectionExpansion.Served part( final String text ) {
        return new SectionExpansion.Served( text, false );
    }

    private static String textOf( final List< MentionableChunk > stored, final int index ) {
        return stored.get( index ).text();
    }

    @Test
    void disabledReturnsCandidateText() {
        final List< MentionableChunk > stored = List.of( chunk( 0, "first half" ), chunk( 1, "second half" ) );
        assertEquals( "first half", SectionExpansion.disabled().expand( candidate( "first half" ), List.of( 0 ), stored ).text(),
            "off keeps the matched chunk although the stored section is small and the anchor is current" );
        assertEquals( "first half", new SectionExpansion( false, 400 ).expand( candidate( "first half" ), List.of( 0 ), stored ).text() );
    }

    @Test
    void smallSectionBecomesWhole() {
        final List< MentionableChunk > stored = List.of( chunk( 0, "a".repeat( 466 ) ), chunk( 1, "b".repeat( 466 ) ),
            chunk( 2, "c".repeat( 466 ) ) );
        final String whole = String.join( "\n\n", stored.stream().map( MentionableChunk::text ).toList() );
        assertEquals( 1402, whole.length() );
        final SectionExpansion.Served got = new SectionExpansion( true, 400 ).expand( candidate( textOf( stored, 1 ) ), List.of( 1 ), stored );
        assertEquals( new SectionExpansion.Served( whole, true ), got );
    }

    @Test
    void budgetIsInclusive() {
        final List< MentionableChunk > exact = List.of( chunk( 0, "a".repeat( 799 ) ), chunk( 1, "b".repeat( 799 ) ) );
        final String wholeExact = exact.get( 0 ).text() + "\n\n" + exact.get( 1 ).text();
        assertEquals( 1600, wholeExact.length() );
        final SectionExpansion expansion = new SectionExpansion( true, 400 );
        assertEquals( new SectionExpansion.Served( wholeExact, true ),
            expansion.expand( candidate( exact.get( 0 ).text() ), List.of( 0 ), exact ) );

        final List< MentionableChunk > over = List.of( chunk( 0, "a".repeat( 799 ) ), chunk( 1, "b".repeat( 800 ) ) );
        assertEquals( 1601, ( over.get( 0 ).text() + "\n\n" + over.get( 1 ).text() ).length() );
        assertEquals( part( over.get( 0 ).text() ), expansion.expand( candidate( over.get( 0 ).text() ), List.of( 0 ), over ),
            "over budget with no pooled neighbour keeps the candidate text" );
    }

    @Test
    void largeSectionMergesOnlyAdjacentPooledChunks() {
        final List< MentionableChunk > stored = chunks( 6, 596 );
        final SectionExpansion.Served got = new SectionExpansion( true, 400 )
            .expand( candidate( textOf( stored, 2 ) ), List.of( 2, 3, 5 ), stored );
        assertEquals( part( textOf( stored, 2 ) + "\n\n" + textOf( stored, 3 ) ), got );
    }

    @Test
    void anchorWithoutPooledNeighbourKeepsCandidateText() {
        final List< MentionableChunk > stored = chunks( 6, 596 );
        assertEquals( part( textOf( stored, 2 ) ),
            new SectionExpansion( true, 400 ).expand( candidate( textOf( stored, 2 ) ), List.of( 2, 4 ), stored ) );
    }

    @Test
    void staleAnchorKeepsCandidateText() {
        final List< MentionableChunk > stored = List.of( chunk( 0, "new zero" ), chunk( 1, "new one" ) );
        final SectionExpansion expansion = new SectionExpansion( true, 400 );
        assertEquals( part( "old text" ), expansion.expand( candidate( "old text" ), List.of( 7 ), stored ),
            "anchor index no longer stored" );
        assertEquals( part( "old text" ), expansion.expand( candidate( "old text" ), List.of( 1 ), stored ),
            "anchor stored text differs from the candidate's" );
    }

    @Test
    void noStoredChunksKeepsCandidateText() {
        assertEquals( part( "cand" ), new SectionExpansion( true, 400 ).expand( candidate( "cand" ), List.of( 0 ), List.of() ) );
    }

    @Test
    void sectionIsTheContiguousBlockAroundTheAnchorNotEveryChunkOfThePath() {
        final List< MentionableChunk > stored = List.of( chunk( 2, "two" ), chunk( 3, "three" ),
            chunk( 9, "nine" ), chunk( 10, "ten" ) );
        assertEquals( new SectionExpansion.Served( "two\n\nthree", true ),
            new SectionExpansion( true, 400 ).expand( candidate( "two" ), List.of( 2 ), stored ) );
    }

    @Test
    void wideningALargeSectionStaysWithinTheBudget() {
        final List< MentionableChunk > stored = chunks( 6, 596 );
        final SectionExpansion.Served got = new SectionExpansion( true, 400 )
            .expand( candidate( textOf( stored, 2 ) ), List.of( 2, 0, 1, 3, 4, 5 ), stored );
        assertEquals( part( textOf( stored, 2 ) + "\n\n" + textOf( stored, 3 ) ), got,
            "every chunk matched, but only two fit 400 tokens; the text after the match goes first" );
    }

    @Test
    void aMatchThatAloneExceedsTheBudgetIsServedAsItIs() {
        final List< MentionableChunk > stored = chunks( 2, 2000 );
        assertEquals( part( textOf( stored, 1 ) ), new SectionExpansion( true, 400 )
            .expand( candidate( textOf( stored, 1 ) ), List.of( 1, 0 ), stored ) );
        assertEquals( new SectionExpansion.Served( textOf( stored, 0 ), true ), new SectionExpansion( true, 400 )
            .expand( candidate( textOf( stored, 0 ) ), List.of( 0 ), stored.subList( 0, 1 ) ),
            "a section stored as one chunk is whole however long it is" );
    }
}
