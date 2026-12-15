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

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Candidate sections for a query plus the true top dense cosine (for the coverage signal).
 *  topSimilarity is -1.0 when no dense similarity is available (e.g. embedder down,
 *  or the page-gated path which has no per-section cosine).
 *
 *  <p>{@code denseCosineScale} is true iff every {@link CandidateSection#denseScore()} in
 *  {@code sections} is on the same cosine scale as {@code topSimilarity} — i.e. a real dense
 *  cosine, not a rank proxy. This matters because {@link KneeCutoff} compares denseScore
 *  against {@code topSimilarity * retainRatio}; that comparison is only meaningful when both
 *  sides are cosines. The pure {@link DenseChunkSectionSource} path sets this true. The default
 *  {@link HybridChunkSectionSource} path also sets this true (denseScore = the maximum real dense
 *  cosine over the section's fused chunks, 0.0 if BM25-only; the section text is the first-fused chunk's). {@link RetrievalSectionSource} leaves it false
 *  via the 2-arg {@link #of} — the safe default so the knee no-ops rather than truncating on a
 *  scale it can't compare.</p>
 *
 *  <p>{@code pooledChunkIndexes} says, per section, which of its chunks the source retrieved: the chunk indexes,
 *  the one whose text the section carries first, then the others in score order. Empty for a source that does
 *  not know (whole-section expansion then leaves the section alone).</p> */
record SectionCandidates( List< CandidateSection > sections, double topSimilarity, boolean denseCosineScale,
                          Map< SectionKey, List< Integer > > pooledChunkIndexes ) {
    SectionCandidates {
        sections = sections == null ? List.of() : List.copyOf( sections );
        pooledChunkIndexes = pooledChunkIndexes == null ? Map.of() : Map.copyOf( pooledChunkIndexes );
    }

    SectionCandidates( final List< CandidateSection > sections, final double topSimilarity,
                       final boolean denseCosineScale ) {
        this( sections, topSimilarity, denseCosineScale, Map.of() );
    }

    /** 2-arg overload — safe default: {@code denseCosineScale = false}, so the knee no-ops
     *  unless a source explicitly opts in via the 3-arg {@link #of}. */
    static SectionCandidates of( final List< CandidateSection > sections, final double topSimilarity ) {
        return new SectionCandidates( sections, topSimilarity, false );
    }

    static SectionCandidates of( final List< CandidateSection > sections, final double topSimilarity,
                                 final boolean denseCosineScale ) {
        return new SectionCandidates( sections, topSimilarity, denseCosineScale );
    }

    static SectionCandidates of( final List< CandidateSection > sections, final double topSimilarity,
                                 final boolean denseCosineScale, final Map< SectionKey, List< Integer > > pooled ) {
        return new SectionCandidates( sections, topSimilarity, denseCosineScale, pooled );
    }

    /** The sections whose page {@code pageFilter} accepts; similarity, scale and the pooled entries of kept sections carry over.
     *  The similarity stays the unfiltered one, so a source whose similarity is a cosine over its candidates must
     *  override filtering itself to report the in-scope cosine. */
    SectionCandidates restrictedTo( final Predicate< String > pageFilter ) {
        final List< CandidateSection > kept = sections.stream().filter( s -> pageFilter.test( s.slug() ) ).toList();
        final Map< SectionKey, List< Integer > > pooled = new java.util.LinkedHashMap<>();
        pooledChunkIndexes.forEach( ( key, indexes ) -> {
            if ( pageFilter.test( key.slug() ) ) pooled.put( key, indexes );
        } );
        return new SectionCandidates( kept, topSimilarity, denseCosineScale, pooled );
    }

    /** The retrieved chunk indexes of a section, anchor first; empty when the source did not record them. */
    List< Integer > pooled( final SectionKey key ) {
        return pooledChunkIndexes.getOrDefault( key, List.of() );
    }
}
