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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestEngine;
import com.wikantik.api.briefing.BriefingAssemblyService;
import com.wikantik.api.briefing.BriefingItem;
import com.wikantik.api.briefing.BriefingRequest;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.api.core.Page;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.pagegraph.ClusterDetails;
import com.wikantik.api.pagegraph.ClusterSummary;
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
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The approval state on the knowledge endpoint's calls that hand out page text (read_pages, get_page, retrieve_context,
 * get_briefing) and on get_page_neighbors and list_clusters, by the caller's key (DPA-21).
 */
@RequiresPostgres
class ApprovalOnTextSurfacesTest {

    private static final String APPROVED = "Intro.\n\n### OLD-01: Cents\n\nOne.\n";
    private static final String CHANGED = "Intro.\n\n### OLD-01: Cents\n\nTwo.\n";
    private static final List< String > TOOLS = List.of( "read_pages", "get_page", "retrieve_context", "get_briefing",
            "get_page_neighbors", "list_clusters" );

    private static TestEngine engine;

    private final String approvedId = AttestationFixture.newCanonicalId();
    private final String plainId = AttestationFixture.newCanonicalId();
    private final PageManager pages = mock( PageManager.class );
    private final StructuralIndexService index = mock( StructuralIndexService.class );
    private final ContextRetrievalService retrieval = mock( ContextRetrievalService.class );
    private final BriefingAssemblyService briefings = mock( BriefingAssemblyService.class );
    private final ReferenceManager references = mock( ReferenceManager.class );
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
        stored( "PageA", CHANGED );
        stored( "PageB", "plain text" );

        when( retrieval.getPage( "PageA" ) ).thenReturn( retrieved( "PageA" ) );
        when( retrieval.getPage( "PageB" ) ).thenReturn( retrieved( "PageB" ) );
        when( retrieval.retrieve( any( ContextQuery.class ) ) ).thenReturn(
                new RetrievalResult( "q", List.of( retrieved( "PageA" ), retrieved( "PageB" ) ), 2, 0.9 ) );

        when( briefings.assemble( any( BriefingRequest.class ) ) ).thenReturn( new ContextBriefing( null,
                List.of( section( approvedId, "PageA" ), section( plainId, "PageB" ) ),
                new BundleCoverage( 2, 2, 0.9, BundleCoverage.STRONG ),
                List.of( new BriefingItem( "PageA", approvedId, "Title A", "sum", "cluster", false, null ),
                        new BriefingItem( "PageB", plainId, "Title B", "sum", "cluster", false, null ) ),
                List.of(), 20_000, 10 ) );

