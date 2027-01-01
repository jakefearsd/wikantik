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

import com.wikantik.attestation.ApprovalViews;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.wikantik.collab.adapter.CollabEngineAccess;
import com.wikantik.api.agent.ForAgentProjection;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.agent.HeadingOutline;
import com.wikantik.api.agent.KeyFact;
import com.wikantik.api.agent.McpToolHint;
import com.wikantik.api.agent.RecentChange;
import com.wikantik.api.citation.CitationRef;
import com.wikantik.api.core.Engine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;
import java.util.List;
import java.util.Optional;

/**
 * {@code GET /api/pages/for-agent/{canonical_id}} — token-budgeted projection
 * of a wiki page for agent consumption. Wraps {@link ForAgentProjectionService}.
 *
 * <p>The id comes before the verb ({@code for-agent/{id}}, like {@code /api/pages/by-id/*}) because
 * {@code /api/pages/{id}/for-agent} would fall under {@code PageResource}'s {@code /api/pages/*} mapping.</p>
 *
 * <p>Access: 400 without an id, 503 when the projection service is unavailable, 404 for an unknown id, 403 (audited,
 * via {@link #checkPagePermission}) when the caller may not view the page. Fields derived from other pages hold only
 * pages the caller may view.</p>
 */
@RestController
@RequestMapping( "/api/pages/for-agent/**" )
public class PageForAgentResource extends RestServletBase {

    /**
     * Override the parent's GSON to enable {@code serializeNulls()} — the
     * for-agent payload promises {@code "runbook": null} as a stable contract,
     * and the default GSON would silently drop it.
     */
    private static final Gson AGENT_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .registerTypeAdapter( java.util.Date.class, UTC_ISO_DATE_SERIALIZER )
            .serializeNulls()
            .create();

    public PageForAgentResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final String pathInfo = Optional.ofNullable( req.getPathInfo() ).orElse( "" );
        if ( pathInfo.length() < 2 ) {
            resp.setStatus( 400 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"canonical_id required in path\"}" );
            return;
        }
        final String canonicalId = pathInfo.substring( 1 );

        final ForAgentProjectionService svc = getSubsystems().knowledge().forAgentProjectionService();
        if ( svc == null ) {
            resp.setStatus( 503 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"for-agent projection service unavailable\"}" );
            return;
        }

        // Fields derived from other pages (preferred pages, a hub's synthesized summary, citation targets) hold only
        // pages this caller may view; the page itself is checked below.
        final Optional< ForAgentProjection > maybe =
                svc.project( canonicalId, slug -> hasPagePermission( req, slug, "view" ) );
        if ( maybe.isEmpty() || isHiddenAsMissing( req, maybe.get().slug() ) ) {
            resp.setStatus( 404 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( RestJson.errorBody( "no page for canonical_id " + canonicalId ) );
            return;
        }

        final ForAgentProjection p = maybe.get();

        // Authorization: the projection exposes the page's summary, key facts, and heading
        // outline, so it must honour the page's view ACL. Without this, an anonymous caller
        // holding (or guessing) a canonical_id could read a restricted page's projection.
        if ( !checkPagePermission( req, resp, p.slug(), "view" ) ) {
            return;
        }

        final JsonObject envelope = new JsonObject();
        // The service caches stored principals; show readers display names (verified_by, recent_changes[].author).
        final JsonObject data = toJson( p.withDisplayNames( getSubsystems().auth().publicIdentity() ) );
        // Added here, never on the cached projection: it is volatile (a live session answers first).
        data.addProperty( "draft_active", CollabEngineAccess.draftActive( getEngine(), p.slug() ) );
        envelope.add( "data", withApproval( data, p.slug() ) );
        final String body = AGENT_GSON.toJson( envelope );
        resp.setContentType( "application/json; charset=UTF-8" );
        resp.setStatus( 200 );
        resp.getWriter().write( body );
    }

    /**
     * {@code data} with {@code approval} first, so that a changed page says so before any of its text (DPA-21).
     * Added here, never on the cached projection. No caller of this URL comes with an {@code mcp_agent} key that
     * the wiki verifies, so the approver, work item and link are left out.
     */
    private JsonObject withApproval( final JsonObject data, final String slug ) {
        final ApprovalViews views = RestApprovals.of( this );
        // By name, never by the id the page carries: a copy that keeps another page's id has no approval of its own.
        final Map< String, Object > approval = views == null ? null : views.forSlug( slug, false ).orElse( null );
        if ( approval == null ) {
            return data;
        }
        final JsonObject out = new JsonObject();
        out.add( "approval", AGENT_GSON.toJsonTree( approval ) );
        data.entrySet().forEach( e -> out.add( e.getKey(), e.getValue() ) );
        return out;
    }

