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
package com.wikantik.rest;

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.wikantik.api.spi.Wiki;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST controller for full-text search.
 * <p>
 * Mapped to {@code /api/search}. Handles:
 * <ul>
 *   <li>{@code GET /api/search?q=...&limit=20} - Full-text search</li>
 * </ul>
 * <p>
 * Retrieval logic (BM25, then dense rerank fused by RRF) is delegated to
 * {@link ContextRetrievalService}. The {@code contexts} field in the JSON
 * response carries chunk text with heading-path context rather than Lucene
 * highlight fragments.
 *
 * <p>Access: public; results are filtered to the pages the caller may view ({@link #filterViewable}). A missing
 * {@code q}, an out-of-range {@code limit} or a Lucene parse error is a 400; a missing or failing retrieval service
 * is a 500.</p>
 */
@RestController
@RequestMapping( "/api/search" )
public class SearchResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( SearchResource.class );

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 1_000;

    /** Characters Lucene's query parser treats as syntax and that are escaped unconditionally; {@code &} and {@code |} are handled separately because only the doubled form is an operator. */
    private static final String LUCENE_ESCAPED_CHARS = "\\+-!(){}[]^\"~*?:/";

    public SearchResource( final Engine engine ) {
        super( engine );
    }

    /** Resolves the retrieval service from the knowledge subsystem. Test-overridable. */
    protected ContextRetrievalService retrievalService() {
        return getSubsystems().knowledge().contextRetrievalService();
    }

    /** Retrieval-query log, or {@code null} when logging is disabled/unwired. Test-overridable. */
    protected QueryLogService queryLogService() {
        return getEngine() instanceof WikiEngine we ? we.queryLogService() : null;
    }

    /** Infers the caller's {@link ActorType} from the request's auth. Test-overridable. */
    protected ActorType actorType( final HttpServletRequest req ) {
        return RetrievalActorClassifier.classify( req, Wiki.session().find( getEngine(), req ) );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String query = request.getParameter( "q" );
        if ( query == null || query.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Query parameter 'q' is required" );
            return;
        }

        final int limit = parseIntParam( request, "limit", DEFAULT_LIMIT );
        // A negative limit blows up Stream.limit with IllegalArgumentException; a
        // ridiculously large limit forces a full-corpus serialization. Both are
        // user-input errors, not server faults — reject them with a clear 400
        // rather than leaking an HTML 500 stack trace.
        if ( limit < 0 || limit > MAX_LIMIT ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                "Query parameter 'limit' must be in [0, " + MAX_LIMIT + "]" );
            return;
        }

        // D26: Lucene-syntax characters (* ? + - ! && || etc.) leaked through to the
        // query parser, so a casual search for "wei*rd" expanded to a wildcard search
        // and "AnD" was treated as a boolean operator. Escape these characters by
        // default; power users can opt in to raw Lucene syntax with ?raw=true.
        final boolean rawSyntax = "true".equalsIgnoreCase( request.getParameter( "raw" ) );
        final String effectiveQuery = rawSyntax ? query : escapeLuceneSpecialChars( query );

        LOG.debug( "GET search: q={}, limit={}", effectiveQuery, limit );

        // Delegate retrieval to ContextRetrievalService. The service owns
        // BM25 → hybrid (dense) rerank fused by RRF → page shaping; it falls back
        // to the BM25 order when the dense side is unavailable.
        final ContextRetrievalService ctxService = retrievalService();
        if ( ctxService == null ) {
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                "ContextRetrievalService not configured" );
            return;
        }
        final RetrievalResult retrieval;
        try {
            // As the caller: the lexical search filters by session, and a guest's would hide restricted pages the
            // caller may view (filterViewable below still applies the caller's own check).
            retrieval = ctxService.retrieve( new ContextQuery( effectiveQuery, Math.min( limit > 0 ? limit : DEFAULT_LIMIT, ContextQuery.MAX_PAGES_CAP ), 3, null ),
                    callerContext( request ) );
        } catch ( final RuntimeException e ) {
            // Malformed user queries (e.g. unbalanced brackets, Lucene-reserved
            // operator misuse) surface here as ProviderException wrapping a
            // Lucene ParseException. These are user-input errors — return 400
            // rather than 500 so the client treats them as correctable input.
            if ( isLuceneParseError( e ) ) {
                LOG.debug( "Lucene parse error for query '{}': {}", query, e.getMessage() );
                sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                        "Invalid search query: " + e.getMessage() );
                return;
            }
            LOG.error( "Retrieval failed for '{}': {}", query, e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                "retrieval failed; see server log" );
            return;
        }

        // Authorization: the retrieval backend (ContextRetrievalService) does not apply
        // page-level view ACLs, so a restricted page — and its chunk text — could otherwise
        // surface in results. Drop pages the caller cannot view before serializing.
        final java.util.Set< String > viewable = filterViewable( request,
                retrieval.pages().stream().map( RetrievedPage::name ).toList() );

        final List< Map< String, Object > > resultList = viewableEntries( retrieval, viewable, limit );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "query", query );
        result.put( "results", resultList );
        result.put( "total", resultList.size() );

        sendJson( response, result );

        // Harvest the query for corpus-grounding (async + fail-open; never affects the response
        // above). Only *submitted* queries are logged — the SPA's search-as-you-type box hits
        // this same endpoint on every keystroke and marks each request `typeahead=true`, which keeps
        // "P", "Pe", "Per", ... out of the log. Requests with no `typeahead` param (the SPA's real
        // submit, curl, MCP/tools callers) count as submitted.
        if ( !isTypeahead( request ) ) {
            ReaderEvents.searchPerformed( query, resultList.size(),
                    "spa".equals( request.getParameter( "surface" ) ) ? "spa" : "api" );
            final QueryLogService qlog = queryLogService();
            if ( qlog != null ) {
                qlog.log( query, actorType( request ), SourceSurface.API_SEARCH, retrieval.pages().size() );
            }
        }
    }

    /**
     * The JSON entries for the pages the caller may view, in retrieval order, capped at {@code limit}. Pages the
     * caller cannot view are dropped here, before serialization, so neither their name nor their chunk text leaks.
     */
    private static List< Map< String, Object > > viewableEntries( final RetrievalResult retrieval,
                                                                   final java.util.Set< String > viewable,
                                                                   final int limit ) {
        final List< Map< String, Object > > resultList = new ArrayList<>();
        for ( final RetrievedPage p : retrieval.pages() ) {
            if ( viewable.contains( p.name() ) && resultList.size() < limit ) {
                resultList.add( entryFor( p ) );
            }
        }
        return resultList;
    }

    /** One result's JSON shape; optional fields are omitted when empty so the field order and presence stay stable. */
    private static Map< String, Object > entryFor( final RetrievedPage p ) {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "name", p.name() );
        entry.put( "score", p.score() );
        if ( !p.summary().isEmpty() ) entry.put( "summary", p.summary() );
        if ( !p.tags().isEmpty() ) entry.put( "tags", p.tags() );
        if ( p.cluster() != null ) entry.put( "cluster", p.cluster() );
        if ( p.author() != null ) entry.put( "author", p.author() );
        if ( p.lastModified() != null ) entry.put( "lastModified", p.lastModified() );
        if ( p.derived() ) entry.put( "derived", true );
        // contexts: chunk text, which carries heading-path context (not Lucene highlight fragments).
        if ( !p.contributingChunks().isEmpty() ) {
            entry.put( "contexts", p.contributingChunks().stream()
                .map( com.wikantik.api.knowledge.RetrievedChunk::text ).toList() );
        }
        return entry;
    }

    /** True when the caller marked this request as incremental search-as-you-type, not a
     *  submitted search. Absent/blank/anything-but-"true" defaults to "submitted" so existing
     *  non-SPA callers (curl, MCP, `tools_search_wiki`) keep being logged unchanged. */
    private static boolean isTypeahead( final HttpServletRequest request ) {
        return "true".equalsIgnoreCase( request.getParameter( "typeahead" ) );
    }

    /**
     * D26: returns {@code query} with all Lucene-syntax control characters
     * backslash-escaped, plus the boolean keywords AND/OR/NOT lower-cased so they
     * do not act as operators. The set of characters comes from Lucene's
     * QueryParserBase.escape() — the canonical list is + - && || ! ( ) { } [ ] ^ " ~ * ? : \ /.
     */
    static String escapeLuceneSpecialChars( final String query ) {
        if ( query == null || query.isEmpty() ) {
            return query;
        }
        final StringBuilder sb = new StringBuilder( query.length() + 8 );
        for ( int i = 0; i < query.length(); i++ ) {
            final char c = query.charAt( i );
            if ( LUCENE_ESCAPED_CHARS.indexOf( c ) >= 0 ) {
                sb.append( '\\' ).append( c );
            } else if ( ( c == '&' || c == '|' ) && i + 1 < query.length() && query.charAt( i + 1 ) == c ) {
                // Escape & and | only if doubled (the actual Lucene operators).
                // Escape both characters of the pair so the escaping is symmetric.
                sb.append( '\\' ).append( c ).append( '\\' ).append( c );
                i++; // consume the second char of the pair
            } else {
                sb.append( c );
            }
        }
        // Neutralize the boolean keywords by lower-casing them; Lucene matches them
        // case-sensitively so "AnD" is operator but "and" is just a token.
        return sb.toString()
                .replaceAll( "\\bAND\\b", "and" )
                .replaceAll( "\\bOR\\b", "or" )
                .replaceAll( "\\bNOT\\b", "not" );
    }

    /**
     * Walks the cause chain looking for a Lucene {@code ParseException} — the
     * marker that a user's search query is syntactically invalid (not a server
     * fault). Returns true for any such wrapped exception so the controller can
     * translate it to a 400 response.
     */
    private static boolean isLuceneParseError( final Throwable t ) {
        Throwable cur = t;
        while ( cur != null ) {
            if ( cur instanceof org.apache.lucene.queryparser.classic.ParseException ) return true;
            if ( cur == cur.getCause() ) return false;
            cur = cur.getCause();
        }
        return false;
    }

    /**
     * The caller's search context, so the retrieval's lexical half filters by the caller's session; {@code null}
     * (the service then searches as a guest) when one cannot be built.
     */
    private com.wikantik.api.core.Context callerContext( final HttpServletRequest request ) {
        try {
            return Wiki.context().create( getEngine(), request, com.wikantik.api.core.ContextEnum.WIKI_FIND.getRequestContext() );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not build the caller's search context ({}); searching as a guest", e.getMessage(), e );
            return null;
        }
    }

}
