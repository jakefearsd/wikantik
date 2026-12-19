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

import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.search.SearchResult;
import com.wikantik.search.LuceneSearchProvider;
import com.wikantik.search.hybrid.HybridConfig;
import com.wikantik.util.TextUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * How many lexical matches {@link DefaultContextRetrievalService} needs for a query: a window at the head of the
 * list when the page it returns is decided there, the whole list otherwise.
 */
final class LexicalWindow {

    /** The RRF depth of the lexical list ({@code wikantik.search.hybrid.rrf.truncate}): ranks past it only fill the tail. */
    private final int rrfTruncate;
    /** The dense chunk fan-out ({@code wikantik.search.hybrid.dense.chunk-top}): bounds how many chunks the first scan yields. */
    private final int denseChunkTop;

    LexicalWindow( final int rrfTruncate, final int denseChunkTop ) {
        this.rrfTruncate = rrfTruncate;
        this.denseChunkTop = denseChunkTop;
    }

    static LexicalWindow fromProperties( final Properties props ) {
        return props == null
            ? new LexicalWindow( HybridConfig.DEFAULT_RRF_TRUNCATE, HybridConfig.DEFAULT_DENSE_CHUNK_TOP )
            : new LexicalWindow(
                TextUtil.getIntegerProperty( props, HybridConfig.PROP_RRF_TRUNCATE, HybridConfig.DEFAULT_RRF_TRUNCATE ),
                TextUtil.getIntegerProperty( props, HybridConfig.PROP_DENSE_CHUNK_TOP, HybridConfig.DEFAULT_DENSE_CHUNK_TOP ) );
    }

    /**
     * How many lexical matches the page needs, or {@link Bm25Search#UNBOUNDED} when it needs them all. A query that
     * filters on metadata, or that drops pages without dense evidence, scans the whole lexical list. Otherwise the
     * page is the first {@code maxPages} of the fused order, which reads the lexical list only to RRF depth and
     * then as a tail, so that depth plus {@code maxPages} is enough; and the window is kept past the point where the
     * contributing-chunk assembler would reuse the first dense scan (it does so only for a short list, sized
     * {@code chunk-top / chunksPerPage}), so a full window leads to the same choice as the full list would.
     */
    int sizeFor( final ContextQuery query ) {
        // rrf.truncate <= 0 makes the fuser count every lexical rank, so the whole list decides the order.
        if ( !query.filter().isUnfiltered() || query.requireDenseEvidence() || rrfTruncate <= 0 ) {
            return Bm25Search.UNBOUNDED;
        }
        final long reuseCeiling = ( long ) denseChunkTop / query.chunksPerPage() + 1;
        final long window = Math.max( ( long ) rrfTruncate + query.maxPages(), reuseCeiling );
        return ( int ) Math.min( window, LuceneSearchProvider.MAX_SEARCH_HITS );
    }

    /**
     * The pages in the shown slice that the dense pass added from outside the lexical list. With a cut list some of
     * them may match the query below the cut; the lexical score and rank of those are looked up by name
     * ({@link #withLexicalResults}). The order never needs the lookup: RRF reads only the first {@code rrf.truncate}
     * lexical ranks, and the window is deeper than that.
     */
    static List< String > denseOnlyNames( final List< SearchResult > ordered, final ContextQuery query ) {
        final int shown = Math.min( ordered.size(), query.maxPages() );
        final List< String > names = new ArrayList<>();
        for ( int i = 0; i < shown; i++ ) {
            final SearchResult sr = ordered.get( i );
            if ( HybridReranker.isDenseOnly( sr ) && sr.getPage() != null ) {
                names.add( sr.getPage().getName() );
            }
        }
        return names;
    }

    /** {@code ordered} with each dense-only result in the shown slice replaced by its lexical result, when it has one. */
    static List< SearchResult > withLexicalResults( final List< SearchResult > ordered, final ContextQuery query,
                                                    final Map< String, SearchResult > lexical ) {
        final List< SearchResult > out = new ArrayList<>( ordered );
        final int shown = Math.min( out.size(), query.maxPages() );
        for ( int i = 0; i < shown; i++ ) {
            final SearchResult sr = out.get( i );
            if ( HybridReranker.isDenseOnly( sr ) && sr.getPage() != null ) {
                final SearchResult found = lexical.get( sr.getPage().getName() );
                if ( found != null ) {
                    out.set( i, found );
                }
            }
        }
        return out;
    }

}