    // toJson is split into small per-section builders. Inlined, the optional
    // scalar fields plus the array loops multiplied out to an NPath complexity of
    // ~110k; extracting each section keeps every method straight-line and the
    // wire format byte-identical.
    private static JsonObject toJson( final ForAgentProjection p ) {
        final JsonObject d = new JsonObject();
        addScalars( d, p );
        d.add( "key_facts",        keyFactsJson( p ) );
        d.add( "headings_outline", headingsJson( p ) );
        d.add( "recent_changes",   recentChangesJson( p ) );
        d.add( "mcp_tool_hints",   toolHintsJson( p ) );
        d.add( "runbook",     p.runbook()    == null ? JsonNull.INSTANCE : AGENT_GSON.toJsonTree( p.runbook() ) );
        d.add( "agent_hints", p.agentHints() == null ? JsonNull.INSTANCE : AGENT_GSON.toJsonTree( p.agentHints() ) );
        d.addProperty( "summary_synthesized", p.summarySynthesized() );
        d.addProperty( "full_body_url",    p.fullBodyUrl() );
        d.addProperty( "raw_markdown_url", p.rawMarkdownUrl() );
        d.addProperty( "degraded",         p.degraded() );
        d.add( "missing_fields",   stringArray( p.missingFields() ) );
        d.add( "stale_citations",  staleCitationsJson( p ) );
        return d;
    }

    private static void addScalars( final JsonObject d, final ForAgentProjection p ) {
        d.addProperty( "id",         p.canonicalId() );
        d.addProperty( "slug",       p.slug() );
        d.addProperty( "title",      p.title() );
        d.addProperty( "type",       p.type() );
        if ( p.cluster() != null ) d.addProperty( "cluster", p.cluster() );
        d.addProperty( "audience",   p.audience() == null ? null : p.audience().wireName() );
        d.addProperty( "confidence", p.confidence() == null ? null : p.confidence().wireName() );
        if ( p.verifiedAt() != null ) d.addProperty( "verified_at", p.verifiedAt().toString() );
        if ( p.verifiedBy() != null ) d.addProperty( "verified_by", p.verifiedBy() );
        if ( p.updated()    != null ) d.addProperty( "updated",     p.updated().toString() );
        if ( p.summary()    != null ) d.addProperty( "summary",     p.summary() );
    }

    private static JsonArray keyFactsJson( final ForAgentProjection p ) {
        final JsonArray facts = new JsonArray();
        for ( final KeyFact kf : p.keyFacts() ) {
            final JsonObject o = new JsonObject();
            o.addProperty( "text", kf.text() );
            if ( kf.sourceHint() != null ) o.addProperty( "source", kf.sourceHint() );
            facts.add( o );
        }
        return facts;
    }

    private static JsonArray headingsJson( final ForAgentProjection p ) {
        final JsonArray outline = new JsonArray();
        for ( final HeadingOutline h : p.headingsOutline() ) {
            final JsonObject o = new JsonObject();
            o.addProperty( "level", h.level() );
            o.addProperty( "text",  h.text() );
            outline.add( o );
        }
        return outline;
    }

    private static JsonArray recentChangesJson( final ForAgentProjection p ) {
        final JsonArray changes = new JsonArray();
        for ( final RecentChange c : p.recentChanges() ) {
            final JsonObject o = new JsonObject();
            o.addProperty( "version", c.version() );
            if ( c.at()      != null ) o.addProperty( "at",      c.at().toString() );
            if ( c.author()  != null ) o.addProperty( "author",  c.author() );
            if ( c.summary() != null ) o.addProperty( "summary", c.summary() );
            changes.add( o );
        }
        return changes;
    }

    private static JsonArray toolHintsJson( final ForAgentProjection p ) {
        final JsonArray hints = new JsonArray();
        for ( final McpToolHint h : p.mcpToolHints() ) {
            final JsonObject o = new JsonObject();
            o.addProperty( "tool", h.tool() );
            o.addProperty( "when", h.when() );
            hints.add( o );
        }
        return hints;
    }

    private static JsonArray staleCitationsJson( final ForAgentProjection p ) {
        final JsonArray arr = new JsonArray();
        for ( final CitationRef ref : p.staleCitations() ) {
            final JsonObject o = new JsonObject();
            o.addProperty( "targetCanonicalId",   ref.targetCanonicalId() );
            o.addProperty( "targetHeadingPath",   ref.targetHeadingPath() );
            if ( ref.spanText()  != null ) o.addProperty( "spanText",  ref.spanText() );
            if ( ref.claimText() != null ) o.addProperty( "claimText", ref.claimText() );
            o.addProperty( "status", ref.status().wire() );
            if ( ref.pinnedTargetVersion() != null ) o.addProperty( "pinnedTargetVersion", ref.pinnedTargetVersion() );
            arr.add( o );
        }
        return arr;
    }

    private static JsonArray stringArray( final List< String > values ) {
        final JsonArray arr = new JsonArray();
        for ( final String v : values ) arr.add( v );
        return arr;
    }

}
