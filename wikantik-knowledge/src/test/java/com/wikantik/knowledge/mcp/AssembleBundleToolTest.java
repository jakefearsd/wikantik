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
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleOptions;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.pagegraph.ClusterSummary;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.pagegraph.Sitemap;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AssembleBundleToolTest {

    private AssembleBundleTool tool;

    private static final ContextBundle FIXED_BUNDLE = new ContextBundle(
            "deploy",
            List.of( new BundleSection(
                    "01DEP", "DeployGuide", List.of( "Setup" ), "do x", 0.9,
                    new CitationHandle( "01DEP", 7, List.of( "Setup" ), "do x", "abc123" )
            ) )
    );

    @BeforeEach
    void setUp() {
        final BundleAssemblyService stub = query -> FIXED_BUNDLE;
        tool = new AssembleBundleTool( stub, () -> null );
    }

    @Test
    void execute_logsQuery_asAgentOnMcpSurface() {
        final QueryLogService qlog = mock( QueryLogService.class );
        final AssembleBundleTool t = new AssembleBundleTool( query -> FIXED_BUNDLE, () -> qlog );

        t.execute( Map.of( "query", "deploy" ) );

        // MCP is agent-by-construction; result_count = bundle section count. Coverage must be
        // recorded too -- see below.
        verify( qlog ).log( "deploy", ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, 1,
                BundleCoverage.UNKNOWN, null );
    }

    /**
     * The AGENT_GAP content-intelligence rule fires on "zero sections OR coverage in
     * {@code {weak, unknown}}", and MCP is the dominant agent surface. This tool previously called
     * the 4-arg log overload, so every MCP retrieval stored a NULL coverage and a bundle that
     * answered the question badly was indistinguishable from one that answered it well. Verified
     * against production: 37 of 52 logged retrievals in a 28-day window came through this surface,
     * every one with coverage NULL.
     */
    @Test
    void execute_recordsBundleCoverage_soAgentGapHasItsInput() {
        final QueryLogService qlog = mock( QueryLogService.class );
        final ContextBundle weak = new ContextBundle( "deploy", FIXED_BUNDLE.sections(),
                new BundleCoverage( 1, 1, 0.21, BundleCoverage.WEAK ) );
        final AssembleBundleTool t = new AssembleBundleTool( query -> weak, () -> qlog );

        t.execute( Map.of( "query", "deploy" ) );

        verify( qlog ).log( "deploy", ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, 1,
                BundleCoverage.WEAK, null );
    }

    @Test
    void execute_missingQuery_doesNotLog() {
        final QueryLogService qlog = mock( QueryLogService.class );
        final AssembleBundleTool t = new AssembleBundleTool( query -> FIXED_BUNDLE, () -> qlog );

        t.execute( Map.of() );

        verifyNoInteractions( qlog );
    }

    @Test
    void name_is_assemble_bundle() {
        assertEquals( "assemble_bundle", tool.name() );
        final McpSchema.Tool def = tool.definition();
        assertEquals( "assemble_bundle", def.name() );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "query" ) );
    }

    @Test
    void execute_returns_bundle_json() {
        final McpSchema.CallToolResult result = tool.execute( Map.of( "query", "deploy" ) );

        assertFalse( result.isError() );
        assertFalse( result.content().isEmpty() );

        final String json = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        final JsonObject body = JsonParser.parseString( json ).getAsJsonObject();

        assertEquals( "deploy", body.get( "query" ).getAsString() );
        final JsonObject section = body.getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject();
        assertEquals( "01DEP", section.get( "canonicalId" ).getAsString() );
        assertEquals( 7, section.getAsJsonObject( "citation" ).get( "version" ).getAsInt() );
    }

    @Test
    void missing_query_returns_error() {
        final McpSchema.CallToolResult result = tool.execute( Map.of() );
        assertTrue( result.isError(), "missing query must return isError = true" );
    }

    @Test
    void restrictedPageFilteredForGuest() {
        final ContextBundle bundleWithSecret = new ContextBundle( "q", List.of(
                new BundleSection( "01SEC", "Secret", List.of( "Setup" ), "TOP SECRET BODY", 0.99,
                        new CitationHandle( "01SEC", 1, List.of( "Setup" ), "TOP SECRET BODY", "abc" ) ),
                new BundleSection( "01PUB", "PublicPage", List.of( "Intro" ), "public content", 0.80,
                        new CitationHandle( "01PUB", 2, List.of( "Intro" ), "public content", "def" ) )
        ) );
        final BundleAssemblyService stub = query -> bundleWithSecret;
        final PageViewGate gate = slug -> !"Secret".equals( slug );
        final AssembleBundleTool t = new AssembleBundleTool( stub, () -> null, gate );

        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "q" ) );

        assertFalse( result.isError() );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertFalse( text.contains( "TOP SECRET BODY" ),
                "restricted page content must not leak through assemble_bundle" );
        assertTrue( text.contains( "public content" ),
                "non-restricted sections must still appear" );
    }

    /* ---------- mode argument ---------- */

    @Test
    void mode_dense_calls_assemble_with_DENSE() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.assemble( eq( "deploy" ), eq( RetrievalMode.DENSE ) ) ).thenReturn( FIXED_BUNDLE );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "deploy", "mode", "dense" ) );

        assertFalse( result.isError() );
        verify( svc ).assemble( "deploy", RetrievalMode.DENSE );
    }

    @Test
    void missing_mode_calls_assemble_with_HYBRID() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.assemble( eq( "deploy" ), eq( RetrievalMode.HYBRID ) ) ).thenReturn( FIXED_BUNDLE );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "deploy" ) );   // no mode key

        assertFalse( result.isError() );
        verify( svc ).assemble( "deploy", RetrievalMode.HYBRID );
    }

    @Test
    void bogus_mode_returns_error_result_and_no_assemble_call() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "deploy", "mode", "bogus" ) );

        assertTrue( result.isError(), "invalid mode must return isError = true" );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "hybrid" ) && text.contains( "dense" ) && text.contains( "lexical" ),
                "error must list valid mode values; got: " + text );
        verifyNoInteractions( svc );
    }

    @Test
    void serializesCoverageBlock() {
        // Three viewable sections so the strong coverage survives the >=3 floor check in recount.
        final List< BundleSection > three = List.of(
                new BundleSection( "01DEP", "DeployGuide", List.of( "Setup" ), "do x", 0.9,
                        new CitationHandle( "01DEP", 7, List.of( "Setup" ), "do x", "abc123" ) ),
                new BundleSection( "02CFG", "Config", List.of( "Setup" ), "config y", 0.85,
                        new CitationHandle( "02CFG", 1, List.of( "Setup" ), "config y", "def456" ) ),
                new BundleSection( "03RUN", "Runbook", List.of( "Run" ), "run z", 0.80,
                        new CitationHandle( "03RUN", 2, List.of( "Run" ), "run z", "ghi789" ) )
        );
        final BundleCoverage cov = new BundleCoverage( 3, 3, 0.82, BundleCoverage.STRONG );
        final ContextBundle withCoverage = new ContextBundle( "deploy", three, cov );
        final BundleAssemblyService stub = query -> withCoverage;
        final AssembleBundleTool t = new AssembleBundleTool( stub, () -> null );

        final McpSchema.CallToolResult res = t.execute( Map.of( "query", "deploy" ) );
        final String json = ( (McpSchema.TextContent) res.content().get( 0 ) ).text();
        final JsonObject obj = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject coverage = obj.getAsJsonObject( "coverage" );
        assertEquals( "strong", coverage.get( "confidence" ).getAsString() );
        assertEquals( 0.82, coverage.get( "topSimilarity" ).getAsDouble(), 1e-9 );
        assertEquals( 3, coverage.get( "sectionCount" ).getAsInt() );
    }

    /* ---------- compact shape ---------- */

    private static JsonObject bodyOf( final McpSchema.CallToolResult result ) {
        return JsonParser.parseString( ( (McpSchema.TextContent) result.content().get( 0 ) ).text() ).getAsJsonObject();
    }

    private static BundleSection section( final String id, final String slug, final String text, final String span, final double score ) {
        return new BundleSection( id, slug, List.of( "H" ), text, score,
                new CitationHandle( id, 3, List.of( "H" ), span, "sha-" + id ), "/wiki/" + slug );
    }

    @Test
    void compactShape_omitsSpanWhenEqualToText_andDropsDuplicatedCitationFields() {
        final ContextBundle b = new ContextBundle( "q", List.of( section( "01A", "PageA", "same", "same", 0.123456 ) ) );
        final AssembleBundleTool t = new AssembleBundleTool( q -> b, () -> null );

        final JsonObject s = bodyOf( t.execute( Map.of( "query", "q" ) ) ).getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject();

        final JsonObject cit = s.getAsJsonObject( "citation" );
        assertFalse( cit.has( "span" ), "span equal to text must be omitted" );
        assertFalse( cit.has( "canonicalId" ) );
        assertFalse( cit.has( "headingPath" ) );
        assertEquals( 3, cit.get( "version" ).getAsInt() );
        assertEquals( "sha-01A", cit.get( "spanSha256" ).getAsString() );
        assertEquals( "01A", s.get( "canonicalId" ).getAsString() );
        assertEquals( "PageA", s.get( "slug" ).getAsString() );
        assertEquals( "H", s.getAsJsonArray( "headingPath" ).get( 0 ).getAsString() );
        assertEquals( "/wiki/PageA", s.get( "url" ).getAsString() );
        assertEquals( 0.123, s.get( "score" ).getAsDouble(), 1e-12, "score rounded to 3 decimals" );
    }

    @Test
    void compactShape_keepsSpanWhenDifferentFromText() {
        final ContextBundle b = new ContextBundle( "q", List.of( section( "01A", "PageA", "shown 42", "stored {$x}", 0.5 ) ) );
        final AssembleBundleTool t = new AssembleBundleTool( q -> b, () -> null );

        final JsonObject cit = bodyOf( t.execute( Map.of( "query", "q" ) ) ).getAsJsonArray( "sections" )
                .get( 0 ).getAsJsonObject().getAsJsonObject( "citation" );

        assertEquals( "stored {$x}", cit.get( "span" ).getAsString() );
    }

    /* ---------- maxSections ---------- */

    @Test
    void maxSections_isPassedToTheService() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.coverageFor( any(), any() ) ).thenCallRealMethod();
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( FIXED_BUNDLE );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        assertFalse( t.execute( Map.of( "query", "q", "maxSections", 5 ) ).isError() );
        assertFalse( t.execute( Map.of( "query", "q", "maxSections", 5.0 ) ).isError() );

        verify( svc, org.mockito.Mockito.times( 2 ) ).assemble( "q", new BundleOptions( RetrievalMode.HYBRID, 5 ) );
    }

    @Test
    void maxSections_outOfRangeOrNonInteger_isRefusedWithTheRange() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        for ( final Object bad : new Object[] { 0, 13, -1, "abc", 2.5 } ) {
            final McpSchema.CallToolResult r = t.execute( Map.of( "query", "q", "maxSections", bad ) );
            assertTrue( r.isError(), "maxSections=" + bad + " must be refused" );
            assertTrue( ( (McpSchema.TextContent) r.content().get( 0 ) ).text().contains( "1 to 12" ),
                    "error must name the range" );
        }
        verifyNoInteractions( svc );
    }

    /* ---------- clusters ---------- */

    private static PageDescriptor page( final String slug, final String... clusters ) {
        return new PageDescriptor( "ID" + slug, slug, slug, PageType.ARTICLE, null, List.of( clusters ), List.of(), null,
                Instant.EPOCH, false );
    }

    private static StructuralIndexService index() {
        final StructuralIndexService idx = mock( StructuralIndexService.class );
        when( idx.listClusters() ).thenReturn( List.of(
                new ClusterSummary( "ml", null, 2, null ),
                new ClusterSummary( "ml/mlops", null, 1, null ),
                new ClusterSummary( "ml-ops", null, 1, null ),
                new ClusterSummary( "ops", null, 1, null ) ) );
        when( idx.sitemap() ).thenReturn( new Sitemap( List.of(
                page( "InMl", "ml" ), page( "InMlops", "ml/mlops" ), page( "InMlDash", "ml-ops" ),
                page( "InOps", "ops" ), page( "Multi", "ops", "ml" ) ), 5, Instant.EPOCH ) );
        return idx;
    }

    private static ContextBundle pool() {
        return new ContextBundle( "q", List.of(
                section( "1", "InOps", "t1", "t1", 0.9 ), section( "2", "InMl", "t2", "t2", 0.8 ),
                section( "3", "InMlDash", "t3", "t3", 0.7 ), section( "4", "InMlops", "t4", "t4", 0.6 ),
                section( "5", "Multi", "t5", "t5", 0.5 ), section( "6", "NoCluster", "t6", "t6", 0.4 ) ),
                new BundleCoverage( 6, 6, 0.9, BundleCoverage.STRONG ) );
    }

    @Test
    void clusters_keepsMembersAndSubClusterMembers_dropsOthers_neverByStringPrefix() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.coverageFor( any(), any() ) ).thenCallRealMethod();
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( pool() );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null, PageViewGate.ALLOW_ALL, index() );

        final JsonObject body = bodyOf( t.execute( Map.of( "query", "q", "clusters", List.of( "ml" ) ) ) );

        final List< String > slugs = new java.util.ArrayList<>();
        body.getAsJsonArray( "sections" ).forEach( e -> slugs.add( e.getAsJsonObject().get( "slug" ).getAsString() ) );
        assertEquals( List.of( "InMl", "InMlops", "Multi" ), slugs, "ml-ops (string prefix) and unclustered must be dropped" );
        final JsonObject scope = body.getAsJsonObject( "scope" );
        assertEquals( "ml", scope.getAsJsonArray( "clusters" ).get( 0 ).getAsString() );
        assertEquals( 3, scope.get( "outOfScopeDropped" ).getAsInt() );
        assertEquals( 3, body.getAsJsonObject( "coverage" ).get( "sectionCount" ).getAsInt(), "coverage recounted" );
    }

    @Test
    void clusters_coverageComesFromCoverageFor_notFromTheUnscopedOriginal() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( pool() );
        when( svc.coverageFor( any(), any() ) )
                .thenReturn( new BundleCoverage( 3, 3, 0.545, BundleCoverage.PARTIAL ) );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null, PageViewGate.ALLOW_ALL, index() );

        final JsonObject cov = bodyOf( t.execute( Map.of( "query", "q", "clusters", List.of( "ml" ) ) ) )
                .getAsJsonObject( "coverage" );

        assertEquals( "partial", cov.get( "confidence" ).getAsString() );
        assertEquals( 0.545, cov.get( "topSimilarity" ).getAsDouble(), 1e-9 );
        verify( svc ).coverageFor( eq( pool().coverage() ), argThat( l -> l.size() == 3 ) );
    }

    @Test
    void unscoped_rescoresFromKeptSections() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.assemble( eq( "deploy" ), eq( RetrievalMode.DENSE ) ) ).thenReturn( FIXED_BUNDLE );
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        final JsonObject cov = bodyOf( t.execute( Map.of( "query", "deploy", "mode", "dense" ) ) )
                .getAsJsonObject( "coverage" );

        assertEquals( FIXED_BUNDLE.coverage().topSimilarity(), cov.get( "topSimilarity" ).getAsDouble(), 1e-9 );
        verify( svc ).coverageFor( eq( FIXED_BUNDLE.coverage() ), any(), eq( Integer.MAX_VALUE ) );
    }

    @Test
    void maxSectionsOne_overAStrongServiceBundle_keepsStrong() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        final ContextBundle one = new ContextBundle( "q", FIXED_BUNDLE.sections(),
                new BundleCoverage( 1, 1, 0.77, BundleCoverage.STRONG ) );
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( one );
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null );

        final JsonObject cov = bodyOf( t.execute( Map.of( "query", "q", "maxSections", 1 ) ) )
                .getAsJsonObject( "coverage" );

        assertEquals( "strong", cov.get( "confidence" ).getAsString() );
    }

    @Test
    void clusterScopeKeepingTwoOfTwelveWanted_isPartial() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.coverageFor( any(), any() ) ).thenCallRealMethod();
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( pool() );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null, PageViewGate.ALLOW_ALL, index() );

        final JsonObject cov = bodyOf( t.execute( Map.of( "query", "q", "clusters", List.of( "ops" ), "maxSections", 12 ) ) )
                .getAsJsonObject( "coverage" );

        assertEquals( 2, cov.get( "sectionCount" ).getAsInt() );
        assertEquals( "partial", cov.get( "confidence" ).getAsString() );
    }

    @Test
    void clusters_requestsALargerPool_thenCutsToMaxSections() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.coverageFor( any(), any() ) ).thenCallRealMethod();
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( pool() );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null, PageViewGate.ALLOW_ALL, index() );

        final JsonObject body = bodyOf( t.execute( Map.of( "query", "q", "clusters", List.of( "ml" ), "maxSections", 2 ) ) );

        verify( svc ).assemble( "q", new BundleOptions( RetrievalMode.HYBRID, 40 ) );
        assertEquals( 2, body.getAsJsonArray( "sections" ).size() );
        assertEquals( 3, body.getAsJsonObject( "scope" ).get( "outOfScopeDropped" ).getAsInt(),
                "dropped counts out-of-scope sections only, not those cut for maxSections" );
    }

    @Test
    void clusters_unknownName_isRefusedAndPointsToListClusters() {
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> null, PageViewGate.ALLOW_ALL, index() );

        final McpSchema.CallToolResult r = t.execute( Map.of( "query", "q", "clusters", List.of( "ml", "nope" ) ) );

        assertTrue( r.isError() );
        final String text = ( (McpSchema.TextContent) r.content().get( 0 ) ).text();
        assertTrue( text.contains( "nope" ) && text.contains( "list_clusters" ), text );
        verifyNoInteractions( svc );
    }

    @Test
    void clusters_nothingLeft_isNotAnError_andLogsFinalCount() {
        final QueryLogService qlog = mock( QueryLogService.class );
        final BundleAssemblyService svc = mock( BundleAssemblyService.class );
        when( svc.coverageFor( any(), any() ) ).thenCallRealMethod();
        when( svc.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        when( svc.assemble( eq( "q" ), any( BundleOptions.class ) ) ).thenReturn( pool() );
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> qlog, PageViewGate.ALLOW_ALL, index() );

        final McpSchema.CallToolResult r = t.execute( Map.of( "query", "q", "clusters", List.of( "ml/mlops" ) ) );
        assertFalse( r.isError() );
        assertEquals( 1, bodyOf( r ).getAsJsonArray( "sections" ).size() );

        final McpSchema.CallToolResult none = t.execute( Map.of( "query", "q", "clusters", List.of( "ops" ), "maxSections", 1 ) );
        assertEquals( 1, bodyOf( none ).getAsJsonArray( "sections" ).size() );

        final BundleAssemblyService empty = mock( BundleAssemblyService.class );
        when( empty.coverageFor( any(), any() ) ).thenCallRealMethod();
        when( empty.coverageFor( any(), any(), anyInt() ) ).thenCallRealMethod();
        when( empty.assemble( eq( "q" ), any( BundleOptions.class ) ) )
                .thenReturn( new ContextBundle( "q", List.of( section( "6", "NoCluster", "t", "t", 0.4 ) ),
                        new BundleCoverage( 1, 1, 0.4, BundleCoverage.WEAK ) ) );
        final AssembleBundleTool t2 = new AssembleBundleTool( empty, () -> qlog, PageViewGate.ALLOW_ALL, index() );
        final JsonObject body = bodyOf( t2.execute( Map.of( "query", "q", "clusters", List.of( "ml" ) ) ) );
        assertEquals( 0, body.getAsJsonArray( "sections" ).size() );
        assertEquals( 1, body.getAsJsonObject( "scope" ).get( "outOfScopeDropped" ).getAsInt() );
        verify( qlog ).log( "q", ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, 0, BundleCoverage.WEAK, null );
    }

    @Test
    void clusters_withoutAnIndex_isRefused() {
        final AssembleBundleTool t = new AssembleBundleTool( q -> FIXED_BUNDLE, () -> null );
        assertTrue( t.execute( Map.of( "query", "q", "clusters", List.of( "ml" ) ) ).isError() );
    }

    @Test
    void definition_describesTheNewParametersAndShape() {
        final McpSchema.Tool def = tool.definition();
        assertTrue( ToolSchemas.properties( def.inputSchema() ).containsKey( "maxSections" ) );
        assertTrue( ToolSchemas.properties( def.inputSchema() ).containsKey( "clusters" ) );
        assertTrue( def.description().contains( "citation.span" ), def.description() );
        assertTrue( def.description().contains( "maxSections" ) && def.description().contains( "clusters" ) );
        assertTrue( def.description().endsWith( "read_pages with heading returns the whole section." ), def.description() );
    }

    /** A service whose coverage is recomputed from the returned sections, as the production one does. */
    private static BundleAssemblyService recomputingService( final ContextBundle bundle ) {
        return new BundleAssemblyService() {
            @Override public ContextBundle assemble( final String query ) { return bundle; }
            @Override public ContextBundle assemble( final String query, final RetrievalMode mode ) { return bundle; }
            @Override public BundleCoverage coverageFor( final BundleCoverage original, final List< BundleSection > sections,
                                                         final int requestedMax ) {
                final double top = sections.stream().mapToDouble( BundleSection::score ).max().orElse( 0.0 );
                final String confidence = sections.isEmpty() ? BundleCoverage.WEAK
                        : top >= 0.55 && ( sections.size() >= 3 || sections.size() == requestedMax ) ? BundleCoverage.STRONG
                        : top >= 0.40 ? BundleCoverage.PARTIAL : BundleCoverage.WEAK;
                return new BundleCoverage( sections.size(), BundleCoverage.distinctPages( sections ), top, confidence );
            }
        };
    }

    @Test
    void lexicalBundleIsLoggedWithNullCoverage_hybridKeepsItsConfidence() {
        final QueryLogService qlog = mock( QueryLogService.class );
        final List< BundleSection > three = List.of( section( "01A", "PageA", "a", "a", 0.9 ),
                section( "01B", "PageB", "b", "b", 0.8 ), section( "01C", "PageC", "c", "c", 0.7 ) );
        final ContextBundle strong = new ContextBundle( "deploy", three,
                new BundleCoverage( 3, 3, 0.9, BundleCoverage.STRONG ) );
        final ContextBundle lexical = new ContextBundle( "deploy", FIXED_BUNDLE.sections(),
                new BundleCoverage( 1, 1, -1.0, BundleCoverage.UNKNOWN ) );
        final BundleAssemblyService svc = new BundleAssemblyService() {
            @Override public ContextBundle assemble( final String query ) { return strong; }
            @Override public ContextBundle assemble( final String query, final RetrievalMode mode ) {
                return mode == RetrievalMode.LEXICAL ? lexical : strong;
            }
        };
        final AssembleBundleTool t = new AssembleBundleTool( svc, () -> qlog );

        t.execute( Map.of( "query", "deploy", "mode", "lexical" ) );
        verify( qlog ).log( "deploy", ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, 1, null, null );

        t.execute( Map.of( "query", "deploy" ) );
        verify( qlog ).log( "deploy", ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, 3, "strong", null );
    }

    @Test
    void aHiddenSectionDoesNotLiftTheCoverageOfTheVisibleOnes() {
        final List< BundleSection > all = List.of(
                section( "01H", "Hidden", "h", "h", 0.82 ),
                section( "01A", "VisA", "a", "a", 0.50 ),
                section( "01B", "VisB", "b", "b", 0.50 ),
                section( "01C", "VisC", "c", "c", 0.50 ) );
        final ContextBundle bundle = new ContextBundle( "q", all, new BundleCoverage( 4, 4, 0.82, BundleCoverage.STRONG ) );
        final AssembleBundleTool t = new AssembleBundleTool( recomputingService( bundle ), () -> null,
                slug -> !"Hidden".equals( slug ) );

        final JsonObject cov = bodyOf( t.execute( Map.of( "query", "q" ) ) ).getAsJsonObject( "coverage" );

        assertEquals( 0.5, cov.get( "topSimilarity" ).getAsDouble(), 1e-9 );
        assertEquals( "partial", cov.get( "confidence" ).getAsString() );
        assertEquals( 3, cov.get( "sectionCount" ).getAsInt() );
    }
}
