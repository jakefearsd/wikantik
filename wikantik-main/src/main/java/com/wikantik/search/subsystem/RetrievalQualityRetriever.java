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
package com.wikantik.search.subsystem;

import com.wikantik.WikiContext;
import com.wikantik.WikiEngine;
import com.wikantik.api.core.Page;
import com.wikantik.api.eval.RetrievalMode;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.search.SearchResult;
import com.wikantik.knowledge.eval.DefaultRetrievalQualityRunner;
import com.wikantik.search.SearchManager;
import com.wikantik.search.hybrid.HybridSearchService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Builds the {@link DefaultRetrievalQualityRunner.Retriever} that runs one evaluation query through a
 * retrieval mode against the live search stack. Split out of {@link SearchWiringHelper} so that class stays
 * a wiring list rather than a God Class. Logs under {@code SearchWiringHelper}'s category so existing log
 * routing and assertions keep matching.
 */
final class RetrievalQualityRetriever {

    private static final Logger LOG = LogManager.getLogger( SearchWiringHelper.class );

    private RetrievalQualityRetriever() {}

    /**
     * Bridges the live search stack to the
     * {@link DefaultRetrievalQualityRunner.Retriever} functional interface.
     *
     * <p>All three service parameters may be {@code null} when the corresponding
     * feature is disabled; the lambda degrades gracefully (falls back to BM25
     * or returns an empty list).</p>
     */
    // Package-private (not private) purely so the branch-heavy retriever lambda can be unit
    // tested directly, without standing up the DAO/DefaultRetrievalQualityRunner.runNow()
    // machinery just to invoke it. No behavior change.
    static DefaultRetrievalQualityRunner.Retriever build(
            final WikiEngine engine,
            final SearchManager searchManager,
            final PageManager pageManager,
            final HybridSearchService hybridSearch ) {
        return ( mode, query ) -> {
            if ( searchManager == null ) return List.of();
            final com.wikantik.api.core.Context ctx = evaluationContext( engine, pageManager );
            if ( ctx == null ) return List.of();
            final List< String > bm25Names = bm25PageNames( searchManager, ctx, query );
            if ( bm25Names == null ) return List.of();
            return rankForMode( mode, query, bm25Names, hybridSearch );
        };
    }

    /**
     * A context rooted at the front page, which {@code findPages} needs to run. Null (after a WARN when it
     * could not be built) tells the caller to abort the query with an empty list.
     */
    private static com.wikantik.api.core.Context evaluationContext( final WikiEngine engine,
                                                                    final PageManager pageManager ) {
        try {
            final Page front = pageManager == null ? null : pageManager.getPage( engine.getFrontPage() );
            return front == null ? null : new WikiContext( engine, front );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not build evaluation Context; aborting query: {}", e.getMessage() );
            return null;
        }
    }

    /** BM25 page names for {@code query}; null (after a WARN) when {@code findPages} failed. */
    private static List< String > bm25PageNames( final SearchManager searchManager,
                                                 final com.wikantik.api.core.Context ctx, final String query ) {
        try {
            final Collection< SearchResult > raw = searchManager.findPages( query, ctx );
            final List< String > names = new ArrayList<>( raw.size() );
            for ( final SearchResult sr : raw ) {
                if ( sr.getPage() != null ) names.add( sr.getPage().getName() );
            }
            return names;
        } catch ( final Exception e ) {
            LOG.warn( "BM25 findPages failed for '{}': {}", query, e.getMessage(), e );
            return null;
        }
    }

    /**
     * Ranks {@code bm25Names} for {@code mode}. Hybrid reranks with chunks when the service exists and
     * otherwise stays BM25. The retired graph modes keep their enum constants so historical
     * {@code retrieval_runs.mode} rows still parse, and a fresh run degrades to plain HYBRID.
     */
    private static List< String > rankForMode( final RetrievalMode mode, final String query,
                                               final List< String > bm25Names,
                                               final HybridSearchService hybridSearch ) {
        switch ( mode ) {
            case BM25:
                return bm25Names;
            case HYBRID:
                return hybridSearch == null ? bm25Names
                    : hybridSearch.rerankWithChunks( query, bm25Names ).fusedPageNames();
            case HYBRID_GRAPH:
            case HYBRID_GRAPH_WEIGHTED:
                // Retired modes: the KG page-level graph rerank was deleted after the
                // Phase-4 Track-A ceiling spike measured zero lift even with a
                // Claude-quality KG (eval/kg-spike/A1-findings.md). The enum constants
                // survive so historical retrieval_runs.mode rows still parse; a fresh
                // run degrades to plain HYBRID rather than silently measuring BM25.
                LOG.warn( "Retrieval mode {} is retired (graph rerank removed); running HYBRID instead",
                    mode );
                return hybridSearch == null ? bm25Names
                    : hybridSearch.rerankWithChunks( query, bm25Names ).fusedPageNames();
            default:
                return bm25Names;
        }
    }
}
