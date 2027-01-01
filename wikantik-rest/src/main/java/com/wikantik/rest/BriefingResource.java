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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.wikantik.WikiEngine;
import com.wikantik.WikiSession;
import com.wikantik.api.briefing.BriefingAssemblyService;
import com.wikantik.api.briefing.BriefingItem;
import com.wikantik.api.briefing.BriefingLogService;
import com.wikantik.api.briefing.BriefingRequest;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.briefing.ScopeMode;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.core.Engine;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.permissions.PermissionFilter;
import com.wikantik.knowledge.briefing.BriefingAclGate;
import com.wikantik.knowledge.briefing.BriefingBudgetFitter;
import com.wikantik.knowledge.briefing.BriefingLogEntries;
import com.wikantik.knowledge.briefing.BriefingWarnings;
import com.wikantik.knowledge.briefing.MarkdownBriefingRenderer;
import com.wikantik.knowledge.currency.PageCurrency;
import com.wikantik.livevalues.LiveValuesLookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code GET /api/briefing} — assembles a session-start context briefing (explicit pins/clusters
 * plus an optional retrieval-driven prompt) and returns it as JSON, or as injection-ready markdown
 * with {@code format=md}. No answer synthesis (ADR-0001).
 */
@RestController
@RequestMapping( "/api/briefing" )
public class BriefingResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( BriefingResource.class );

    private static final Gson BRIEFING_GSON = new GsonBuilder().serializeNulls().create();

    /** Every query parameter this endpoint reads; anything else is reported in the briefing's warnings. */
    private static final Set< String > KNOWN_PARAMETERS =
            Set.of( "pins", "clusters", "prompt", "budget", "scope_mode", "format" );

    /** Holds only a cache, so two first requests building one each is harmless. */
    private volatile PageCurrency currency;

    public BriefingResource( final Engine engine ) {
        super( engine );
    }

    /**
     * Resolves the briefing assembly service from the knowledge subsystem.
     * Package-visible for test overrides via anonymous subclass.
     */
    protected BriefingAssemblyService briefingService() {
        final com.wikantik.WikiSubsystems subs = getSubsystems();
        return subs == null ? null : subs.knowledge().briefingAssemblyService();
    }

    /** The bundle service's coverage rescoring (configured thresholds), or {@code null} when it is not wired. */
    protected java.util.function.BiFunction< BundleCoverage, List< BundleSection >, BundleCoverage > bundleRescore() {
        final com.wikantik.WikiSubsystems subs = getSubsystems();
        final com.wikantik.api.bundle.BundleAssemblyService bundle = subs == null ? null : subs.knowledge().bundleAssemblyService();
        return bundle == null ? null : bundle::coverageFor;
    }

    /** Retrieval-query log, or {@code null} when logging is disabled/unwired. Test-overridable. */
    protected QueryLogService queryLogService() {
        return getEngine() instanceof WikiEngine we ? we.queryLogService() : null;
    }

    /** Briefing telemetry log, or {@code null} when logging is disabled/unwired. Test-overridable. */
    protected BriefingLogService briefingLogService() {
        return getEngine() instanceof WikiEngine we ? we.briefingLogService() : null;
    }

    /** What is known about how current the shown pages are. Built on first use, when the engine's services exist. */
    private PageCurrency currency() {
        final com.wikantik.WikiSubsystems subs = getSubsystems();
        if ( currency == null && subs != null ) {
            currency = PageCurrency.of( subs.page().pages(), subs.pageGraph().structuralIndexService(),
                    () -> LiveValuesLookup.of( getEngine() ) );
        }
        return currency == null ? PageCurrency.NONE : currency;
    }

    /** Infers the caller's {@link ActorType} from the request's auth. Test-overridable. */
    protected ActorType actorType( final HttpServletRequest req ) {
        return RetrievalActorClassifier.classify( req, Wiki.session().find( getEngine(), req ) );
    }

    /** The verified key {@link BriefingApiKeyFilter} let through (it covers {@code mcp_agent}), or null for any other caller. */
    private static ApiKeyService.Record agentKey( final HttpServletRequest req ) {
        return req.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) instanceof ApiKeyService.Record key
                && key.scope().matches( ApiKeyService.Scope.MCP_AGENT ) ? key : null;
    }

    /** As the base class, but an agent key also views private clusters (never a page whose own rule keeps guests out). */
    @Override
    protected Set< String > filterViewable( final HttpServletRequest req, final Collection< String > pageNames ) {
        return agentKey( req ) == null ? super.filterViewable( req, pageNames )
                : new PermissionFilter( getEngine() ).filterViewableQuietly( WikiSession.agentReaderSession( getEngine() ), pageNames );
    }

    /** Comma-split helper: blank/absent -> empty list; trims and drops empty tokens. */
    private static List< String > splitCsv( final String raw ) {
        if ( raw == null || raw.isBlank() ) {
            return List.of();
        }
        return Arrays.stream( raw.split( "," ) ).map( String::trim )
                .filter( s -> !s.isEmpty() ).toList();
    }

    /** {@link #doGet}'s query-parameter parsing/validation, plus the {@code format} value —
     *  bundled together since {@code doGet} needs {@code format} again once it writes the final
     *  response, well after this method's own validation is done. */
    private record ValidatedBriefingRequest( BriefingRequest request, String format ) {}

    /** Parses and validates every {@code doGet} query parameter down to a ready {@link
     *  BriefingRequest} (plus the requested {@code format}). Returns {@code null} when validation
     *  fails — in every failure case this method has already written the {@code 400} error
     *  response itself (mirrors the {@code parseJsonBody}-returns-null-after-already-sending-400
     *  idiom used elsewhere in {@code wikantik-rest}), so the caller only needs to check for {@code
     *  null} and return. Kept apart from {@link #doGet} so that method stays under the
     *  cyclomatic-complexity gate. */
    private ValidatedBriefingRequest parseAndValidate( final HttpServletRequest req, final HttpServletResponse resp )
            throws IOException {
        final List< String > pins = splitCsv( req.getParameter( "pins" ) );
        final List< String > clusters = splitCsv( req.getParameter( "clusters" ) );
        final String prompt = req.getParameter( "prompt" );

        final Integer budget;
        final String budgetRaw = req.getParameter( "budget" );
        if ( budgetRaw == null || budgetRaw.isBlank() ) {
            budget = null;
        } else {
            try {
                budget = Integer.parseInt( budgetRaw.trim() );
            } catch ( final NumberFormatException e ) {
                RestJson.sendError( resp, 400, "invalid budget" );
                return null;
            }
        }

        final ScopeMode mode;
        try {
            mode = ScopeMode.fromWire( req.getParameter( "scope_mode" ) );
        } catch ( final IllegalArgumentException e ) {
            RestJson.sendError( resp, 400, e.getMessage() );
            return null;
        }

        final String format = req.getParameter( "format" );
        if ( format != null && !format.isBlank() && !"json".equals( format ) && !"md".equals( format ) ) {
            RestJson.sendError( resp, 400, "format must be 'json' or 'md'" );
            return null;
        }

        final BriefingRequest request = new BriefingRequest( pins, clusters, prompt, budget, mode );
        if ( !request.hasAnySource() ) {
            RestJson.sendError( resp, 400, "at least one of pins, clusters, prompt is required" );
            return null;
        }
        return new ValidatedBriefingRequest( request, format );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final ValidatedBriefingRequest validated = parseAndValidate( req, resp );
        if ( validated == null ) return;   // parseAndValidate already sent the 400
        final BriefingRequest request = validated.request();
        final String format = validated.format();
        final List< String > pins = request.pins();
        final List< String > clusters = request.clusters();
        final String prompt = request.prompt();

        final BriefingAssemblyService svc = briefingService();
        if ( svc == null ) {
            RestJson.sendError( resp, 503, "briefing assembly service unavailable" );
            return;
        }

        final ContextBriefing briefing;
        try {
            briefing = svc.assemble( request );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Briefing assembly failed for pins={} clusters={}: {}", pins, clusters, e.getMessage(), e );
            RestJson.sendError( resp, 500, "briefing assembly failed" );
            return;
        }

        // Authorization: sections and items must honour each source page's view ACL. The
        // assembly service does not filter, so drop anything the caller cannot view before
        // serializing — pointers included, so restricted pages don't even leak a title (404-hiding
        // semantics). A dropped-restricted pin gets the same "unknown pin" warning a nonexistent
        // pin would, so restricted pages aren't distinguishable from nonexistent ones (see
        // BriefingAclGate).
        final Set< String > allSlugs = new LinkedHashSet<>();
        briefing.sections().stream().map( BundleSection::slug ).filter( Objects::nonNull ).forEach( allSlugs::add );
        briefing.items().stream().map( BriefingItem::slug ).filter( Objects::nonNull ).forEach( allSlugs::add );
        final Set< String > viewable = filterViewable( req, allSlugs );

        // Unknown parameters are warned about, not rejected: the briefing above already ran with
        // defaults, so the caller sees what was ignored (a typo'd "scope" for "scope_mode").
        final ContextBriefing gated = BriefingWarnings.withUnknownArguments(
                BriefingAclGate.gate( briefing, pins, viewable::contains,
                        bundleRescore() ), parameterNames( req ), KNOWN_PARAMETERS );

        // The markdown form is trimmed to its budget; the briefing log records the briefing as served.
        final PageCurrency known = currency().snapshot();
        final Map< String, Map< String, Object > > marks = RestApprovals.of( this, gated, agentKey( req ) != null );
        final ContextBriefing served = "md".equals( format )
                ? BriefingBudgetFitter.fit( gated, b -> MarkdownBriefingRenderer.render( b, known, marks ) ) : gated;
        resp.setStatus( 200 );
        if ( agentKey( req ) != null ) {
            // This answer may hold private pages: no shared cache may keep it for the next, anonymous caller.
            resp.setHeader( "Cache-Control", "private, no-store" );
        }
        if ( "md".equals( format ) ) {
            resp.setContentType( "text/markdown; charset=UTF-8" );
            resp.getWriter().write( MarkdownBriefingRenderer.render( served, known, marks ) );
        } else {
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( BRIEFING_GSON.toJson( RestApprovals.beside( gated, marks, BRIEFING_GSON ) ) );
        }

        // Telemetry (fail-open; interfaces are contracted never to throw, never affects the
        // response written above). The confidence is the datum the AGENT_GAP content-intelligence
        // rule fires on (design §6.2/§7.3), so it is what RETRIEVAL found (retrievalCoverage plus the
        // elsewhere hits), not what the cluster scope let through as sections: a prompt whose strong
        // hits all lie outside the cluster is not a content gap. Both figures come from the PRE-gate
        // briefing: the query log is server-side and independent of who asked, whereas the gate
        // recounts retrievalCoverage over what this caller may view.
        final boolean promptPresent = prompt != null && !prompt.isBlank();
        final QueryLogService qlog = queryLogService();
        if ( qlog != null && promptPresent ) {
            qlog.log( prompt, actorType( req ), SourceSurface.API_BRIEFING,
                BriefingLogEntries.retrievalHitCount( briefing ), briefing.retrievalCoverage().confidence(), null );
        }

        final BriefingLogService blog = briefingLogService();
        if ( blog != null ) {
            blog.log( BriefingLogEntries.of( request, served, SourceSurface.API_BRIEFING.wire() ) );
        }
    }

    /** The names of the request's query parameters; empty when the container reports none (or a test double returns {@code null}). */
    private static Set< String > parameterNames( final HttpServletRequest req ) {
        final Map< String, String[] > parameters = req.getParameterMap();
        return parameters == null ? Set.of() : parameters.keySet();
    }
}
