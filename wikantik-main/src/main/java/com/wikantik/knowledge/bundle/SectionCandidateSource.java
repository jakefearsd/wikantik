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

import java.util.List;
import java.util.function.Predicate;

/**
 * Supplies the candidate sections for a context bundle, before rerank → dedup →
 * cite → top-N. Two implementations: {@link RetrievalSectionSource} (the original
 * page-gated hybrid path) and {@link DenseChunkSectionSource} (global dense-chunk
 * retrieval — the 2026-06-14 measurement showed it beats the page-gated path,
 * recall@12 0.735 vs 0.685, because the page pre-select discards retrievable
 * sections).
 */
@FunctionalInterface
public interface SectionCandidateSource {

    /** Candidate sections for the query (best-first) plus the top dense cosine. */
    SectionCandidates candidates( String query );

    /**
     * Candidates restricted to pages {@code pageFilter} accepts ({@code null} accepts every page, and is exactly
     * {@link #candidates(String)}). This default post-filters the unrestricted answer; a source that can apply the
     * filter before it ranks and truncates overrides it.
     */
    default SectionCandidates candidates( final String query, final Predicate< String > pageFilter ) {
        final SectionCandidates all = candidates( query );
        return pageFilter == null ? all : all.restrictedTo( pageFilter );
    }

    /**
     * The stored chunks of one section in chunk order, for whole-section expansion. A source that holds no chunk
     * store answers an empty list, which leaves every section as retrieved.
     */
    default List< MentionableChunk > sectionChunks( final String slug, final List< String > headingPath ) {
        return List.of();
    }
}
