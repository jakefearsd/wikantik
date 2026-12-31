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
import com.wikantik.api.agent.ForAgentProjection;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.core.Session;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.BodyHashes;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The approval state on the page call, the projection and the bundle over HTTP (DPA-21), on an engine wired as at
 * boot with the feature on, and off.
 */
@RequiresPostgres
class ApprovalOnRestSurfacesTest {

    private static final String BODY = "Intro.\n\n### OLD-01: Cents\n\nOne.";

    private static TestEngine engine;
    private static String approved;
    private static String approvedId;
    private static String restrictedId;

    @BeforeAll
    static void start() throws Exception {
        AttestationFixture.truncate();
        engine = AttestationFixture.start( true );
        approvedId = AttestationFixture.newCanonicalId();
        approved = AttestationFixture.page( approvedId, BODY );
        engine.saveText( "RestApproved", approved );
        approve( approvedId, "RestApproved" );
        restrictedId = AttestationFixture.newCanonicalId();
        engine.saveText( "RestAdminEdit", AttestationFixture.page( restrictedId, "[{ALLOW view All}]\n[{ALLOW edit Admin}]\n\n" + BODY ) );
        approve( restrictedId, "RestAdminEdit" );
        engine.saveText( "RestNoRecord", AttestationFixture.page( AttestationFixture.newCanonicalId(), BODY ) );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    private static void approve( final String id, final String slug ) {
        final String stored = engine.getManager( PageManager.class ).getPureText( slug, PageProvider.LATEST_VERSION );
        AttestationFixture.approve( id, slug, 1, BodyHashes.bodyHash( stored ) );
    }

    private static HttpServletRequest request( final String path, final String sessionId ) {
        final HttpSession session = mock( HttpSession.class );
        when( session.getId() ).thenReturn( sessionId );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/" + path );
        when( request.getPathInfo() ).thenReturn( "/" + path );
        when( request.getSession() ).thenReturn( session );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );
        return request;
    }

    private static HttpServletRequest anonymous( final String path ) {
        return request( path, "anon-" + System.nanoTime() );
    }

    private static HttpServletRequest janne( final String path ) throws Exception {
        final HttpServletRequest request = request( path, "janne-" + System.nanoTime() );
        final Session session = SessionMonitor.getInstance( engine ).find( request.getSession() );
        assertTrue( engine.getManager( AuthenticationManager.class )
                .login( session, request, Users.JANNE, Users.JANNE_PASS ) );
        return request;
    }

    private interface Call {
        void into( HttpServletResponse response ) throws Exception;
    }

    private static String body( final Call call ) throws Exception {
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final StringWriter written = new StringWriter();
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        call.into( response );
        return written.toString();
    }

    private static JsonObject page( final HttpServletRequest request ) throws Exception {
        return JsonParser.parseString( body( r -> new PageResource( engine ).doGet( request, r ) ) ).getAsJsonObject();
    }

    @Test
    void anAnonymousReaderSeesStateVersionAndDateOnly() throws Exception {
        final JsonObject approval = page( anonymous( "RestApproved" ) ).getAsJsonObject( "approval" );

        assertEquals( "approved", approval.get( "state" ).getAsString() );
        assertEquals( 1, approval.get( "version" ).getAsInt() );
        assertEquals( AttestationFixture.ACTED_AT.toString(), approval.get( "at" ).getAsString() );
        assertEquals( java.util.Set.of( "state", "version", "at" ), approval.keySet() );
    }

    @Test
    void aSignedInReaderWhoMayEditSeesWhoApproved() throws Exception {
        final JsonObject approval = page( janne( "RestApproved" ) ).getAsJsonObject( "approval" );

        assertEquals( AttestationFixture.APPROVER, approval.get( "by" ).getAsString() );
        assertEquals( AttestationFixture.SOURCE_ITEM, approval.get( "item" ).getAsString() );
    }

    @Test
    void aSignedInReaderWhoMayNotEditDoesNot() throws Exception {
        final JsonObject answer = page( janne( "RestAdminEdit" ) );

        assertFalse( answer.getAsJsonObject( "permissions" ).get( "edit" ).getAsBoolean(), answer.toString() );
        assertEquals( java.util.Set.of( "state", "version", "at" ), answer.getAsJsonObject( "approval" ).keySet() );
    }

    @Test
    void aPageWithoutARecordCarriesNothingNew() throws Exception {
        assertFalse( page( anonymous( "RestNoRecord" ) ).has( "approval" ) );
    }

