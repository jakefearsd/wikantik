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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.core.Context;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.knowledge.RetrievedPage;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * MCP tool: run the retrieval pipeline (BM25 + dense hybrid) for a natural-language
 * query. Returns pages with their top contributing chunks and a small list of
 * embedding-similar neighbour pages (view-gated like the pages themselves).
 */
public class RetrieveContextTool extends AbstractMcpTool {

    private static final Logger LOG = LogManager.getLogger( RetrieveContextTool.class );
    public static final String TOOL_NAME = "retrieve_context";

    private final ContextRetrievalService service;
    private final PageViewGate viewGate;
    private final double strongSimilarity;
    private final double partialSimilarity;
    private final Supplier< Context > searchContext;
    private final Approvals approvals;

    public RetrieveContextTool( final ContextRetrievalService service ) {
        this( service, PageViewGate.ALLOW_ALL );
    }

    public RetrieveContextTool( final ContextRetrievalService service, final PageViewGate viewGate ) {
        this( service, viewGate, BundleCoverage.DEFAULT_STRONG_SIMILARITY, BundleCoverage.DEFAULT_PARTIAL_SIMILARITY );
    }

    public RetrieveContextTool( final ContextRetrievalService service, final PageViewGate viewGate,
                                final double strongSimilarity, final double partialSimilarity ) {
        this( service, viewGate, strongSimilarity, partialSimilarity, () -> null );
    }

    /**
     * @param searchContext the context whose session the keyword search filters by, so a page the gate would let
     *                      through is not dropped before the gate sees it; a null context searches as a guest
     */
    public RetrieveContextTool( final ContextRetrievalService service, final PageViewGate viewGate,
                                final double strongSimilarity, final double partialSimilarity,
                                final Supplier< Context > searchContext ) {
        this( service, viewGate, strongSimilarity, partialSimilarity, searchContext, Approvals.NONE );
    }

    RetrieveContextTool( final ContextRetrievalService service, final PageViewGate viewGate,
                         final double strongSimilarity, final double partialSimilarity,
                         final Supplier< Context > searchContext, final Approvals approvals ) {
        this.approvals = approvals;
        this.searchContext = searchContext;
        this.service = service;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
        this.strongSimilarity = strongSimilarity;
        this.partialSimilarity = partialSimilarity;
    }

    /** Coverage band from the best contributing-chunk similarity; mirrors the bundle calculator's thresholds. */
    static String confidence( final double top, final int pages, final double strong, final double partial ) {
        if ( top < 0 ) return "unknown";
        if ( pages == 0 || top < partial ) return "weak";
        if ( top >= strong ) return "strong";
        return "partial";
    }

