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
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.search.SearchResult;
import com.wikantik.knowledge.retrieval.PageListEngine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Which of the ranked lexical matches {@link DefaultContextRetrievalService} returns: those passing the filter, capped
 * at {@code maxPages}, and, when the caller asked for dense evidence and the dense pass produced chunks, only pages
 * one of those chunks landed on (the next ranked page takes the slot of a lexical-only match).
 */
final class RetrievedPageSelection {

    private final List< SearchResult > kept = new ArrayList<>();
    private final List< Map< String, Object > > keptMeta = new ArrayList<>();
    private final boolean unfiltered;
    private int matched;
    private double topChunkSimilarity = RetrievalResult.NO_CHUNK_SIMILARITY;

    private RetrievedPageSelection( final boolean unfiltered ) {
        this.unfiltered = unfiltered;
    }

    static RetrievedPageSelection select( final List< SearchResult > ordered,
                                          final Map< String, List< RetrievedChunk > > chunksByPage,
                                          final ContextQuery query,
                                          final PageListEngine pageListEngine ) {
        final PageListFilter f = query.filter();
        final RetrievedPageSelection sel = new RetrievedPageSelection( f == null || f.isUnfiltered() );
        final boolean skipChunkless = query.requireDenseEvidence()
                && chunksByPage.values().stream().anyMatch( c -> !c.isEmpty() );
        for ( final SearchResult sr : ordered ) {
            final Page page = sr.getPage();
            if ( page == null ) continue;
            final Map< String, Object > meta = pageListEngine.metadataFor( page );
            if ( f != null && !pageListEngine.matchesFilter( page, meta, f ) ) continue;
            sel.matched++;
            if ( sel.kept.size() >= query.maxPages() ) {
                if ( sel.unfiltered ) break;   // unfiltered: the total is the lexical count, no need to scan the rest
                continue;
            }
            final List< RetrievedChunk > chunks = chunksByPage.getOrDefault( page.getName(), List.of() );
            if ( skipChunkless && chunks.isEmpty() ) continue;
            sel.kept.add( sr );
            sel.keptMeta.add( meta );
            for ( final RetrievedChunk chunk : chunks ) {
                sel.topChunkSimilarity = Math.max( sel.topChunkSimilarity, chunk.chunkScore() );
            }
        }
        return sel;
    }

    List< SearchResult > kept() { return kept; }

    List< Map< String, Object > > keptMeta() { return keptMeta; }

    /** With a filter, the lexical matches that pass it (before the cap); unfiltered, the lexical match count. */
    int totalMatched( final int lexicalCount ) { return unfiltered ? lexicalCount : matched; }

    /** The best contributing-chunk similarity over the kept pages, or {@link RetrievalResult#NO_CHUNK_SIMILARITY}. */
    double topChunkSimilarity() { return topChunkSimilarity; }
}