    @Test
    void theProjectionSaysAChangedPageBeforeItsText() throws Exception {
        final String id = AttestationFixture.newCanonicalId();
        engine.saveText( "RestChanged", AttestationFixture.page( id, BODY ) );
        approve( id, "RestChanged" );
        engine.saveText( "RestChanged", AttestationFixture.page( id, BODY.replace( "One.", "Two." ) ) );
        projection( id, "RestChanged" );
        final HttpServletRequest request = anonymous( "for-agent/" + id );
        when( request.getPathInfo() ).thenReturn( "/" + id );

        final String json = body( r -> new PageForAgentResource( engine ).doGet( request, r ) );

        final JsonObject data = JsonParser.parseString( json ).getAsJsonObject().getAsJsonObject( "data" );
        final JsonObject approval = data.getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", approval.get( "state" ).getAsString(), json );
        assertEquals( "OLD-01", approval.getAsJsonArray( "changed" ).get( 0 ).getAsString(), json );
        assertNull( approval.get( "by" ) );
        assertEquals( "approval", data.keySet().iterator().next() );
    }

    private static void projection( final String id, final String slug ) {
        final ForAgentProjectionService service = mock( ForAgentProjectionService.class );
        when( service.project( eq( id ), any() ) ).thenReturn( Optional.of( new ForAgentProjection( id, slug, slug,
                "article", null, null, null, null, null, null, "sum", null, null, null, null, null, null, false,
                null, null, false, null, null ) ) );
        engine.setManager( ForAgentProjectionService.class, service );
    }

    private static String bundle( final ApprovalViews views, final String id ) throws Exception {
        final BundleAssemblyService service = mock( BundleAssemblyService.class );
        final ContextBundle bundle = new ContextBundle( "q",
                List.of( new BundleSection( id, "RestApproved", List.of( "h" ), "the text", 0.9, null ) ),
                new BundleCoverage( 1, 1, -1.0, BundleCoverage.UNKNOWN ) );
        when( service.assemble( anyString(), any( RetrievalMode.class ) ) ).thenReturn( bundle );
        when( service.coverageFor( any(), any(), org.mockito.ArgumentMatchers.anyInt() ) ).thenReturn( bundle.coverage() );
        final BundleResource resource = new BundleResource( null ) {
            @Override protected BundleAssemblyService bundleService() { return service; }
            @Override protected ApprovalViews approvalViews() { return views; }
            @Override protected java.util.Set< String > filterViewable(
                    final HttpServletRequest r, final java.util.Collection< String > names ) {
                return new java.util.HashSet<>( names );
            }
        };
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getParameter( "q" ) ).thenReturn( "q" );
        return body( r -> resource.doGet( request, r ) );
    }

    @Test
    void theBundleNamesThePageBeforeItsSections() throws Exception {
        final ApprovalViews views = new ApprovalViews( engine.getManager( AttestationStore.class ),
                engine.getManager( PageManager.class ) );

        final String json = bundle( views, approvedId );

        final JsonObject answer = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject entry = answer.getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject();
        assertEquals( "approved", entry.getAsJsonObject( "approval" ).get( "state" ).getAsString(), json );
        assertNull( entry.getAsJsonObject( "approval" ).get( "by" ) );
        assertTrue( json.indexOf( "\"approval\"" ) < json.indexOf( "the text" ), json );
        final String unrecorded = AttestationFixture.newCanonicalId();
        final JsonObject without = JsonParser.parseString( bundle( null, approvedId ) ).getAsJsonObject();
        answer.remove( "pages" );
        assertEquals( without, answer, "the rest of the bundle is unchanged" );
        assertEquals( bundle( null, unrecorded ), bundle( views, unrecorded ),
                "a page without a record changes nothing" );
    }

    @Test
    void offThePageCallIsByteIdenticalAndReadsNothing() throws Exception {
        final TestEngine off = AttestationFixture.start( false );
        try {
            final String id = AttestationFixture.newCanonicalId();
            off.saveText( "RestOff", AttestationFixture.page( id, BODY ) );
            final HttpServletRequest request = anonymous( "RestOff" );
            final PageResource resource = new PageResource( off );
            assertNull( off.getManager( AttestationStore.class ), "no store, so no repository to read" );
            assertNull( RestApprovals.of( resource ) );
            final String before = body( r -> resource.doGet( request, r ) );

            AttestationFixture.approve( id, "RestOff", 1 );
            final String after = body( r -> resource.doGet( request, r ) );

            assertEquals( before, after );
            assertFalse( after.contains( "approval" ) );
        } finally {
            off.stop();
        }
    }
}