    private static double round3( final double v ) {
        return Math.round( v * 1000.0 ) / 1000.0;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "query", Map.of(
            "type", "string",
            "description", "Natural-language query for BM25 + dense retrieval.",
            "examples", List.of( "how does hybrid retrieval handle embedding service outages" )
        ) );
        properties.put( "maxPages", Map.of(
            "type", "integer",
            "description", "Max pages to return (default 5, max 20).",
            "examples", List.of( 5 )
        ) );
        properties.put( "chunksPerPage", Map.of(
            "type", "integer",
            "description", "Top contributing chunks per page (default 3, max 5).",
            "examples", List.of( 3 )
        ) );
        properties.put( "filters", Map.of(
            "type", "object",
            "description", "Optional pre-filter — cluster, tags, type, author (display name), modifiedAfter (ISO-8601).",
            "examples", List.of( Map.of(
                    "cluster", "retrieval",
                    "tags", List.of( "agents" ),
                    "modifiedAfter", "2026-01-01T00:00:00Z"
            ) )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "query", "how does hybrid retrieval handle embedding service outages",
                "pages", List.of( Map.of(
                        "name", "HybridRetrieval",
                        "url", "https://wiki.example.com/HybridRetrieval",
                        "score", 1.0,
                        "summary", "BM25 + dense hybrid with fail-closed BM25 fallback.",
                        "cluster", "retrieval",
                        "tags", List.of( "retrieval", "search" ),
                        "contributingChunks", List.of( Map.of(
                                "headingPath", List.of( "HybridRetrieval", "Failure modes" ),
                                "text", "When the embedding service is unreachable, hybrid degrades to BM25...",
                                "chunkScore", 0.92
                        ) ),
                        "relatedPages", List.of( Map.of(
                                "name", "HandlingEmbeddingServiceOutages",
                                "reason", "similar content (0.83)"
                        ) ),
                        "author", "Jake Fear",
                        "lastModified", "2026-04-25T14:30:00Z"
                ) ),
                "coverage", Map.of( "pageCount", 1, "topSimilarity", 0.92, "confidence", "strong" )
        ) ) );

        return McpSchema.Tool.builder()
            .name( TOOL_NAME )
            .description( "Discover which wiki pages/sections are relevant to a query. Returns {query, pages: [{name, url, " +
                "score, summary, cluster, tags, contributingChunks, relatedPages, author, lastModified}], " +
                "coverage: {pageCount, topSimilarity, confidence}}. A page with a design approval also carries approval " +
                "{state, version, at} before its chunks (by, item and url for a key with mcp_agent); changed_since_approval " +
                "or changed_since_built means the text is not the approved one (changed: the requirement ids that differ). score is a rank score (1/rank), comparable only within one response. " +
                "Above about 45,000 characters the answer carries truncated: true and the lower-ranked pages' chunks have no text. " +
                "To COMPOSE AN ANSWER, prefer assemble_bundle (cited section text). One call usually suffices — raise " +
                "maxPages/chunksPerPage rather than re-querying with reworded queries. Unknown filter keys are refused, and filters.tags must be an array of strings. Ground any claim only in the " +
                "returned chunk text; do not add specifics that are not present." )
            .inputSchema( new McpSchema.JsonSchema(
                "object", properties, List.of( "query" ), null, null, null ) )
            .outputSchema( outputSchema )
            .annotations( READ_ONLY_ANNOTATIONS )
            .build();
    }

    private static final String TRUNCATED_HINT = "The answer was too large: the contributingChunks of the lower-ranked pages have no "
            + "text, only the headingPath. Read such a section with read_pages(slugs, heading), or ask for fewer pages.";

    private static final java.util.Set< String > FILTER_KEYS = java.util.Set.of(
            "cluster", "tags", "type", "author", "modifiedAfter", "modifiedBefore" );

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        try {
            final String query = McpToolUtils.getString( arguments, "query" );
            final int maxPages = McpToolUtils.getInt( arguments, "maxPages", 5 );
            final int chunksPerPage = McpToolUtils.getInt( arguments, "chunksPerPage", 3 );
            final PageListFilter filter = parseFilter( arguments );
            RetrievalResult result = retrieve( new ContextQuery( query, maxPages, chunksPerPage, filter, true ) );
            List< RetrievedPage > filtered = viewable( result, maxPages );
            if ( filtered.size() < result.pages().size() && maxPages < ContextQuery.MAX_PAGES_CAP ) {
                // Hidden pages took places in the cut: read further down the ranking to fill them.
                result = retrieve( new ContextQuery( query, ContextQuery.MAX_PAGES_CAP, chunksPerPage, filter, true ) );
                filtered = viewable( result, maxPages );
            }
            // A negative service similarity means the dense pass produced no chunk evidence: coverage is unknown.
            final double top = result.topChunkSimilarity() < 0 ? -1.0
                    : filtered.stream()
                    .flatMap( p -> p.contributingChunks() == null ? java.util.stream.Stream.< RetrievedChunk >empty()
                            : p.contributingChunks().stream() )
                    .mapToDouble( RetrievedChunk::chunkScore )
                    .max().orElse( 0.0 );
            // One read for the whole answer; a page with a design approval says so before its chunks (DPA-21).
            final Map< String, Map< String, Object > > marks = approvals.forRetrieved( filtered );
            final com.google.gson.JsonArray pages = new com.google.gson.JsonArray();
            for ( int i = 0; i < filtered.size(); i++ ) {
                final RetrievedPage p = filtered.get( i );
                final com.google.gson.JsonObject node = KnowledgeMcpUtils.GSON.toJsonTree( p ).getAsJsonObject();
                node.addProperty( "score", round3( 1.0 / ( i + 1 ) ) );
                pages.add( ApprovalJson.before( node, "contributingChunks", marks.get( p.name() ) ) );
            }
            final double shownTop = top < 0 ? -1.0 : round3( top );
            final com.google.gson.JsonObject coverage = new com.google.gson.JsonObject();
            coverage.addProperty( "pageCount", filtered.size() );
            coverage.addProperty( "topSimilarity", shownTop );
            coverage.addProperty( "confidence", confidence( top, filtered.size(), strongSimilarity, partialSimilarity ) );
            final com.google.gson.JsonObject response = new com.google.gson.JsonObject();
            response.addProperty( "query", result.query() );
            response.add( "pages", pages );
            response.add( "coverage", coverage );
            fit( response, pages );
            return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON, response );
        } catch ( final IllegalArgumentException e ) {
            LOG.info( "retrieve_context rejected invalid argument: {}", e.getMessage() );
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, e.getMessage() );
        }
    }

    /**
     * Keeps the answer below {@link AnswerSize#MAX_CHARS}: from the lowest-ranked page up, the chunks lose their text
     * and keep their heading paths, so every page found is still named with the sections that matched.
     */
    private static void fit( final com.google.gson.JsonObject response, final com.google.gson.JsonArray pages ) {
        int over = AnswerSize.of( response ) - AnswerSize.MAX_CHARS;
        if ( over <= 0 ) {
            return;
        }
        response.addProperty( "truncated", true );
        response.addProperty( "hint", TRUNCATED_HINT );
        over = AnswerSize.of( response ) - AnswerSize.MAX_CHARS;
        for ( int i = pages.size() - 1; i >= 0 && over > 0; i-- ) {
            final com.google.gson.JsonObject page = pages.get( i ).getAsJsonObject();
            final int before = AnswerSize.of( page );
            page.getAsJsonArray( "contributingChunks" ).forEach( c -> c.getAsJsonObject().remove( "text" ) );
            over -= before - AnswerSize.of( page );
        }
    }

    private RetrievalResult retrieve( final ContextQuery q ) {
        final Context context = searchContext.get();
        return context == null ? service.retrieve( q ) : service.retrieve( q, context );
    }

    /** View gate: the first {@code max} pages this caller may view, in rank order (see PageViewGate). */
    private List< RetrievedPage > viewable( final RetrievalResult result, final int max ) {
        return result.pages().stream()
                .filter( p -> viewGate.canView( p.name() ) )
                .limit( max )
                .map( this::withViewableRelated )
                .collect( Collectors.toList() );
    }

    /** Drops related pages the guest cannot view, so a restricted page's name never leaks via a visible page. */
    private RetrievedPage withViewableRelated( final RetrievedPage p ) {
        final List< com.wikantik.api.knowledge.RelatedPage > related = p.relatedPages().stream()
                .filter( r -> viewGate.canView( r.name() ) )
                .collect( Collectors.toList() );
        if ( related.size() == p.relatedPages().size() ) return p;
        return new RetrievedPage( p.name(), p.url(), p.score(), p.summary(), p.cluster(), p.tags(),
                p.contributingChunks(), related, p.author(), p.lastModified(), p.derived() );
    }

    @SuppressWarnings( "unchecked" )
    private PageListFilter parseFilter( final Map< String, Object > arguments ) {
        final Object rawFilters = arguments.get( "filters" );
        if ( rawFilters == null ) return null;
        if ( !( rawFilters instanceof Map< ?, ? > ) ) {
            throw new IllegalArgumentException( "filters must be an object" );
        }
        final Map< String, Object > filters = (Map< String, Object >) rawFilters;
        validateFilters( filters );
        return new PageListFilter(
            KnowledgeMcpUtils.asString( filters.get( "cluster" ) ),
            KnowledgeMcpUtils.asStringList( filters.get( "tags" ) ),
            KnowledgeMcpUtils.asString( filters.get( "type" ) ),
            KnowledgeMcpUtils.asString( filters.get( "author" ) ),
            KnowledgeMcpUtils.asInstant( filters.get( "modifiedAfter" ) ),
            KnowledgeMcpUtils.asInstant( filters.get( "modifiedBefore" ) ),
            50, 0 );
    }

    /** Fail closed: a filter that cannot be honoured must never be dropped into an unfiltered search. */
    private static void validateFilters( final Map< String, Object > filters ) {
        for ( final String key : filters.keySet() ) {
            if ( !FILTER_KEYS.contains( key ) ) {
                throw new IllegalArgumentException( "unknown filter '" + key + "'; valid filters: " + FILTER_KEYS );
            }
        }
        for ( final String key : List.of( "cluster", "type", "author", "modifiedAfter", "modifiedBefore" ) ) {
            final Object v = filters.get( key );
            if ( v != null && !( v instanceof String ) ) {
                throw new IllegalArgumentException( "filter '" + key + "' must be a string" );
            }
        }
        final Object tags = filters.get( "tags" );
        if ( tags != null
                && ( !( tags instanceof List< ? > tagList ) || tagList.stream().anyMatch( t -> !( t instanceof String ) ) ) ) {
            throw new IllegalArgumentException( "filter 'tags' must be an array of strings" );
        }
    }
}
