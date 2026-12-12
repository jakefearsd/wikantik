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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.api.agent.ForAgentProjection;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.agent.RecentChange;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.pagegraph.Audience;
import com.wikantik.api.pagegraph.Confidence;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GetPageForAgentToolTest {

    private ForAgentProjectionService svc;
    private GetPageForAgentTool tool;

    @BeforeEach
    void setUp() {
        svc = mock( ForAgentProjectionService.class );
        tool = new GetPageForAgentTool( svc );
    }

    @Test
    void name_and_definition_are_well_formed() {
        assertEquals( "get_page_for_agent", tool.name() );
        final McpSchema.Tool def = tool.definition();
        assertEquals( "get_page_for_agent", def.name() );
        assertNotNull( def.description() );
        assertTrue( def.description().toLowerCase().contains( "agent" ) );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "canonical_id" ) );
    }

    @Test
    void missing_argument_returns_error_result() {
        final McpSchema.CallToolResult result = tool.execute( Map.of() );
        assertTrue( result.isError(), "missing canonical_id must return isError = true" );
    }

    @Test
    void unknown_canonical_id_returns_error_result() {
        when( svc.project( eq( "missing" ), any() ) ).thenReturn( Optional.empty() );
        final McpSchema.CallToolResult result = tool.execute( Map.of( "canonical_id", "missing" ) );
        assertTrue( result.isError() );
    }

    @Test
    void happy_path_serialises_projection() {
        final ForAgentProjection p = new ForAgentProjection(
                "01ABC", "HybridRetrieval", "Hybrid Retrieval", "article",
                "wikantik-development",
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE,
                null, null, null,
                "Operator reference for hybrid retrieval.",
                List.of(), List.of(), List.of(), List.of(),
                null,
                null, false,
                "/api/pages/HybridRetrieval", "/wiki/HybridRetrieval?format=md",
                false, List.of(), List.of() );
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( p ) );

        final McpSchema.CallToolResult result = tool.execute( Map.of( "canonical_id", "01ABC" ) );

        assertFalse( result.isError() );
        assertFalse( result.content().isEmpty() );
        assertTrue( result.content().toString().contains( "HybridRetrieval" ) );
    }

    @Test
    void verified_by_and_recent_change_authors_are_display_names() {
        final PublicIdentity identity = mock( PublicIdentity.class );
        when( identity.userIdForLogin( "janne" ) ).thenReturn( Optional.of( "uid-1" ) );
        when( identity.displayName( "janne" ) ).thenReturn( "Janne Jalkanen" );
        final GetPageForAgentTool named = new GetPageForAgentTool( svc, PageViewGate.ALLOW_ALL, () -> identity );
        final ForAgentProjection p = new ForAgentProjection(
                "01ABC", "HybridRetrieval", "Hybrid Retrieval", "article",
                "wikantik-development",
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE,
                Instant.parse( "2026-04-20T00:00:00Z" ), "janne", null,
                "Operator reference for hybrid retrieval.",
                List.of(), List.of(),
                List.of( new RecentChange( 1, Instant.parse( "2026-04-22T11:10:00Z" ), "janne", "tidy" ) ),
                List.of(),
                null,
                null, false,
                "/api/pages/HybridRetrieval", "/wiki/HybridRetrieval?format=md",
                false, List.of(), List.of() );
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( p ) );

        final McpSchema.CallToolResult result = named.execute( Map.of( "canonical_id", "01ABC" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        final JsonObject body = JsonParser.parseString( text ).getAsJsonObject();
        assertEquals( "Janne Jalkanen", body.get( "verified_by" ).getAsString() );
        assertEquals( "Janne Jalkanen",
                body.getAsJsonArray( "recent_changes" ).get( 0 ).getAsJsonObject().get( "author" ).getAsString() );
        assertFalse( text.contains( "\"janne\"" ), "the stored login must not appear anywhere" );
    }

    @Test
    void theMcpToolCarriesDraftActive() {
        final java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean( false );
        final GetPageForAgentTool live = new GetPageForAgentTool( svc, PageViewGate.ALLOW_ALL, () -> null,
                slug -> "HybridRetrieval".equals( slug ) && active.get() );
        final ForAgentProjection p = new ForAgentProjection(
                "01ABC", "HybridRetrieval", "Hybrid Retrieval", "article", null,
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE, null, null, null, "s",
                List.of(), List.of(), List.of(), List.of(), null, null, false,
                "/api/pages/HybridRetrieval", "/wiki/HybridRetrieval?format=md", false, List.of(), List.of() );
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( p ) );

        assertFalse( draftActive( live ) );
        active.set( true );
        assertTrue( draftActive( live ), "evaluated per call, not cached with the projection" );
        assertFalse( draftActive( tool ), "the short constructors answer false" );
    }

    @Test
    void theStructuredContentPassesTheSdksOutputValidation() {
        // The MCP server validates structuredContent against the tool's outputSchema with the SDK's Jackson-backed
        // validator before it answers. A Gson JsonObject there cannot be serialised ("asBigDecimal"), so every call
        // failed with "Tool output validation failed" once draft_active was added to a JsonObject payload.
        final GetPageForAgentTool live = new GetPageForAgentTool( svc, PageViewGate.ALLOW_ALL, () -> null, slug -> true );
        final ForAgentProjection p = new ForAgentProjection(
                "01ABC", "HybridRetrieval", "Hybrid Retrieval", "article", null,
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE, null, null, null, "s",
                List.of(), List.of(),
                List.of( new RecentChange( 7, Instant.parse( "2026-04-22T11:10:00Z" ), null, "tidy" ) ),
                List.of(), null, null, false,
                "/api/pages/HybridRetrieval", "/wiki/HybridRetrieval?format=md", false, List.of(), List.of() );
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( p ) );

        final McpSchema.CallToolResult result = live.execute( Map.of( "canonical_id", "01ABC" ) );

        final io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse v =
            io.modelcontextprotocol.json.McpJsonDefaults.getSchemaValidator()
                .validate( live.definition().outputSchema(), result.structuredContent() );
        assertTrue( v.valid(), "the SDK rejects the structured content: " + v.errorMessage() );
        final Map< ?, ? > structured = assertInstanceOf( Map.class, result.structuredContent() );
        assertEquals( Boolean.TRUE, structured.get( "draft_active" ) );
        assertEquals( "HybridRetrieval", structured.get( "slug" ) );
        final Map< ?, ? > change = assertInstanceOf( Map.class,
            assertInstanceOf( List.class, structured.get( "recent_changes" ) ).get( 0 ) );
        assertEquals( 7L, ( (Number) change.get( "version" ) ).longValue() );
        assertFalse( change.get( "version" ) instanceof Double, "an integer stays an integer" );
    }

    private static boolean draftActive( final GetPageForAgentTool t ) {
        final McpSchema.CallToolResult result = t.execute( Map.of( "canonical_id", "01ABC" ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        return JsonParser.parseString( text ).getAsJsonObject().get( "draft_active" ).getAsBoolean();
    }

    @Test
    void restrictedPageFilteredForGuest() {
        final ForAgentProjection secret = new ForAgentProjection(
                "01SECRET", "Secret", "Secret Page", "article",
                "classified",
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE,
                null, null, null,
                "TOP SECRET SUMMARY",
                List.of(), List.of(), List.of(), List.of(),
                null,
                null, false,
                "/api/pages/Secret", "/wiki/Secret?format=md",
                false, List.of(), List.of() );
        when( svc.project( eq( "01SECRET" ), any() ) ).thenReturn( Optional.of( secret ) );

        final PageViewGate gate = slug -> !"Secret".equals( slug );
        final GetPageForAgentTool gated = new GetPageForAgentTool( svc, gate );
        final McpSchema.CallToolResult result = gated.execute( Map.of( "canonical_id", "01SECRET" ) );

        assertTrue( result.isError(), "restricted page must return error (same as not found)" );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertFalse( text.contains( "TOP SECRET SUMMARY" ),
                "restricted page content must not leak through get_page_for_agent" );
    }

    /**
     * The projection's fields derived from other pages (preferred pages, a hub's synthesized summary, citation
     * targets) are cut to the guest's view: the tool hands the service its gate.
     */
    @Test
    void projectionIsCutToWhatTheGuestMayView() {
        final ForAgentProjection open = new ForAgentProjection(
                "01OPEN", "Open", "Open Page", "article", null,
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE, null, null, null, "s",
                List.of(), List.of(), List.of(), List.of(), null, null, false,
                "/api/pages/Open", "/wiki/Open?format=md", false, List.of(), List.of() );
        @SuppressWarnings( "unchecked" )
        final org.mockito.ArgumentCaptor< java.util.function.Predicate< String > > viewable =
                org.mockito.ArgumentCaptor.forClass( java.util.function.Predicate.class );
        when( svc.project( eq( "01OPEN" ), viewable.capture() ) ).thenReturn( Optional.of( open ) );

        final GetPageForAgentTool gated = new GetPageForAgentTool( svc, slug -> !"Secret".equals( slug ) );
        assertFalse( gated.execute( Map.of( "canonical_id", "01OPEN" ) ).isError() );

        assertFalse( viewable.getValue().test( "Secret" ), "a page the guest may not view must be withheld" );
        assertTrue( viewable.getValue().test( "Open" ) );
    }

    @Test
    void wire_shape_includes_agent_hints_and_summary_synthesized() {
        // Fixture passes agentHints=null, summarySynthesized=false (the null-serialisation path).
        final ForAgentProjection p = new ForAgentProjection(
                "01ABC", "HybridRetrieval", "Hybrid Retrieval", "article",
                "wikantik-development",
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE,
                null, null, null,
                "Operator reference for hybrid retrieval.",
                List.of(), List.of(), List.of(), List.of(),
                null,
                null, false,
                "/api/pages/HybridRetrieval", "/wiki/HybridRetrieval?format=md",
                false, List.of(), List.of() );
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( p ) );

        final McpSchema.CallToolResult result = tool.execute( Map.of( "canonical_id", "01ABC" ) );

        assertFalse( result.isError() );
        final String json = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        final JsonObject body = JsonParser.parseString( json ).getAsJsonObject();

        assertTrue( body.has( "agent_hints" ),
                "agent_hints field expected on MCP get_page_for_agent response" );
        assertTrue( body.has( "summary_synthesized" ),
                "summary_synthesized field expected on MCP get_page_for_agent response" );
        // Fixture passes agentHints=null — should serialise as JSON null, not be absent.
        assertTrue( body.get( "agent_hints" ).isJsonNull(),
                "fixture passes agentHints=null which should serialise as JSON null" );
        assertEquals( false, body.get( "summary_synthesized" ).getAsBoolean() );
    }

    private static ForAgentProjection projection() {
        return new ForAgentProjection(
                "01ABC", "HybridRetrieval", "Hybrid Retrieval", "article", null,
                Audience.HUMANS_AND_AGENTS, Confidence.AUTHORITATIVE, null, null, null, "s",
                List.of(), List.of(), List.of(), List.of(), null, null, false,
                "/api/pages/HybridRetrieval", "/wiki/HybridRetrieval?format=md", false, List.of(), List.of() );
    }

    private static String errorText( final McpSchema.CallToolResult r ) {
        assertTrue( r.isError() );
        return ( (McpSchema.TextContent) r.content().get( 0 ) ).text();
    }

    @Test
    void aMissingBlankOrNonStringCanonicalIdIsRefusedNamingTheArgument() {
        for ( final Map< String, Object > args : List.< Map< String, Object > >of(
                Map.of(), Map.of( "canonical_id", "" ), Map.of( "canonical_id", "   " ), Map.of( "canonical_id", 123 ) ) ) {
            assertTrue( errorText( tool.execute( args ) ).contains( "canonical_id argument is required" ), args.toString() );
        }
        verifyNoInteractions( svc );
    }

    @Test
    void anUnknownCanonicalIdIsReportedByItsValue() {
        when( svc.project( eq( "missing" ), any() ) ).thenReturn( Optional.empty() );
        assertTrue( errorText( tool.execute( Map.of( "canonical_id", "missing" ) ) )
                .contains( "no page for canonical_id missing" ) );
    }

    @Test
    void aProjectionTheGuestCannotViewIsReportedExactlyLikeAMissingOne() {
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( projection() ) );
        final GetPageForAgentTool gated = new GetPageForAgentTool( svc, slug -> false );
        assertTrue( errorText( gated.execute( Map.of( "canonical_id", "01ABC" ) ) )
                .contains( "no page for canonical_id 01ABC" ) );
    }

    @Test
    void nullGateIdentityAndDraftHooksFallBackToAllowAllNoIdentityAndNoDraft() {
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( projection() ) );
        final GetPageForAgentTool bare = new GetPageForAgentTool( svc, null, null, null );

        final McpSchema.CallToolResult result = bare.execute( Map.of( "canonical_id", "01ABC" ) );

        assertFalse( Boolean.TRUE.equals( result.isError() ), result.content().toString() );
        final JsonObject out = JsonParser.parseString( ( (McpSchema.TextContent) result.content().get( 0 ) ).text() ).getAsJsonObject();
        assertEquals( "HybridRetrieval", out.get( "slug" ).getAsString() );
        assertFalse( out.get( "draft_active" ).getAsBoolean() );
    }

    @Test
    void theGateIsHandedToTheServiceSoDerivedFieldsAreCutToTheSameView() {
        when( svc.project( eq( "01ABC" ), any() ) ).thenReturn( Optional.of( projection() ) );
        final var captor = org.mockito.ArgumentCaptor.forClass( java.util.function.Predicate.class );
        new GetPageForAgentTool( svc, slug -> !"Secret".equals( slug ) ).execute( Map.of( "canonical_id", "01ABC" ) );
        verify( svc ).project( eq( "01ABC" ), captor.capture() );
        assertFalse( captor.getValue().test( "Secret" ) );
        assertTrue( captor.getValue().test( "Open" ) );
    }

    @Test
    void aServiceFailureCarriesItsMessageInTheErrorResult() {
        when( svc.project( eq( "01ABC" ), any() ) ).thenThrow( new IllegalStateException( "projection offline" ) );
        assertTrue( errorText( tool.execute( Map.of( "canonical_id", "01ABC" ) ) ).contains( "projection offline" ) );
    }

    @Test
    void description_followsUpWithReadPages_notGetPage() {
        final String d = tool.definition().description();
        assertTrue( d.contains( "read_pages" ), d );
        assertFalse( d.contains( "follow up with get_page" ), d );
    }
}