        final PageDescriptor a = descriptor( approvedId, "PageA" );
        final PageDescriptor b = descriptor( plainId, "PageB" );
        final PageDescriptor self = descriptor( AttestationFixture.newCanonicalId(), "Start" );
        for ( final PageDescriptor d : List.of( a, b, self ) ) {
            when( index.resolveCanonicalIdFromSlug( d.slug() ) ).thenReturn( Optional.of( d.canonicalId() ) );
            when( index.getByCanonicalId( d.canonicalId() ) ).thenReturn( Optional.of( d ) );
        }
        when( references.findRefersTo( "Start" ) ).thenReturn( List.of( "PageA", "PageB" ) );
        when( references.findReferrers( "Start" ) ).thenReturn( java.util.Set.of() );
        when( index.listClusters() ).thenReturn( List.of( new ClusterSummary( "a", a, 1, Instant.EPOCH ),
                new ClusterSummary( "b", b, 1, Instant.EPOCH ) ) );
        when( index.getCluster( "a" ) ).thenReturn( Optional.of(
                new ClusterDetails( "a", a, List.of( a ), Map.of(), Instant.EPOCH ) ) );
        when( index.getCluster( "b" ) ).thenReturn( Optional.of(
                new ClusterDetails( "b", b, List.of( b ), Map.of(), Instant.EPOCH ) ) );
    }

    private void stored( final String slug, final String text ) throws Exception {
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( 2 );
        when( pages.getPageWithoutMetadata( slug, PageProvider.LATEST_VERSION ) ).thenReturn( page );
        when( pages.getPureText( slug, PageProvider.LATEST_VERSION ) ).thenReturn( text );
    }

    private static RetrievedPage retrieved( final String slug ) {
        return RetrievedPage.builder( slug, 1.0 ).summary( "sum" )
                .contributingChunks( List.of( new RetrievedChunk( List.of( "h" ), "text of " + slug, 0.9, List.of() ) ) )
                .build();
    }

    private static BundleSection section( final String id, final String slug ) {
        return new BundleSection( id, slug, List.of( "h" ), "text of " + slug, 0.9,
                new CitationHandle( id, 2, List.of( "h" ), "text", "hash" ) );
    }

    private static PageDescriptor descriptor( final String id, final String slug ) {
        return new PageDescriptor( id, slug, slug, PageType.ARTICLE, null, List.of(), "s", Instant.EPOCH, false );
    }

    private ToolViews views( final Supplier< ApprovalViews > approvals ) {
        return KnowledgeMcpInitializer.toolViews( engine, pages, KnowledgeToolDeps.builder().structuralIndex( index )
                .ctxService( retrieval ).pageManager( pages ).briefingService( briefings )
                .referenceManager( () -> references ).approvalViews( approvals ) );
    }

    private Supplier< ApprovalViews > on() {
        return () -> new ApprovalViews( store, pages );
    }

    private static McpTool pick( final ToolViews views, final String name, final Scope scope ) {
        final McpSyncServerExchange exchange = mock( McpSyncServerExchange.class );
        when( exchange.transportContext() ).thenReturn( McpTransportContext.create( Map.of( com.wikantik.mcp.McpCallContext.KEY,
                new ApiKeyService.Record( 1, "hash", "jake", "label", scope, Instant.EPOCH, "jake", null, null, null,
                        false, null ) ) ) );
        return views.pick( name, CallerView.of( exchange ) );
    }

    private static Map< String, Object > arguments( final String tool, final String slug ) {
        return switch ( tool ) {
            case "read_pages" -> Map.of( "slugs", List.of( "PageA", "PageB" ) );
            case "get_page" -> Map.of( "slug", slug );
            case "retrieve_context" -> Map.of( "query", "q" );
            case "get_briefing" -> Map.of( "prompt", "q", "clusters", List.of( "a" ) );
            case "get_page_neighbors" -> Map.of( "slug", "Start" );
            default -> Map.of( "detail", true );
        };
    }

    private static String text( final McpSchema.CallToolResult result ) {
        return ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
    }

    private static String answer( final ToolViews views, final String tool, final Scope scope ) {
        return text( pick( views, tool, scope ).execute( arguments( tool, "PageA" ) ) );
    }

    /** The entries for the approved page and the page without a record in a JSON answer. */
    private static JsonObject[] entries( final String tool, final String answer ) {
        final JsonObject json = JsonParser.parseString( answer ).getAsJsonObject();
        final JsonArray list = switch ( tool ) {
            case "get_page_neighbors" -> json.getAsJsonArray( "outbound" );
            case "list_clusters" -> json.getAsJsonArray( "clusters" );
            default -> json.getAsJsonArray( "pages" );
        };
        final List< JsonObject > out = new ArrayList<>();
        for ( final JsonElement element : list ) {
            final JsonObject entry = element.getAsJsonObject();
            out.add( "list_clusters".equals( tool ) ? entry.getAsJsonObject( "hubPage" ) : entry );
        }
        return out.toArray( JsonObject[]::new );
    }

    @Test
    void aPageThatCarriesAnotherPagesIdDoesNotShowThatPagesApproval() {
        // A copy keeps the original's canonical_id; the body-state row stays with the original, PageA.
        final PageDescriptor a = descriptor( approvedId, "PageA" );
        final PageDescriptor twin = descriptor( approvedId, "PageTwin" );
        when( index.listClusters() ).thenReturn( List.of( new ClusterSummary( "a", a, 1, Instant.EPOCH ),
                new ClusterSummary( "b", twin, 1, Instant.EPOCH ) ) );
        when( index.getCluster( "b" ) ).thenReturn( Optional.of(
                new ClusterDetails( "b", twin, List.of( twin ), Map.of(), Instant.EPOCH ) ) );
        when( index.listPagesByFilter( any() ) ).thenReturn( List.of( a, twin ) );

        final JsonObject[] hubs = entries( "list_clusters", answer( views( on() ), "list_clusters", Scope.MCP_AGENT ) );
        assertTrue( hubs[ 0 ].has( "approval" ), hubs[ 0 ].toString() );
        assertFalse( hubs[ 1 ].has( "approval" ), "the copy shows the original's approval: " + hubs[ 1 ] );

        final JsonArray listed = JsonParser.parseString( text( pick( views( on() ), "list_pages_by_filter", Scope.MCP_AGENT )
                .execute( Map.of() ) ) ).getAsJsonObject().getAsJsonArray( "pages" );
        assertTrue( listed.get( 0 ).getAsJsonObject().has( "approval" ), listed.toString() );
        assertFalse( listed.get( 1 ).getAsJsonObject().has( "approval" ), "the copy shows the original's approval: " + listed );
    }

    @ParameterizedTest
    @CsvSource( { "read_pages,MCP_AGENT,true,true", "read_pages,MCP_READ,false,true",
            "retrieve_context,MCP_AGENT,true,true", "retrieve_context,MCP_READ,false,true",
            "get_page_neighbors,MCP_AGENT,true,false", "get_page_neighbors,MCP_READ,false,false",
            "list_clusters,MCP_AGENT,true,false", "list_clusters,MCP_READ,false,false",
            "get_page,MCP_AGENT,true,false", "get_page,MCP_READ,false,false" } )
    void aPageWithARecordCarriesItsStateAndAPageWithoutOneNothing( final String tool, final Scope scope,
                                                                    final boolean people, final boolean withText ) {
        final ToolViews views = views( on() );
        final JsonObject approved;
        final JsonObject plain;
        if ( "get_page".equals( tool ) ) {
            approved = JsonParser.parseString( answer( views, tool, scope ) ).getAsJsonObject();
            plain = JsonParser.parseString( text( pick( views, tool, scope ).execute( arguments( tool, "PageB" ) ) ) )
                    .getAsJsonObject();
        } else {
            final JsonObject[] both = entries( tool, answer( views, tool, scope ) );
            approved = both[ 0 ];
            plain = both[ 1 ];
        }

        final JsonObject approval = approved.getAsJsonObject( "approval" );
        assertNotNull( approval, approved.toString() );
        assertEquals( "changed_since_approval", approval.get( "state" ).getAsString() );
        assertEquals( 1, approval.get( "version" ).getAsInt() );
        assertEquals( AttestationFixture.ACTED_AT.toString(), approval.get( "at" ).getAsString() );
        assertEquals( people, approval.has( "by" ) );
        assertEquals( people, approval.has( "item" ) );
        assertFalse( approval.has( "url" ) );
        assertEquals( withText, approval.has( "changed" ), approval.toString() );
        if ( withText ) {
            assertEquals( "OLD-01", approval.getAsJsonArray( "changed" ).get( 0 ).getAsString() );
        }
        assertFalse( plain.has( "approval" ), plain.toString() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "read_pages", "retrieve_context" } )
    void theStateComesBeforeTheText( final String tool ) {
        final String answer = answer( views( on() ), tool, Scope.MCP_AGENT );

        final String textMember = "read_pages".equals( tool ) ? "\"content\"" : "text of PageA";
        assertTrue( answer.indexOf( "changed_since_approval" ) >= 0, answer );
        assertTrue( answer.indexOf( "changed_since_approval" ) < answer.indexOf( textMember ), answer );
    }

    @Test
    void anApprovedReadNamesTheApprovalBeforeTheApprovedText() {
        final ToolViews views = KnowledgeMcpInitializer.toolViews( engine, pages, KnowledgeToolDeps.builder()
                .ctxService( retrieval ).pageManager( pages ).approvalViews( on() ).attestations( () -> store ) );

        final String answer = text( pick( views, "read_pages", Scope.MCP_AGENT )
                .execute( Map.of( "slugs", List.of( "PageA" ), "approved", true ) ) );

        final JsonObject entry = JsonParser.parseString( answer ).getAsJsonObject().getAsJsonArray( "pages" )
                .get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "approval" ), answer );
        assertTrue( answer.indexOf( "\"approval\"" ) < answer.indexOf( "\"content\"" ), answer );
    }

    @ParameterizedTest
    @CsvSource( { "MCP_AGENT,true", "MCP_READ,false" } )
    void theBriefingSaysTheStateBeforeEachText( final Scope scope, final boolean people ) {
        final String md = answer( views( on() ), "get_briefing", scope );

        final int note = md.indexOf( "Design approval: changed_since_approval" );
        assertTrue( note > md.indexOf( "### PageA" ) && note < md.indexOf( "text of PageA" ), md );
        assertTrue( md.contains( "version 1, at " + AttestationFixture.ACTED_AT ), md );
        assertTrue( md.contains( "changed: OLD-01" ), md );
        assertEquals( people, md.contains( "by " + AttestationFixture.APPROVER ), md );
        assertEquals( people, md.contains( "item " + AttestationFixture.SOURCE_ITEM ), md );
        // The pointer line says it too, without naming what changed; the page without a record gets no note.
        final String pointer = md.lines().filter( l -> l.startsWith( "- **Title A**" ) ).findFirst().orElse( "" );
        assertTrue( pointer.contains( "design approval: changed_since_approval" ), md );
        assertFalse( pointer.contains( "OLD-01" ), pointer );
        assertFalse( md.lines().filter( l -> l.startsWith( "- **Title B**" ) ).findFirst().orElse( "" )
                .contains( "approval" ), md );
        assertFalse( md.substring( md.indexOf( "### PageB" ), md.indexOf( "text of PageB" ) ).contains( "approval" ), md );
    }

    @ParameterizedTest
    @ValueSource( strings = { "read_pages", "get_page", "retrieve_context", "get_briefing", "get_page_neighbors",
            "list_clusters" } )
    void oneCallReadsTheApprovalsOnce( final String tool ) {
        final AtomicInteger reads = new AtomicInteger();
        final ToolViews views = views( () -> {
            reads.incrementAndGet();
            return new ApprovalViews( store, pages );
        } );

        answer( views, tool, Scope.MCP_AGENT );

        assertEquals( 1, reads.get() );
    }

    @Test
    void offTheAnswersAreThoseOfToolsThatKnowNothingOfApprovals() {
        final ToolViews off = views( () -> KnowledgeMcpInitializer.approvalViews( engine, pages ) );
        final Map< String, McpTool > before = new LinkedHashMap<>();
        for ( final McpTool tool : List.of( new ReadPagesTool( pages, null ), new GetPageTool( retrieval ),
                new RetrieveContextTool( retrieval ),
                new GetBriefingTool( briefings, () -> null, () -> null, PageViewGate.ALLOW_ALL, index ),
                new GetPageNeighborsTool( index, () -> references, PageViewGate.ALLOW_ALL ),
                new ListClustersTool( index ) ) ) {
            before.put( tool.name(), tool );
        }
        for ( final String name : TOOLS ) {
            final String expected = text( before.get( name ).execute( arguments( name, "PageA" ) ) );
            final String actual = answer( off, name, Scope.MCP_AGENT );

            assertEquals( expected, actual, name );
            assertFalse( actual.contains( "approval" ), name );
        }
    }
}
