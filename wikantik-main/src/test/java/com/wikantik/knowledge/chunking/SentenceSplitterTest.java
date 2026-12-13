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
package com.wikantik.knowledge.chunking;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SentenceSplitterTest {

    @Test
    void overLongSingleSentenceFallsBackToWhitespaceSplit() {
        // No sentence boundary: one 10-word sentence of 4-char words; budget 5 tokens = 20 chars = 4 words.
        final String text = "word word word word word word word word word word";
        final List< String > chunks = SentenceSplitter.split( text, 5 );
        assertEquals( List.of( "word word word word ", "word word word word ", "word word " ), chunks );
    }

    @Test
    void whitespaceFallbackCollapsesRunsOfWhitespace() {
        final List< String > chunks = SentenceSplitter.split( "aaaa  bbbb\n\tcccc dddd eeee", 2 );
        // 2 tokens = 8 chars: each "xxxx " (5 chars = 2 tokens) fills a chunk on its own.
        assertEquals( List.of( "aaaa ", "bbbb ", "cccc ", "dddd ", "eeee " ), chunks );
    }

    @Test
    void whitespaceFallbackContinuesIntoTheChunkAlreadyOpen() {
        final String longSentence = "word word word word word word";
        final List< String > chunks = SentenceSplitter.split( "Hi there. " + longSentence + ". Bye.", 5 );
        // Every chunk respects the budget (a trailing space may add one char to a full chunk).
        for ( final String c : chunks ) {
            assertTrue( c.trim().length() <= 20, "chunk over budget: [" + c + "]" );
        }
        // Pinned current behaviour: the fallback keeps filling the open chunk holding the preceding short sentence.
        assertEquals( "Hi there. word word ", chunks.get( 0 ) );
    }

    @Test
    void sentencesWithinBudgetAreGroupedWithoutWhitespaceSplit() {
        final List< String > chunks = SentenceSplitter.split( "One. Two. Three.", 100 );
        assertEquals( List.of( "One. Two. Three. " ), chunks );
    }
}
