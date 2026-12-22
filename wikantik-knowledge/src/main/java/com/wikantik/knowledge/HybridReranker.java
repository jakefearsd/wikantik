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

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.search.SearchResult;
import com.wikantik.search.hybrid.HybridSearchService;
import com.wikantik.search.hybrid.ScoredChunk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The hybrid (BM25 + dense) rerank step of retrieval, split out of {@link DefaultContextRetrievalService}.
 * Invariant: fail-closed to BM25 -- with no hybrid service, or one that is disabled, the BM25 order is returned unchanged.
 */
final class HybridReranker {

    private final HybridSearchService hybridSearch;
    private final PageManager pageManager;

    HybridReranker( final HybridSearchService hybridSearch, final PageManager pageManager ) {
        this.hybridSearch = hybridSearch;
        this.pageManager = pageManager;
    }

    /**
     * Holds the rerank-pipeline outputs that {@code retrieve} needs: the
     * reordered {@link SearchResult} list plus the raw dense chunks the
     * hybrid pass produced (so the contributing-chunk fetch can reuse
     * them and skip its second full-corpus scan).
     */
    record Result(
        List< SearchResult > ordered,
        Optional< List< ScoredChunk > > reusableChunks
    ) {}

    /**
     * Fuses the lexical order with the dense one. Pages the dense pass added that the lexical list lacked are wrapped
     * as dense-only results (see {@link #isDenseOnly}); a fused name that no longer resolves to a page is dropped.
     *
     * @param bm25 the lexical matches in rank order; may be null
     */
    Result rerank( final String query, final Collection< SearchResult > bm25 ) {
        final List< SearchResult > asList = new ArrayList<>( bm25 == null ? List.of() : bm25 );
        if ( hybridSearch == null || !hybridSearch.isEnabled() ) {
            return new Result( asList, Optional.empty() );
        }
        final List< String > names = new ArrayList<>();
        final Map< String, SearchResult > byName = new LinkedHashMap<>();
        for ( final SearchResult sr : asList ) {
            if ( sr.getPage() == null ) continue;
            names.add( sr.getPage().getName() );
            byName.putIfAbsent( sr.getPage().getName(), sr );
        }
        final com.wikantik.search.hybrid.RerankOutcome rerankOut =
            hybridSearch.rerankWithChunks( query, names );
        final List< String > fused = rerankOut.fusedPageNames();
        if ( fused.equals( names ) ) {
            return new Result( asList, rerankOut.denseChunks() );
        }
        final List< SearchResult > out = new ArrayList<>( fused.size() );
        for ( final String name : fused ) {
            final SearchResult existing = byName.get( name );
            if ( existing != null ) { out.add( existing ); continue; }
            // Metadata-free: the page is wrapped in DenseOnlySearchResult, which exposes only
            // getPage()/getScore()/getContexts(), and consumers read getPage().getName().
            // 2.9% of the refreshMetadata cost in the 2026-09-25 JFR.
            final Page p = pageManager.getPageWithoutMetadata(
                name, com.wikantik.api.providers.PageProvider.LATEST_VERSION );
            if ( p == null ) continue;
            out.add( new DenseOnlySearchResult( p ) );
        }
        return new Result( out, rerankOut.denseChunks() );
    }

    /** True for a result the dense pass added that the lexical list did not contain (no lexical score, no snippets). */
    static boolean isDenseOnly( final SearchResult result ) {
        return result instanceof DenseOnlySearchResult;
    }

    /** Mirrors the DenseOnlySearchResult in SearchResource. */
    private static final class DenseOnlySearchResult implements SearchResult {
        private final Page page;
        DenseOnlySearchResult( final Page p ) { this.page = p; }
        @Override public Page getPage() { return page; }
        @Override public int getScore() { return 0; }
        @Override public String[] getContexts() { return new String[ 0 ]; }
    }
}
