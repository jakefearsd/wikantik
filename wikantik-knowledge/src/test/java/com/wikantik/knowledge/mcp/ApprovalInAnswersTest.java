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
import com.wikantik.TestEngine;
import com.wikantik.api.agent.ForAgentProjection;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.BodyHashes;
import com.wikantik.attestation.PageAttestationRepository;
import com.wikantik.attestation.PageBodyStateRepository;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.mcp.tools.McpTool;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The approval state on the knowledge endpoint's descriptors, projection and bundle, by the caller's key (DPA-21). */
@RequiresPostgres
class ApprovalInAnswersTest {

    private static final String APPROVED = "Intro.\n\n### OLD-01: Cents\n\nOne.\n";
    private static final String CHANGED = "Intro.\n\n### OLD-01: Cents\n\nTwo.\n";
    private static final List< String > TOOLS =
            List.of( "list_pages_by_filter", "get_page_by_id", "get_page_for_agent", "assemble_bundle" );

    private static TestEngine engine;

    private final String approvedId = AttestationFixture.newCanonicalId();
    private final String plainId = AttestationFixture.newCanonicalId();
    private final PageManager pages = mock( PageManager.class );
    private final StructuralIndexService index = mock( StructuralIndexService.class );
    private final ForAgentProjectionService forAgent = mock( ForAgentProjectionService.class );
    private final BundleAssemblyService bundles = mock( BundleAssemblyService.class );
    private AttestationStore store;

