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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.wikantik.attestation.ApprovalViews;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.wikantik.WikiEngine;
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.core.Engine;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.wikantik.api.spi.Wiki;
import com.wikantik.knowledge.bundle.HybridChunkSectionSource;
import com.wikantik.knowledge.bundle.SectionCandidateSource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /api/bundle?q=&lt;query&gt;} — returns an assembled RAG context bundle as JSON.
 * No answer synthesis; serialises the ranked, cited sections directly (ADR-0001).
 */
@RestController
@RequestMapping( "/api/bundle" )
public class BundleResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( BundleResource.class );

    /** Upper bound on {@code k} for {@code debug=rankings}; the offline sweep asks for 800. */
    static final int MAX_DEBUG_K = 1_000;

    public BundleResource( final Engine engine ) {
        super( engine );
    }

    /** Whether the caller holds {@link com.wikantik.auth.permissions.AllPermission}: a silent check, no audit row. */
    protected boolean isAdministrator( final HttpServletRequest request ) {
        final com.wikantik.api.core.Session session = Wiki.session().find( getEngine(), request );
        return getSubsystems().auth().authorization().isPermitted( session,
                new com.wikantik.auth.permissions.AllPermission( getEngine().getApplicationName() ) );
    }

    private static final Gson BUNDLE_GSON = new GsonBuilder().serializeNulls().create();

    /**
     * Resolves the bundle assembly service from the knowledge subsystem.
     * Package-visible for test overrides via anonymous subclass.
     */
    protected BundleAssemblyService bundleService() {
        final com.wikantik.WikiSubsystems subs = getSubsystems();
        return subs == null ? null : subs.knowledge().bundleAssemblyService();
    }

    /** Retrieval-query log, or {@code null} when logging is disabled/unwired. Test-overridable. */
    protected ApprovalViews approvalViews() {
        return getEngine() == null ? null : RestApprovals.of( this );
    }

    protected QueryLogService queryLogService() {
        return getEngine() instanceof WikiEngine we ? we.queryLogService() : null;
    }

    /** Infers the caller's {@link ActorType} from the request's auth. Test-overridable. */
    protected ActorType actorType( final HttpServletRequest req ) {
        return RetrievalActorClassifier.classify( req, Wiki.session().find( getEngine(), req ) );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final String q = req.getParameter( "q" );
        if ( q == null || q.isBlank() ) {
            resp.setStatus( 400 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"q (query) parameter required\"}" );
            return;
        }

        final RetrievalMode mode;
        try {
            mode = RetrievalMode.fromWire( req.getParameter( "mode" ) );
        } catch ( final IllegalArgumentException e ) {
            resp.setStatus( 400 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( RestJson.errorBody( e.getMessage() ) );
            return;
        }

        // Spike sweep hook: raw dense + BM25 chunk rankings for the offline fusion/grouping sweep.
        // Only available when the chunk-hybrid source is active (wikantik.bundle.bm25.enabled).
        if ( "rankings".equals( req.getParameter( "debug" ) ) ) {
            // The raw rankings cover every chunk, hidden pages' included, so they tell a caller which terms a
            // hidden page contains. Administrators only.
            if ( !isAdministrator( req ) ) {
                sendError( resp, HttpServletResponse.SC_FORBIDDEN, "Forbidden" );
                return;
            }
            handleDebugRankings( req, resp, q );
            return;
        }

        final BundleAssemblyService svc = bundleService();
        if ( svc == null ) {
            resp.setStatus( 503 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"bundle assembly service unavailable\"}" );
            return;
        }

        final ContextBundle assembled;
        try {
            assembled = svc.assemble( q, mode );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Bundle assembly failed for query '{}': {}", q, e.getMessage(), e );
            resp.setStatus( 500 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"bundle assembly failed\"}" );
            return;
        }

        // Authorization: bundle sections must honour each source page's view ACL. The retrieval
        // backend does not filter, so drop sections the caller cannot view before serializing.
        final java.util.Set< String > viewable = filterViewable( req,
                assembled.sections().stream().map( com.wikantik.api.bundle.BundleSection::slug )
                        .filter( java.util.Objects::nonNull ).toList() );
        final java.util.List< com.wikantik.api.bundle.BundleSection > viewableSections =
                assembled.sections().stream()
                        .filter( s -> viewable.contains( s.slug() ) ).toList();
        final ContextBundle bundle = new ContextBundle( assembled.query(), viewableSections,
                svc.coverageFor( assembled.coverage(), viewableSections, Integer.MAX_VALUE ) );

        resp.setStatus( 200 );
        resp.setContentType( "application/json; charset=UTF-8" );
        resp.getWriter().write( BUNDLE_GSON.toJson( withApprovals( bundle ) ) );

        // Harvest the query for corpus-grounding (async + fail-open; never affects the response
        // above). coverage.confidence() is the datum the AGENT_GAP content-intelligence rule
        // fires on — a non-empty bundle with "weak" coverage is a content gap a raw result count
        // hides entirely (design §6.2/§7.3). A lexical bundle carries no dense signal (its confidence is always
        // unknown), so none is logged: every identifier lookup would otherwise read as a content gap.
        final QueryLogService qlog = queryLogService();
        if ( qlog != null ) {
            qlog.log( q, actorType( req ), SourceSurface.API_BUNDLE, bundle.sections().size(),
                mode == RetrievalMode.LEXICAL ? null : bundle.coverage().confidence(), null );
        }
    }

    /** Emits the raw dense + BM25 chunk rankings (id + score) for the offline sweep harness. */
    /**
     * The bundle, with an entry in {@code pages} before the sections for each of its pages that has a design
     * approval (DPA-21); unchanged when none has. The approver, work item and link are left out: no caller of this
     * URL comes with a key the wiki verifies.
     */
    private Object withApprovals( final ContextBundle bundle ) {
        final ApprovalViews views = approvalViews();
        if ( views == null ) {
            return bundle;
        }
        // By page name, never by the id a section carries: a copy that keeps another page's id has no approval.
        final Map< String, String > ids = new LinkedHashMap<>();
        bundle.sections().stream().filter( s -> s.canonicalId() != null )
                .forEach( s -> ids.putIfAbsent( s.slug(), s.canonicalId() ) );
        final Map< String, Map< String, Object > > approvals = views.bySlug( ids.keySet(), ids.keySet(), false );
        if ( approvals.isEmpty() ) {
            return bundle;
        }
        final JsonArray pages = new JsonArray();
        ids.forEach( ( slug, id ) -> {
            if ( approvals.containsKey( slug ) ) {
                final JsonObject page = new JsonObject();
                page.addProperty( "slug", slug );
                page.addProperty( "canonicalId", id );
                page.add( "approval", BUNDLE_GSON.toJsonTree( approvals.get( slug ) ) );
                pages.add( page );
            }
        } );
        final JsonObject whole = BUNDLE_GSON.toJsonTree( bundle ).getAsJsonObject();
        final JsonObject out = new JsonObject();
        out.add( "query", whole.get( "query" ) );
        out.add( "pages", pages );
        out.add( "sections", whole.get( "sections" ) );
        out.add( "coverage", whole.get( "coverage" ) );
        return out;
    }

    private void handleDebugRankings( final HttpServletRequest req, final HttpServletResponse resp,
                                      final String q ) throws IOException {
        resp.setContentType( "application/json; charset=UTF-8" );
        final Engine engine = getEngine();
        final java.util.Map< ?, ? > modeMap =
            ( engine instanceof WikiEngine we ) ? we.bundleSectionSources() : null;
        final SectionCandidateSource src = ( modeMap != null )
            ? (SectionCandidateSource) modeMap.get( RetrievalMode.HYBRID )
            : null;
        int k = 500;
        try {
            final String kp = req.getParameter( "k" );
            if ( kp != null && !kp.isBlank() ) k = Math.min( Integer.parseInt( kp.trim() ), MAX_DEBUG_K );
        } catch ( final NumberFormatException ignored ) {
            LOG.debug( "Parameter k='{}' is not an integer; keeping default {}: {}", req.getParameter( "k" ), k, ignored.getMessage() );
            /* keep default */
        }
        // The chunk-hybrid source exposes dense + bm25 rankings via debugRankings(query, k).
        final Map< String, List< HybridChunkSectionSource.DebugRank > > rankings;
        if ( src instanceof HybridChunkSectionSource hybrid ) {
            rankings = hybrid.debugRankings( q, k );
        } else {
            resp.setStatus( 409 );
            resp.getWriter().write( "{\"error\":\"chunk-hybrid source not active (set wikantik.bundle.bm25.enabled=true)\"}" );
            return;
        }
        resp.setStatus( 200 );
        resp.getWriter().write( BUNDLE_GSON.toJson( rankings ) );
    }
}
