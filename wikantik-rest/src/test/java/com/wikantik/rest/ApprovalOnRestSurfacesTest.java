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
import com.google.gson.JsonElement;
import com.wikantik.api.briefing.BriefingAssemblyService;
import com.wikantik.api.briefing.BriefingRequest;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import java.time.Instant;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The approval state on the page call, the projection, the bundle, the briefing and the page descriptors over HTTP (DPA-21), on an engine wired as at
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
        return bundle( views, id, "RestApproved" );
    }

    private static String bundle( final ApprovalViews views, final String id, final String slug ) throws Exception {
        final BundleAssemblyService service = mock( BundleAssemblyService.class );
        final ContextBundle bundle = new ContextBundle( "q",
                List.of( new BundleSection( id, slug, List.of( "h" ), "the text", 0.9, null ) ),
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
        assertEquals( bundle( null, unrecorded, "RestUnrecorded" ), bundle( views, unrecorded, "RestUnrecorded" ),
                "a page without a record changes nothing" );
        assertEquals( bundle( null, approvedId, "RestTwin" ), bundle( views, approvedId, "RestTwin" ),
                "a copy that carries the approved page's id shows nothing of that page" );
    }

    /** A hub and one article of a cluster; the article is approved, and changed afterwards. Returns the article's id. */
    private static String clusterPages( final TestEngine wiki, final String cluster ) throws Exception {
        final String hubId = AttestationFixture.newCanonicalId();
        wiki.saveText( cluster + "Hub", "---\ncanonical_id: " + hubId + "\ntype: hub\ncluster: " + cluster
                + "\nsummary: hub\n---\n\n" + BODY + "\n" );
        final String id = AttestationFixture.newCanonicalId();
        wiki.saveText( cluster + "Page", "---\ncanonical_id: " + id + "\ncluster: " + cluster
                + "\nsummary: page\n---\n\n" + BODY + "\n" );
        return id;
    }

    private static JsonObject data( final TestEngine wiki, final String path ) throws Exception {
        final HttpServletRequest request = anonymous( "x" );
        when( request.getPathInfo() ).thenReturn( path.substring( path.indexOf( ':' ) + 1 ) );
        return JsonParser.parseString( body( r -> {
            if ( path.startsWith( "by-id:" ) ) {
                new PageByIdResource( wiki ).doGet( request, r );
            } else {
                new StructureResource( wiki ).doGet( request, r );
            }
        } ) ).getAsJsonObject().getAsJsonObject( "data" );
    }

    /** The descriptor with this id anywhere in {@code element}. */
    private static JsonObject descriptor( final JsonElement element, final String id ) {
        if ( element.isJsonObject() && element.getAsJsonObject().has( "id" )
                && id.equals( element.getAsJsonObject().get( "id" ).getAsString() ) ) {
            return element.getAsJsonObject();
        }
        final Iterable< JsonElement > children = element.isJsonArray() ? element.getAsJsonArray()
                : element.isJsonObject() ? element.getAsJsonObject().asMap().values() : List.of();
        for ( final JsonElement child : children ) {
            final JsonObject found = descriptor( child, id );
            if ( found != null ) {
                return found;
            }
        }
        return null;
    }

    @Test
    void everyPageDescriptorCarriesTheStateWithoutPeople() throws Exception {
        final String id = clusterPages( engine, "restcluster" );
        approve( id, "restclusterPage" );
        final String hubId = data( engine, "structure:/clusters/restcluster" ).getAsJsonObject( "hub_page" )
                .get( "id" ).getAsString();

        for ( final String path : List.of( "by-id:/" + id, "structure:/pages", "structure:/sitemap",
                "structure:/clusters/restcluster" ) ) {
            final JsonObject answer = data( engine, path );
            final JsonObject page = descriptor( answer, id );
            assertNotNull( page, path + " " + answer );
            final JsonObject approval = page.getAsJsonObject( "approval" );
            assertNotNull( approval, path );
            assertEquals( java.util.Set.of( "state", "version", "at" ), approval.keySet(), path );
            if ( !path.startsWith( "by-id" ) ) {
                assertFalse( descriptor( answer, hubId ).has( "approval" ), path );
            }
        }
        assertFalse( data( engine, "by-id:/" + hubId ).has( "approval" ), "a page without a record" );
        approve( hubId, "restclusterHub" );
        assertTrue( descriptor( data( engine, "structure:/clusters" ), hubId ).has( "approval" ), "the cluster list" );
    }

    /** The descriptor of the page with this name anywhere in {@code element}. */
    private static JsonObject named( final JsonElement element, final String slug ) {
        if ( element.isJsonObject() && element.getAsJsonObject().has( "id" ) && element.getAsJsonObject().has( "slug" )
                && slug.equals( element.getAsJsonObject().get( "slug" ).getAsString() ) ) {
            return element.getAsJsonObject();
        }
        final Iterable< JsonElement > children = element.isJsonArray() ? element.getAsJsonArray()
                : element.isJsonObject() ? element.getAsJsonObject().asMap().values() : List.of();
        for ( final JsonElement child : children ) {
            final JsonObject found = named( child, slug );
            if ( found != null ) {
                return found;
            }
        }
        return null;
    }

    @Test
    void aPageThatCarriesAnotherPagesIdDoesNotShowThatPagesApproval() throws Exception {
        // A copy keeps the original's canonical_id. The approval is the original's: shown on the copy, it would
        // tell a reader of the copy about a page they may not be allowed to see.
        final String id = clusterPages( engine, "copycluster" );
        approve( id, "copyclusterPage" );
        engine.saveText( "copyclusterTwin", "---\ncanonical_id: " + id + "\ncluster: copycluster\nsummary: twin\n---\n\n"
                + BODY + "\n" );

        for ( final String path : List.of( "structure:/pages", "structure:/sitemap", "structure:/clusters/copycluster" ) ) {
            final JsonObject answer = data( engine, path );
            final JsonObject twin = named( answer, "copyclusterTwin" );
            if ( twin != null ) {
                assertFalse( twin.has( "approval" ), path + " " + twin );
            }
            final JsonObject original = named( answer, "copyclusterPage" );
            if ( original != null ) {
                assertTrue( original.has( "approval" ), path + " " + original );
            }
            assertTrue( twin != null || original != null, path + " shows neither page: " + answer );
        }
    }

    private static BriefingResource briefing( final TestEngine wiki, final String id, final String slug ) {
        final BriefingAssemblyService service = mock( BriefingAssemblyService.class );
        when( service.assemble( any( BriefingRequest.class ) ) ).thenReturn( new ContextBriefing( null,
                List.of( new BundleSection( id, slug, List.of( "h" ), "the text", 0.9,
                        new CitationHandle( id, 2, List.of( "h" ), "the text", "x" ) ) ),
                new BundleCoverage( 1, 1, 0.9, BundleCoverage.STRONG ), List.of(), List.of(), 4000, 10 ) );
        return new BriefingResource( wiki ) {
            @Override protected BriefingAssemblyService briefingService() { return service; }
        };
    }

    private static String briefed( final BriefingResource resource, final String format, final boolean agentKey )
            throws Exception {
        final HttpServletRequest request = anonymous( "briefing" );
        when( request.getParameter( "prompt" ) ).thenReturn( "q" );
        when( request.getParameter( "format" ) ).thenReturn( format );
        if ( agentKey ) {
            when( request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) ).thenReturn(
                    new ApiKeyService.Record( 1, "h", "alice", "k", ApiKeyService.Scope.MCP_AGENT, Instant.EPOCH,
                            "a", null, null, null, false, null ) );
        }
        return body( r -> resource.doGet( request, r ) );
    }

    @Test
    void theBriefingSaysAChangedPageBeforeItsTextAndNamesPeopleOnlyToAnAgentKey() throws Exception {
        final String id = AttestationFixture.newCanonicalId();
        engine.saveText( "RestBriefed", AttestationFixture.page( id, BODY ) );
        approve( id, "RestBriefed" );
        engine.saveText( "RestBriefed", AttestationFixture.page( id, BODY.replace( "One.", "Two." ) ) );
        final BriefingResource resource = briefing( engine, id, "RestBriefed" );

        final String json = briefed( resource, null, false );
        final JsonObject entry = JsonParser.parseString( json ).getAsJsonObject().getAsJsonArray( "pages" )
                .get( 0 ).getAsJsonObject();
        assertEquals( "RestBriefed", entry.get( "slug" ).getAsString(), json );
        assertEquals( "OLD-01", entry.getAsJsonObject( "approval" ).getAsJsonArray( "changed" ).get( 0 ).getAsString() );
        assertNull( entry.getAsJsonObject( "approval" ).get( "by" ) );
        assertTrue( json.indexOf( "changed_since_approval" ) < json.indexOf( "the text" ), json );
        assertTrue( briefed( resource, null, true ).contains( AttestationFixture.APPROVER ) );

        final String md = briefed( resource, "md", false );
        final int note = md.indexOf( "Design approval: changed_since_approval" );
        assertTrue( note >= 0 && note < md.indexOf( "the text" ), md );
        assertTrue( md.contains( "changed: OLD-01" ), md );
        assertFalse( md.contains( AttestationFixture.APPROVER ), md );
        assertTrue( briefed( resource, "md", true ).contains( "by " + AttestationFixture.APPROVER ) );

        final BriefingResource plain = briefing( engine, AttestationFixture.newCanonicalId(), "RestNoRecord" );
        assertFalse( briefed( plain, null, true ).contains( "\"pages\"" ) );
        assertFalse( briefed( plain, "md", true ).contains( "approval" ) );
    }

    @Test
    void offTheDescriptorsAndTheBriefingAreByteIdentical() throws Exception {
        final TestEngine off = AttestationFixture.start( false );
        try {
            final String id = clusterPages( off, "restoff" );
            final BriefingResource resource = briefing( off, id, "restoffPage" );
            final java.util.concurrent.Callable< List< String > > answers = () -> List.of(
                    data( off, "by-id:/" + id ).toString(),
                    data( off, "structure:/pages" ).toString(),
                    data( off, "structure:/clusters/restoff" ).toString(),
                    briefed( resource, null, true ), briefed( resource, "md", true ) );
            final List< String > before = answers.call();

            AttestationFixture.approve( id, "restoffPage", 1 );

            assertEquals( before, answers.call() );
            assertFalse( before.toString().contains( "approval" ), before.toString() );
        } finally {
            off.stop();
        }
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
