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
import com.wikantik.util.TokenEstimator;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Whole-section expansion (R13): the text a bundle serves for a section is the section's stored chunks joined,
 * not the one chunk that matched. A section that fits {@code maxTokens} is served whole; a larger one is widened
 * only across adjacent chunks that were themselves retrieved. Anything that cannot be trusted (expansion off, no
 * stored chunks, the anchor chunk re-chunked since retrieval) keeps the candidate's own text.
 *
 * @param enabled   whether expansion is on
 * @param maxTokens inclusive budget, {@link TokenEstimator} tokens, for serving the whole section
 */
record SectionExpansion( boolean enabled, int maxTokens ) {

    static SectionExpansion disabled() {
        return new SectionExpansion( false, BundleServiceWiring.EXPAND_MAX_TOKENS );
    }

    /**
     * @param cs     the candidate section as retrieved
     * @param pooled chunk indexes of the section that were retrieved, anchor (the chunk {@code cs} carries) first
     * @param stored the section's stored chunks in chunk order
     */
    String expand( final CandidateSection cs, final List< Integer > pooled, final List< MentionableChunk > stored ) {
        if ( !enabled || pooled.isEmpty() || stored.isEmpty() ) {
            return cs.text();
        }
        final Optional< MentionableChunk > anchor = chunkAt( stored, pooled.get( 0 ) );
        if ( anchor.isEmpty() || !anchor.get().text().equals( cs.text() ) ) {
            return cs.text();
        }
        final List< MentionableChunk > block = contiguousBlock( stored, pooled.get( 0 ) );
        final String whole = SectionTextMerger.join( block.stream().map( MentionableChunk::text ).toList() );
        if ( TokenEstimator.estimate( whole ) <= maxTokens ) {
            return whole;
        }
        final List< String > run = adjacentRun( block, pooled );
        return run.size() >= 2 ? SectionTextMerger.join( run ) : cs.text();
    }

    /** The stored chunks whose indexes run unbroken through the anchor: a page may hold two sections with one path. */
    private static List< MentionableChunk > contiguousBlock( final List< MentionableChunk > stored, final int anchor ) {
        int first = anchor;
        while ( chunkAt( stored, first - 1 ).isPresent() ) {
            first--;
        }
        int last = anchor;
        while ( chunkAt( stored, last + 1 ).isPresent() ) {
            last++;
        }
        final int from = first;
        final int to = last;
        return stored.stream().filter( c -> c.chunkIndex() >= from && c.chunkIndex() <= to ).toList();
    }

    private static Optional< MentionableChunk > chunkAt( final List< MentionableChunk > stored, final int index ) {
        return stored.stream().filter( c -> c.chunkIndex() == index ).findFirst();
    }

    /** Texts of the consecutive stored chunks around the anchor whose indexes are all pooled, in order. */
    private static List< String > adjacentRun( final List< MentionableChunk > stored, final List< Integer > pooled ) {
        final Set< Integer > pool = new HashSet<>( pooled );
        final int anchor = pooled.get( 0 );
        int first = anchor;
        while ( pool.contains( first - 1 ) && chunkAt( stored, first - 1 ).isPresent() ) {
            first--;
        }
        int last = anchor;
        while ( pool.contains( last + 1 ) && chunkAt( stored, last + 1 ).isPresent() ) {
            last++;
        }
        final int from = first;
        final int to = last;
        return stored.stream().filter( c -> c.chunkIndex() >= from && c.chunkIndex() <= to )
            .map( MentionableChunk::text ).toList();
    }
}
