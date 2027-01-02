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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.auth.apikeys.ApiKeyService.ServiceIdentity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What a program whose record is limited to one page type (SA-125) gets from the two reads it may make. */
class ProgramPageLimitTest {

    private static final String RUNBOOK = "---\ntype: runbook\ncluster: ops\n---\nRunbook body.\n";

    private static TestEngine engine;

    @BeforeAll
    static void pages() throws Exception {
        engine = TestEngine.build( with( "wikantik.access.privateClusters", "secret-lab" ) );
        engine.saveText( "LimRunbook", RUNBOOK );
        engine.saveText( "LimArticle", "---\ntype: article\ncluster: ops\n---\nArticle body.\n" );
        engine.saveText( "LimHub", "---\ntype: hub\ncluster: ops\n---\nHub body.\n" );
        engine.saveText( "LimUntyped", "Untyped body.\n" );
        engine.saveText( "LimBroken", "---\ntype: [runbook\n---\nBroken body.\n" );
        engine.saveText( "LimListed", "---\ntype: [runbook]\n---\nListed body.\n" );
        engine.saveText( "LimLockedArticle", "---\ntype: article\n---\n[{ALLOW view Admin}]\n\nLocked body.\n" );
        engine.saveText( "LimLockedRunbook", "---\ntype: runbook\n---\n[{ALLOW view Admin}]\n\nLocked body.\n" );
        engine.saveText( "LimSecretRunbook", "---\ntype: runbook\ncluster: secret-lab\n---\nSecret steps.\n" );
        engine.saveText( "LimSecretNote", "---\ntype: article\ncluster: secret-lab\n---\nSecret note.\n" );
        engine.saveText( "LimHost", "---\ntype: runbook\n---\nHost.\n\n[{InsertPage page='LimSecretNote'}]()\n" );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    private static ApiKeyService.Record program( final Scope scope, final String pageType ) {
        return new ApiKeyService.Record( 7, null, "alice", "svc-wikantikoncall", scope, Instant.EPOCH, "admin", null, null, null, false,
                new ApiKeyService.Service( new ServiceIdentity( "https://auth.example.com", "sub-1" ), pageType ) );
    }

    private static ApiKeyService.Record oncall() {
        return program( Scope.MCP_READ, "runbook" );
    }

    /** Status (200 unless set) and body, the page's name written as NAME so two pages' answers can be compared. */
    private record Answer( int status, String body ) {
        JsonObject json() {
            return JsonParser.parseString( body ).getAsJsonObject();
        }
    }

    private static Answer get( final ApiKeyService.Record caller, final String name, final String version, final boolean render )
            throws Exception {
        final HttpServletRequest plain = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/" + name );
        doReturn( "/" + name ).when( plain ).getPathInfo();
        doReturn( version ).when( plain ).getParameter( "version" );
        doReturn( render ? "true" : null ).when( plain ).getParameter( "render" );
        final StringWriter body = new StringWriter();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        doReturn( new PrintWriter( body ) ).when( response ).getWriter();
        final int[] status = { 200 };
        doAnswer( call -> status[ 0 ] = call.getArgument( 0 ) ).when( response ).setStatus( anyInt() );
        new PageResource( engine ).doGet( new ApiKeyRequests.KeyRequest( plain, caller ), response );
        return new Answer( status[ 0 ], body.toString().replace( name, "NAME" ) );
    }

    private static Answer get( final String name ) throws Exception {
        return get( oncall(), name, null, false );
    }

    @Test
    void aPageOfTheNamedTypeIsRead() throws Exception {
        final Answer answer = get( "LimRunbook" );
        assertEquals( 200, answer.status(), answer.body() );
        assertTrue( answer.json().get( "content" ).getAsString().contains( "Runbook body." ) );
    }

    /** Another type, no type, an unreadable type, a locked page of another type and other spellings of a name. */
    @ParameterizedTest
    @ValueSource( strings = { "LimArticle", "LimHub", "LimUntyped", "LimBroken", "LimListed", "LimLockedArticle", "LimSecretNote",
            "LimRunbooks", "limrunbook" } )
    void everythingElseIsAMissingPage( final String name ) throws Exception {
        final Answer missing = get( "LimNoSuchPage" );
        assertEquals( 404, missing.status(), missing.body() );
        assertEquals( missing, get( name ) );
        assertEquals( get( oncall(), "LimNoSuchPage", "1", false ), get( oncall(), name, "1", false ) );
        assertEquals( missing, get( oncall(), name, null, true ) );
    }

    @Test
    void theAccessRulesStillApply() throws Exception {
        assertEquals( 403, get( "LimLockedRunbook" ).status() );
        assertEquals( get( "LimNoSuchPage" ), get( "LimSecretRunbook" ), "a private cluster stays closed to mcp_read" );
        assertEquals( 200, get( program( Scope.MCP_AGENT, "runbook" ), "LimSecretRunbook", null, false ).status() );
    }

    @Test
    void aProgramWithoutALimitReadsAsBefore() throws Exception {
        assertEquals( 200, get( program( Scope.MCP_READ, null ), "LimArticle", null, false ).status() );
        assertEquals( 403, get( program( Scope.MCP_READ, null ), "LimLockedArticle", null, false ).status() );
    }

    @Test
    void aTypeThisBuildDoesNotKnowOpensNothing() throws Exception {
        for ( final String stored : new String[] { "unknown", "recipe", "" } ) {
            assertEquals( 404, get( program( Scope.MCP_READ, stored ), "LimUntyped", null, false ).status(), stored );
            assertEquals( 404, get( program( Scope.MCP_READ, stored ), "LimRunbook", null, false ).status(), stored );
        }
    }

    /** The type is the page's current one: at once after a save, and for its old versions too. */
    @Test
    void aSaveIsSeenAtOnce() throws Exception {
        engine.saveText( "LimRetyped", "---\ntype: article\n---\nBefore.\n" );
        assertEquals( 404, get( "LimRetyped" ).status() );
        engine.saveText( "LimRetyped", "---\ntype: runbook\n---\nAfter.\n" );
        assertEquals( 200, get( "LimRetyped" ).status() );
        assertEquals( 200, get( oncall(), "LimRetyped", "1", false ).status() );
        engine.saveText( "LimRetyped", "---\ntype: article\n---\nAgain.\n" );
        assertEquals( 404, get( "LimRetyped" ).status() );
        assertEquals( 404, get( oncall(), "LimRetyped", "2", false ).status() );
        engine.deleteQuietly( "LimRetyped" );
    }

    /** The cluster's hub is no runbook: it is not named, and only the runbooks are counted. */
    @Test
    void theClusterStatusNamesAndCountsOnlyWhatTheProgramMayRead() throws Exception {
        final StructuralIndexService index = mock( StructuralIndexService.class );
        when( index.getCluster( "ops" ) ).thenReturn( java.util.Optional.of( new com.wikantik.api.pagegraph.ClusterDetails( "ops",
                descriptor( "LimHub", PageType.HUB ), List.of( descriptor( "LimRunbook", PageType.RUNBOOK ),
                        descriptor( "LimArticle", PageType.ARTICLE ) ), java.util.Map.of(), Instant.EPOCH ) ) );
        withIndex( index, () -> {
            final JsonObject cluster = get( "LimRunbook" ).json().getAsJsonObject( "cluster_status" );
            assertFalse( cluster.has( "hub_slug" ), cluster.toString() );
            assertEquals( 1, cluster.get( "member_count" ).getAsInt() );
        } );
    }

    /** The type of the list is the page's current one, whatever the structural index still says. */
    @Test
    void theListHoldsOnlyTheNamedType() throws Exception {
        final StructuralIndexService index = mock( StructuralIndexService.class );
        final List< PageDescriptor > all = new ArrayList<>();
        for ( final String name : new String[] { "LimRunbook", "LimArticle", "LimHub", "LimUntyped", "LimLockedArticle",
                "LimLockedRunbook", "LimSecretRunbook", "LimGone" } ) {
            all.add( descriptor( name, PageType.RUNBOOK ) );   // an index that lags behind
        }
        when( index.listPagesByFilter( any() ) ).thenReturn( all );
        withIndex( index, () -> {
            final HttpServletRequest plain = HttpMockFactory.createIsolatedHttpRequest( "/api/structure/pages" );
            doReturn( "/pages" ).when( plain ).getPathInfo();
            final StringWriter body = new StringWriter();
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            doReturn( new PrintWriter( body ) ).when( response ).getWriter();
            new StructureResource( engine ).doGet( new ApiKeyRequests.KeyRequest( plain, oncall() ), response );
            verify( response ).setStatus( 200 );
            final JsonObject data = JsonParser.parseString( body.toString() ).getAsJsonObject().getAsJsonObject( "data" );
            assertEquals( 1, data.get( "total" ).getAsInt(), body.toString() );
            assertEquals( "LimRunbook", data.getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject().get( "slug" ).getAsString() );
        } );
    }

    @Test
    void theOtherPermissionQuestionsAgree() throws Exception {
        final RestServletBase resource = new PageResource( engine );
        final HttpServletRequest request = new ApiKeyRequests.KeyRequest(
                HttpMockFactory.createIsolatedHttpRequest( "/api/pages/x" ), oncall() );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        assertFalse( resource.hasPagePermission( request, "LimArticle", "view" ) );
        assertFalse( resource.checkPagePermission( request, response, "LimArticle", "view" ) );
        verify( response ).setStatus( 404 );
        assertEquals( Set.of( "LimRunbook" ), resource.filterViewable( request, List.of( "LimRunbook", "LimArticle" ) ) );
    }

    /** A drawn page is drawn as for a guest: a program that sees private clusters gets no private page through it. */
    @Test
    void aDrawnPageHoldsNoOtherPrivatePage() throws Exception {
        final Answer limited = get( program( Scope.MCP_AGENT, "runbook" ), "LimHost", null, true );
        final String html = limited.json().get( "contentHtml" ).getAsString();
        assertTrue( html.contains( "Host." ), html );
        assertFalse( html.contains( "Secret note." ), html );
        assertTrue( get( program( Scope.MCP_AGENT, null ), "LimHost", null, true ).json().get( "contentHtml" ).getAsString()
                .contains( "Secret note." ), "the positive control" );
        assertTrue( get( program( Scope.MCP_AGENT, "runbook" ), "LimSecretRunbook", null, true ).json().get( "contentHtml" )
                .getAsString().contains( "Secret steps." ) );
    }

    private static PageDescriptor descriptor( final String name, final PageType type ) {
        return new PageDescriptor( "ID" + name, name, name, type, "ops", List.of(), null, Instant.EPOCH, false );
    }

    private interface Reading {
        void run() throws Exception;
    }

    private static void withIndex( final StructuralIndexService index, final Reading reading ) throws Exception {
        final StructuralIndexService before = engine.getManager( StructuralIndexService.class );
        engine.setManager( StructuralIndexService.class, index );
        try {
            reading.run();
        } finally {
            engine.setManager( StructuralIndexService.class, before );
        }
    }
}