    @BeforeAll
    static void start() {
        engine = TestEngine.build( TestEngine.getTestProperties() );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    @BeforeEach
    void data() throws Exception {
        AttestationFixture.truncate();
        final DataSource ds = PostgresTestDb.createDataSource();
        store = new AttestationStore( new PageBodyStateRepository( ds ), new PageAttestationRepository( ds ) );
        store.bodies().write( approvedId, "PageA", 2, BodyHashes.bodyHash( CHANGED ), false );
        AttestationFixture.approve( approvedId, "PageA", 1, BodyHashes.bodyHash( APPROVED ) );
        when( pages.pageExists( "PageA", 1 ) ).thenReturn( true );
        when( pages.getPageText( "PageA", 1 ) ).thenReturn( APPROVED );
        when( pages.getPageText( "PageA", PageProvider.LATEST_VERSION ) ).thenReturn( CHANGED );

        final PageDescriptor a = descriptor( approvedId, "PageA" );
        final PageDescriptor b = descriptor( plainId, "PageB" );
        when( index.listPagesByFilter( any() ) ).thenReturn( List.of( a, b ) );
        when( index.getByCanonicalId( approvedId ) ).thenReturn( Optional.of( a ) );
        when( index.getByCanonicalId( plainId ) ).thenReturn( Optional.of( b ) );
        projection( approvedId, "PageA" );
        projection( plainId, "PageB" );
        final ContextBundle bundle = new ContextBundle( "q", List.of( section( approvedId, "PageA" ),
                section( plainId, "PageB" ) ), new BundleCoverage( 2, 2, 0.9, BundleCoverage.STRONG ) );
        when( bundles.assemble( anyString(), any( RetrievalMode.class ) ) ).thenReturn( bundle );
        when( bundles.coverageFor( any(), any(), org.mockito.ArgumentMatchers.anyInt() ) ).thenReturn( bundle.coverage() );
    }

    private static PageDescriptor descriptor( final String id, final String slug ) {
        return new PageDescriptor( id, slug, slug, PageType.ARTICLE, null, List.of(), "s", Instant.EPOCH, false );
    }

    private void projection( final String id, final String slug ) {
        when( forAgent.project( org.mockito.ArgumentMatchers.eq( id ), any() ) ).thenReturn( Optional.of(
                new ForAgentProjection( id, slug, slug, "article", null, null, null, null, null, null, "sum",
                        null, null, null, null, null, null, false, null, null, false, null, null ) ) );
    }

    private static BundleSection section( final String id, final String slug ) {
        return new BundleSection( id, slug, List.of( slug ), "text of " + slug, 0.9, null );
    }

    private ToolViews views( final Supplier< ApprovalViews > approvals ) {
        return KnowledgeMcpInitializer.toolViews( engine, pages, KnowledgeToolDeps.builder().structuralIndex( index )
                .forAgent( forAgent ).bundleService( bundles ).approvalViews( approvals ) );
    }

    private static McpTool pick( final ToolViews views, final String name, final Scope scope ) {
        final McpSyncServerExchange exchange = mock( McpSyncServerExchange.class );
        when( exchange.transportContext() ).thenReturn( McpTransportContext.create( Map.of( com.wikantik.mcp.McpCallContext.KEY,
                new ApiKeyService.Record( 1, "hash", "jake", "label", scope, Instant.EPOCH, "jake", null, null, null,
                        false, null ) ) ) );
        return views.pick( name, CallerView.of( exchange ) );
    }

    private Map< String, Object > arguments( final String tool, final String id ) {
        return switch ( tool ) {
            case "get_page_by_id" -> Map.of( "id", id );
            case "get_page_for_agent" -> Map.of( "canonical_id", id );
            case "assemble_bundle" -> Map.of( "query", "q" );
            default -> new LinkedHashMap<>();
        };
    }

    private static String text( final McpSchema.CallToolResult result ) {
        return ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
    }

    /** The object in {@code tool}'s answer that describes the approved page. */
    private JsonObject entry( final ToolViews views, final String tool, final Scope scope ) {
        final JsonObject answer = JsonParser.parseString(
                text( pick( views, tool, scope ).execute( arguments( tool, approvedId ) ) ) ).getAsJsonObject();
        return switch ( tool ) {
            case "list_pages_by_filter", "assemble_bundle" -> {
                assertFalse( answer.getAsJsonArray( "pages" ).get( 1 ).getAsJsonObject().has( "approval" ),
                        "a page without a record carries nothing new" );
                yield answer.getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject();
            }
            default -> answer;
        };
    }

    @ParameterizedTest
    @CsvSource( { "MCP_AGENT,true", "MCP_READ,false" } )
    void everyAnswerCarriesTheStateAndOnlyAnAgentKeySeesWhoApproved( final Scope scope, final boolean people ) {
        final ToolViews views = views( () -> new ApprovalViews( store, pages ) );
        for ( final String tool : TOOLS ) {
            final JsonObject approval = entry( views, tool, scope ).getAsJsonObject( "approval" );

            assertNotNull( approval, tool );
            assertEquals( "changed_since_approval", approval.get( "state" ).getAsString(), tool );
            assertEquals( 1, approval.get( "version" ).getAsInt(), tool );
            assertEquals( AttestationFixture.ACTED_AT.toString(), approval.get( "at" ).getAsString(), tool );
            assertEquals( people, approval.has( "by" ), tool + " by" );
            assertEquals( people, approval.has( "item" ), tool + " item" );
            assertNull( approval.get( "url" ), tool + ": the record has no url" );
            final boolean withText = "get_page_for_agent".equals( tool ) || "assemble_bundle".equals( tool );
            assertEquals( withText, approval.has( "changed" ), tool + " changed" );
            if ( withText ) {
                assertEquals( "OLD-01", approval.getAsJsonArray( "changed" ).get( 0 ).getAsString(), tool );
            }
        }
    }

    @Test
    void theStateComesBeforeTheText() {
        final ToolViews views = views( () -> new ApprovalViews( store, pages ) );

        final String bundle = text( pick( views, "assemble_bundle", Scope.MCP_AGENT ).execute( Map.of( "query", "q" ) ) );
        assertTrue( bundle.indexOf( "changed_since_approval" ) < bundle.indexOf( "text of PageA" ), bundle );
        final String projection = text( pick( views, "get_page_for_agent", Scope.MCP_AGENT )
                .execute( Map.of( "canonical_id", approvedId ) ) );
        assertTrue( projection.startsWith( "{\"approval\":" ), projection );
    }

    @Test
    void offTheAnswersAreThoseOfToolsThatKnowNothingOfApprovals() {
        assertNull( engine.getManager( AttestationStore.class ), "off, there is no store and so no repository" );
        assertNull( KnowledgeMcpInitializer.approvalViews( engine, pages ) );
        final ToolViews off = views( () -> KnowledgeMcpInitializer.approvalViews( engine, pages ) );
        final Map< String, McpTool > before = new LinkedHashMap<>();
        for ( final McpTool tool : List.of( new ListPagesByFilterTool( index ), new GetPageByIdTool( index ),
                new GetPageForAgentTool( forAgent ), new AssembleBundleTool( bundles, () -> null,
                        PageViewGate.ALLOW_ALL, index ) ) ) {
            before.put( tool.name(), tool );
        }
        for ( final String name : TOOLS ) {
            final McpSchema.CallToolResult expected = before.get( name ).execute( arguments( name, approvedId ) );
            final McpSchema.CallToolResult actual = pick( off, name, Scope.MCP_AGENT ).execute( arguments( name, approvedId ) );

            assertEquals( text( expected ), text( actual ), name );
            assertFalse( text( actual ).contains( "approval" ), name );
        }
    }

    @Test
    void onTheEndpointReadsTheStoreTheEngineHolds() {
        final TestEngine on = AttestationFixture.start( true );
        try {
            assertNotNull( KnowledgeMcpInitializer.approvalViews( on, pages ) );
        } finally {
            on.stop();
        }
    }
}
