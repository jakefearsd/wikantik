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

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.wikantik.api.agent.ForAgentProjection;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * MCP tool — return the {@code /for-agent} projection for a canonical_id.
 * Mirrors {@code GET /api/pages/for-agent/{canonical_id}}: same shape, same
 * graceful-degradation contract, served over Streamable HTTP MCP instead of
 * REST.
 */
public class GetPageForAgentTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "get_page_for_agent";

    /**
     * Projection-specific Gson: snake_case naming + serializeNulls so that
     * {@code agentHints=null} appears as {@code "agent_hints": null} rather
     * than being silently omitted, and all camelCase record fields map to
     * their snake_case wire names (e.g. {@code agentHints} → {@code agent_hints}).
     *
     * <p>Registers the {@link Instant} adapter of {@link KnowledgeMcpUtils} because {@code java.time} is not open to
     * Gson's reflective serialiser in Java 21 modules.</p>
     */
    private static final Gson PROJECTION_GSON = new GsonBuilder()
            .setFieldNamingPolicy( FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES )
            .serializeNulls()
            .registerTypeAdapter( Instant.class, new KnowledgeMcpUtils.InstantAdapter() )
            .create();

    private final ForAgentProjectionService service;
    private final PageViewGate viewGate;
    private final Supplier< PublicIdentity > publicIdentity;
    private final Predicate< String > draftActive;
    private final Approvals approvals;

    public GetPageForAgentTool( final ForAgentProjectionService service ) {
        this( service, PageViewGate.ALLOW_ALL );
    }

    public GetPageForAgentTool( final ForAgentProjectionService service, final PageViewGate viewGate ) {
        this( service, viewGate, () -> null );
    }

    /**
     * @param publicIdentity resolves verifier and recent-change authors to display names per call;
     *        {@code () -> null} leaves them as stored (tests only)
     */
    public GetPageForAgentTool( final ForAgentProjectionService service, final PageViewGate viewGate,
                                final Supplier< PublicIdentity > publicIdentity ) {
        this( service, viewGate, publicIdentity, p -> false );
    }

    /**
     * @param draftActive answers, per call and by page name, whether someone is editing the page or its draft holds
     *        unpublished changes; never cached with the projection
     */
    public GetPageForAgentTool( final ForAgentProjectionService service, final PageViewGate viewGate,
                                final Supplier< PublicIdentity > publicIdentity, final Predicate< String > draftActive ) {
        this( service, viewGate, publicIdentity, draftActive, Approvals.NONE );
    }

    GetPageForAgentTool( final ForAgentProjectionService service, final PageViewGate viewGate,
                         final Supplier< PublicIdentity > publicIdentity, final Predicate< String > draftActive,
                         final Approvals approvals ) {
        this.approvals = approvals;
        this.draftActive = draftActive == null ? p -> false : draftActive;
        this.service = service;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
        this.publicIdentity = publicIdentity == null ? () -> null : publicIdentity;
    }

    @Override public String name() { return TOOL_NAME; }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > props = new LinkedHashMap<>();
        props.put( "canonical_id", Map.of(
                "type", "string",
                "description", "26-character ULID canonical identifier for the page.",
                "examples", List.of( "01H8G3Z1K6Q5W7P9X2V4R0T8MN" )
        ) );

        final Map< String, Object > exampleProjection = new LinkedHashMap<>();
        exampleProjection.put( "canonical_id", "01H8G3Z1K6Q5W7P9X2V4R0T8MN" );
        exampleProjection.put( "slug", "HybridRetrieval" );
        exampleProjection.put( "title", "Hybrid Retrieval" );
        exampleProjection.put( "type", "design" );
        exampleProjection.put( "summary", "BM25 + dense + graph-aware rerank with fail-closed BM25 fallback." );
        exampleProjection.put( "key_facts", List.of(
                "Hybrid retrieval combines BM25 lexical scores with dense-vector cosine similarity.",
                "When the embedding service is unreachable, the system fails closed to BM25-only results."
        ) );
        exampleProjection.put( "headings", List.of( "Failure modes", "Graph rerank step", "Configuration" ) );
        exampleProjection.put( "verification", Map.of(
                "verified_at", "2026-04-25T14:30:00Z",
                "verified_by", "Jake Fear",
                "confidence", "authoritative"
        ) );
        exampleProjection.put( "recent_changes", List.of( Map.of(
                "version", 7,
                "author", "testbot",
                "lastModified", "2026-04-25T14:30:00Z",
                "changeNote", "fix: typo in BM25 fallback section"
        ) ) );
        exampleProjection.put( "draft_active", false );
        exampleProjection.put( "tool_hints", List.of(
                "call read_pages for the full body",
                "call get_outbound_links on /wikantik-admin-mcp to expand neighbors"
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( exampleProjection ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Return a token-budgeted projection of a wiki page for agent " +
                        "consumption: summary, key facts, headings outline, verification state, " +
                        "recent changes, and MCP tool hints — without the full page body. Prefer " +
                        "this over get_page when the agent only needs to orient itself; follow up " +
                        "with read_pages for the full body, or get_page_neighbors for its links and " +
                        "cluster siblings. A page with a design approval also carries approval {state, version, at}, first " +
                        "(by, item and url for a key with mcp_agent): state is draft, approved, changed_since_approval, " +
                        "built or changed_since_built, and in the changed states changed lists the requirement ids that " +
                        "differ from the approved text, when that text is available." )
                .inputSchema( new McpSchema.JsonSchema( "object", props, List.of( "canonical_id" ),
                        null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final Object raw = arguments.get( "canonical_id" );
        if ( !( raw instanceof String s ) || s.isBlank() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "canonical_id argument is required" );
        }
        // Fields derived from other pages (preferred pages, a hub's synthesized summary, citation targets) are cut to
        // the same guest view as the page itself.
        final Optional< ForAgentProjection > maybe = service.project( s, viewGate::canView );
        if ( maybe.isEmpty() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "no page for canonical_id " + s );
        }
        // View gate: only pages this caller may view are returned (see PageViewGate).
        if ( !viewGate.canView( maybe.get().slug() ) ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "no page for canonical_id " + s );
        }
        final ForAgentProjection projection = maybe.get().withDisplayNames( publicIdentity.get() );
        final JsonObject payload = PROJECTION_GSON.toJsonTree( projection ).getAsJsonObject();
        payload.addProperty( "draft_active", draftActive.test( projection.slug() ) );
        return McpToolUtils.jsonResult( PROJECTION_GSON, withApproval( payload, projection.canonicalId() ) );
    }

    /**
     * Puts {@code approval} first, so that a changed page says so before any of its text (DPA-21). Added here, never
     * on the cached projection: it depends on the caller and on records the cache key does not see.
     */
    private JsonObject withApproval( final JsonObject payload, final String canonicalId ) {
        final Map< String, Object > approval = approvals.withChanges( List.of( canonicalId ) ).get( canonicalId );
        if ( approval == null ) {
            return payload;
        }
        final JsonObject out = new JsonObject();
        out.add( "approval", PROJECTION_GSON.toJsonTree( approval ) );
        payload.entrySet().forEach( e -> out.add( e.getKey(), e.getValue() ) );
        return out;
    }
}
