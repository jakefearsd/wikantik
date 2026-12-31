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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.attestation.PageBodyStateRepository;
import com.wikantik.attestation.PageBodyState;
import com.wikantik.attestation.AttestedPageException;
import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The administrators' calls under {@code /admin/attestations} (DPA-40 to DPA-43), on a real engine. */
@RequiresPostgres
class AdminAttestationsResourceTest {

    private static final String PASSWORD = "Attest-Admin-9x!";
    private static final AtomicInteger NAMES = new AtomicInteger();

    private static TestEngine engine;
    private static PageManager pages;
    private static AdminAttestationsResource resource;
    private static String admin;
    private static AuditService audit;

    private String name;
    private String cid;

    private record Answer( int status, String body ) {
        JsonObject json() {
            return JsonParser.parseString( body ).getAsJsonObject();
        }

        String reason() {
            return json().has( "reason" ) ? json().get( "reason" ).getAsString() : null;
        }

        JsonArray rows() {
            assertEquals( 200, status, body );
            return json().getAsJsonArray( "attestations" );
        }

        JsonObject row( final int i ) {
            return rows().get( i ).getAsJsonObject();
        }
    }

    @BeforeAll
    static void start() throws Exception {
        AttestationFixture.truncate();
        engine = AttestationFixture.start( true );
        pages = engine.getManager( PageManager.class );
        resource = new AdminAttestationsResource( engine );
        admin = newUser();
        audit = mock( AuditService.class );
        engine.setManager( AuditService.class, audit );
    }

    @AfterAll
    static void stop() {
        AttestationFixture.truncate();
        engine.stop();
    }

    @BeforeEach
    void names() {
        AttestationFixture.truncate();
        name = "AdminAttestPage" + NAMES.incrementAndGet();
        cid = AttestationFixture.newCanonicalId();
        Mockito.reset( audit );
    }

    private static String newUser() throws Exception {
        final String login = "aa" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 10 );
        final UserDatabase db = engine.getManager( UserManager.class ).getUserDatabase();
        final UserProfile profile = db.newProfile();
        profile.setLoginName( login );
        profile.setFullname( "Person " + login );
        profile.setEmail( login + "@example.org" );
        profile.setPassword( PASSWORD );
        db.save( profile );
        return login;
    }

    private void save( final String page, final String id, final String body ) throws Exception {
        engine.saveText( page, AttestationFixture.page( id, body ) );
    }

    private long approve( final int version ) {
        return AttestationFixture.approveText( engine, cid, name, version );
    }

    /** A page with two versions, both approved; returns the newer approval's id. */
    private long twoApprovals() throws Exception {
        save( name, cid, "One." );
        approve( 1 );
        save( name, cid, "Two." );
        return approve( 2 );
    }

    private static HttpServletRequest request( final String method, final String path,
                                               final Map< String, String > query, final String body,
                                               final String login ) throws IOException {
        // A wiki session of its own, signed in as the wiki signs a person in. The container knows no user for
        // it (getUserPrincipal() is null on a real admin request too): the login is the wiki session's.
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/attestations" );
        Mockito.doReturn( method ).when( request ).getMethod();
        Mockito.doReturn( path ).when( request ).getPathInfo();
        Mockito.doAnswer( i -> query.get( i.< String >getArgument( 0 ) ) ).when( request ).getParameter( Mockito.anyString() );
        Mockito.doReturn( new BufferedReader( new StringReader( body == null ? "" : body ) ) ).when( request ).getReader();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        if ( login != null ) {
            final com.wikantik.api.core.Session session =
                    com.wikantik.auth.SessionMonitor.getInstance( engine ).find( request.getSession() );
            try {
                assertTrue( engine.getManager( com.wikantik.auth.AuthenticationManager.class )
                        .login( session, request, login, PASSWORD ), "sign-in of " + login );
            } catch ( final com.wikantik.auth.WikiSecurityException e ) {
                throw new IOException( e );
            }
        }
        return request;
    }

    private static Answer call( final AdminAttestationsResource on, final String method, final String path,
                                final Map< String, String > query, final String body ) throws Exception {
        final HttpServletRequest request = request( method, path, query, body, admin );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final StringWriter written = new StringWriter();
        final int[] status = { 200 };
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        Mockito.doAnswer( i -> status[ 0 ] = i.getArgument( 0 ) ).when( response ).setStatus( Mockito.anyInt() );
        RestTestSupport.service( on, request, response );
        return new Answer( status[ 0 ], written.toString() );
    }

    private static Answer list( final String... params ) throws Exception {
        final Map< String, String > query = new HashMap<>();
        for ( int i = 0; i < params.length; i += 2 ) {
            query.put( params[ i ], params[ i + 1 ] );
        }
        return call( resource, "GET", null, query, null );
    }

    private static Answer release( final String canonicalId, final String note ) throws Exception {
        final JsonObject body = new JsonObject();
        if ( canonicalId != null ) {
            body.addProperty( "canonicalId", canonicalId );
        }
        if ( note != null ) {
            body.addProperty( "note", note );
        }
        return call( resource, "POST", "/release", Map.of(), body.toString() );
    }

    private static Answer delete( final String canonicalId ) throws Exception {
        final Map< String, String > query = new HashMap<>();
        query.put( "canonicalId", canonicalId );
        return call( resource, "DELETE", null, query, null );
    }

    // ---- list (DPA-40)

    @Test
    void everyStoredFieldIsListedWithThePagesCondition() throws Exception {
        save( name, cid, "One." );
        final long id = approve( 1 );
        try ( Connection c = PostgresTestDb.createDataSource().getConnection(); Statement s = c.createStatement() ) {
            s.execute( "DELETE FROM page_attestations" );
        }
        final long full = ( ( com.wikantik.attestation.RecordOutcome.Recorded ) engine
                .getManager( AttestationStore.class ).attestations().record( new com.wikantik.attestation.NewAttestation(
                        com.wikantik.attestation.AttestationKind.APPROVED, cid, "RecordedName", 1,
                        com.wikantik.attestation.BodyHashes.bodyHash( pages.getPageText( name, 1 ) ), null, "Dana",
                        "kc:secret-ref", "a note", AttestationFixture.ACTED_AT, "wikantikwork", "PLAT-3",
                        "https://work.example.com/x", "work-key", "idem-1", "a".repeat( 64 ) ) ) ).attestation().id();
        assertTrue( full > id );

        final JsonObject row = list().row( 0 );
        assertEquals( full, row.get( "id" ).getAsLong() );
        assertEquals( "approved", row.get( "kind" ).getAsString() );
        assertEquals( cid, row.get( "canonicalId" ).getAsString() );
        assertEquals( "RecordedName", row.get( "slug" ).getAsString() );
        assertEquals( 1, row.get( "version" ).getAsInt() );
        assertTrue( row.get( "bodyHash" ).getAsString().startsWith( "v1:" ) );
        assertTrue( row.get( "withdraws" ).isJsonNull() );
        assertEquals( "Dana", row.getAsJsonObject( "by" ).get( "name" ).getAsString() );
        assertEquals( "kc:secret-ref", row.getAsJsonObject( "by" ).get( "ref" ).getAsString() );
        assertEquals( "a note", row.get( "note" ).getAsString() );
        assertEquals( AttestationFixture.ACTED_AT.toString(), row.get( "at" ).getAsString() );
        assertTrue( row.has( "recordedAt" ) );
        final JsonObject source = row.getAsJsonObject( "source" );
        assertEquals( "wikantikwork", source.get( "product" ).getAsString() );
        assertEquals( "PLAT-3", source.get( "item" ).getAsString() );
        assertEquals( "https://work.example.com/x", source.get( "url" ).getAsString() );
        assertEquals( "work-key", row.get( "keyOwner" ).getAsString() );
        assertEquals( "idem-1", row.get( "idempotencyKey" ).getAsString() );
        assertEquals( "a".repeat( 64 ), row.get( "requestHash" ).getAsString() );
        assertTrue( row.get( "pageExists" ).getAsBoolean() );
        assertEquals( name, row.get( "pageName" ).getAsString() );
        assertEquals( 1, row.get( "currentVersion" ).getAsInt() );
        assertEquals( "present", row.get( "textStatus" ).getAsString() );
    }

    @Test
    void aGonePagesRecordsStayListedUnderTheNameRecorded() throws Exception {
        save( name, cid, "One." );
        final long id = approve( 1 );
        AttestationFixture.withdraw( id, cid, name );
        pages.deletePage( name );

        final Answer answer = list();
        assertEquals( 2, answer.rows().size() );
        for ( int i = 0; i < 2; i++ ) {
            final JsonObject row = answer.row( i );
            assertFalse( row.get( "pageExists" ).getAsBoolean() );
            assertEquals( name, row.get( "pageName" ).getAsString() );
            assertTrue( row.get( "currentVersion" ).isJsonNull() );
        }
        assertTrue( answer.row( 0 ).get( "textStatus" ).isJsonNull(), "a withdrawal names no text" );
        assertEquals( "missing", answer.row( 1 ).get( "textStatus" ).getAsString() );
    }

    @Test
    void aVersionWithAnotherTextDiffersAndAnAbsentOneIsMissing() throws Exception {
        save( name, cid, "One." );
        AttestationFixture.approve( cid, name, 1, "v1:" + "0".repeat( 64 ) );
        AttestationFixture.approve( cid, name, 7 );
        approve( 1 );

        final Answer answer = list();
        assertEquals( "present", answer.row( 0 ).get( "textStatus" ).getAsString() );
        assertEquals( "missing", answer.row( 1 ).get( "textStatus" ).getAsString() );
        assertEquals( "differs", answer.row( 2 ).get( "textStatus" ).getAsString() );
    }

    @Test
    void theListIsPagedByLimitAndOffset() throws Exception {
        save( name, cid, "One." );
        final long first = approve( 1 );
        final long second = approve( 1 );
        final long third = approve( 1 );

        final Answer head = list( "limit", "2" );
        assertEquals( List.of( third, second ), ids( head ) );
        assertTrue( head.json().get( "hasMore" ).getAsBoolean() );
        final Answer tail = list( "limit", "2", "offset", "2" );
        assertEquals( List.of( first ), ids( tail ) );
        assertFalse( tail.json().get( "hasMore" ).getAsBoolean() );
        assertEquals( "invalid", list( "limit", "0" ).reason() );
        assertEquals( "invalid", list( "offset", "-1" ).reason() );
        assertEquals( "invalid", list( "offset", "x" ).reason() );
    }

    private static List< Long > ids( final Answer answer ) {
        final List< Long > ids = new ArrayList<>();
        answer.rows().forEach( r -> ids.add( r.getAsJsonObject().get( "id" ).getAsLong() ) );
        return ids;
    }

    @Test
    void theFiltersNarrowTheList() throws Exception {
        save( name, cid, "One." );
        final long approved = approve( 1 );
        final String otherName = name + "Gone";
        final String otherId = AttestationFixture.newCanonicalId();
        save( otherName, otherId, "Gone." );
        final long stale = AttestationFixture.approve( otherId, otherName, 1, "v1:" + "0".repeat( 64 ) );
        AttestationFixture.withdraw( stale, otherId, otherName );
        final long withdrawal = ids( list() ).get( 0 );
        pages.deletePage( otherName );

        assertEquals( List.of( approved ), ids( list( "page", cid ) ) );
        assertEquals( List.of( approved ), ids( list( "page", name ) ) );
        assertEquals( List.of( withdrawal, stale ), ids( list( "page", otherName ) ) );
        assertEquals( List.of( withdrawal ), ids( list( "kind", "withdrawn" ) ) );
        assertEquals( List.of( stale, approved ), ids( list( "kind", "approved" ) ) );
        assertEquals( List.of( withdrawal, stale, approved ), ids( list( "product", "wikantikwork" ) ) );
        assertEquals( List.of(), ids( list( "product", "other" ) ) );
        assertEquals( List.of( withdrawal, stale ), ids( list( "orphaned", "true" ) ) );
        assertEquals( List.of( approved ), ids( list( "orphaned", "false" ) ) );
        assertEquals( List.of( approved ), ids( list( "textStatus", "present" ) ) );
        assertEquals( List.of( stale ), ids( list( "textStatus", "missing" ) ) );
        assertEquals( List.of(), ids( list( "textStatus", "differs" ) ) );
        // Paging runs over what a computed filter keeps.
        final Answer paged = list( "orphaned", "true", "limit", "1", "offset", "1" );
        assertEquals( List.of( stale ), ids( paged ) );
        assertFalse( paged.json().get( "hasMore" ).getAsBoolean() );
        assertTrue( list( "orphaned", "true", "limit", "1" ).json().get( "hasMore" ).getAsBoolean() );
        for ( final String[] bad : new String[][] { { "kind", "rejected" }, { "orphaned", "yes" },
                { "textStatus", "gone" } } ) {
            assertEquals( "invalid", list( bad[ 0 ], bad[ 1 ] ).reason(), bad[ 0 ] );
        }
    }

    // ---- release (DPA-41)

    @Test
    void aReleaseWithdrawsEveryLiveAttestationAndFreesThePage() throws Exception {
        final long newest = twoApprovals();
        final long older = newest - 1;
        save( name, cid, "Three." );
        assertThrows( AttestedPageException.class, () -> pages.deleteVersion( pages.getPage( name, 1 ) ) );
        assertThrows( AttestedPageException.class, () -> pages.deletePage( name ) );
        final long seq = engine.getManager( AttestationStore.class ).bodies().find( cid ).orElseThrow().seq();

        final Answer answer = release( cid, "legal asked" );
        assertEquals( 200, answer.status(), answer.body() );
        assertEquals( 2, answer.json().get( "released" ).getAsInt() );

        final Answer rows = list();
        assertEquals( 4, rows.rows().size(), "nothing is removed" );
        for ( int i = 0; i < 2; i++ ) {
            final JsonObject row = rows.row( i );
            assertEquals( "withdrawn", row.get( "kind" ).getAsString() );
            assertEquals( "Person " + admin, row.getAsJsonObject( "by" ).get( "name" ).getAsString() );
            assertEquals( admin, row.get( "keyOwner" ).getAsString() );
            assertEquals( "wikantik", row.getAsJsonObject( "source" ).get( "product" ).getAsString() );
            assertEquals( "legal asked", row.get( "note" ).getAsString() );
        }
        assertEquals( List.of( older, newest ), List.of( rows.row( 0 ).get( "withdraws" ).getAsLong(),
                rows.row( 1 ).get( "withdraws" ).getAsLong() ) );
        assertTrue( engine.getManager( AttestationStore.class ).bodies().find( cid ).orElseThrow().seq() > seq );
        final var changes = new com.wikantik.attestation.PinReads( engine.getManager( AttestationStore.class ), pages )
                .changes( seq, 10 ).changes();
        assertEquals( 1, changes.size() );
        assertEquals( cid, changes.get( 0 ).row().canonicalId().strip() );
        assertEquals( "draft", changes.get( 0 ).state().wire() );

        pages.deleteVersion( pages.getPage( name, 1 ) );
        pages.deletePage( name );
        assertFalse( pages.pageExists( name ) );
    }

    @Test
    void aReleaseOfAPageWithNothingToReleaseCountsZero() throws Exception {
        save( name, cid, "One." );
        assertEquals( 0, release( cid, "why" ).json().get( "released" ).getAsInt() );
        AttestationFixture.withdraw( approve( 1 ), cid, name );
        assertEquals( 0, release( cid, "why" ).json().get( "released" ).getAsInt() );
        assertEquals( 0, release( AttestationFixture.newCanonicalId(), "why" ).json().get( "released" ).getAsInt() );
        assertEquals( 2, list().rows().size() );
    }

    @Test
    void aReleaseNeedsACanonicalIdAndAUsableNote() throws Exception {
        save( name, cid, "One." );
        approve( 1 );
        for ( final String note : new String[] { null, "", "  ", "a\nb", "n".repeat( 501 ) } ) {
            final Answer answer = release( cid, note );
            assertEquals( 400, answer.status(), answer.body() );
            assertEquals( "invalid", answer.reason() );
        }
        assertEquals( "invalid", release( null, "why" ).reason() );
        assertEquals( "invalid", release( "x".repeat( 27 ), "why" ).reason() );
        assertEquals( "invalid", call( resource, "POST", "/release", Map.of(), "[" ).reason() );
        assertEquals( 404, call( resource, "POST", null, Map.of(), "{}" ).status() );
        assertEquals( 1, list().rows().size() );
        verify( audit, never() ).record( org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void aReleaseIsAuditedAndSendsTheEventForEachRecord() throws Exception {
        twoApprovals();
        final List< Map< String, String > > events = ReaderEventCapture.capture( AttestationEvents.LOGGER_NAME,
                () -> assertEquals( 200, release( cid, "say \"why\"" ).status() ) );
        assertEquals( 2, events.size(), events.toString() );
        for ( final Map< String, String > event : events ) {
            assertEquals( "attestation_recorded", event.get( "event.action" ) );
            assertEquals( "withdrawn", event.get( "attestation.kind" ) );
            assertEquals( "wikantik", event.get( "attestation.source" ) );
        }
        final ArgumentCaptor< AuditEntry > entry = ArgumentCaptor.forClass( AuditEntry.class );
        verify( audit, times( 1 ) ).record( entry.capture() );
        assertEquals( "attestation.release", entry.getValue().eventType() );
        assertEquals( AuditCategory.ADMIN, entry.getValue().category() );
        assertEquals( admin, entry.getValue().actorPrincipal() );
        assertEquals( "page", entry.getValue().targetType() );
        assertEquals( cid, entry.getValue().targetId() );
        assertEquals( name, entry.getValue().targetLabel() );
        final JsonObject detail = JsonParser.parseString( entry.getValue().detail() ).getAsJsonObject();
        assertEquals( "say \"why\"", detail.get( "note" ).getAsString() );
        assertEquals( 2, detail.get( "released" ).getAsInt() );
    }

    // ---- delete (DPA-42)

    @Test
    void theRecordsOfAGonePageAreDeletedAndCounted() throws Exception {
        save( name, cid, "One." );
        final long id = approve( 1 );
        AttestationFixture.withdraw( id, cid, name );
        pages.deletePage( name );

        final Answer answer = delete( cid );
        assertEquals( 200, answer.status(), answer.body() );
        assertEquals( 2, answer.json().get( "deleted" ).getAsInt() );
        assertEquals( 0, list().rows().size() );
        assertEquals( 0, delete( cid ).json().get( "deleted" ).getAsInt() );

        final ArgumentCaptor< AuditEntry > entry = ArgumentCaptor.forClass( AuditEntry.class );
        verify( audit, times( 2 ) ).record( entry.capture() );
        final AuditEntry first = entry.getAllValues().get( 0 );
        assertEquals( "attestation.delete", first.eventType() );
        assertEquals( admin, first.actorPrincipal() );
        assertEquals( cid, first.targetId() );
        assertEquals( name, first.targetLabel() );
    }

    @Test
    void theNoteOfADeleteIsAudited() throws Exception {
        final Map< String, String > query = Map.of( "canonicalId", cid, "note", "cleanup" );
        assertEquals( 200, call( resource, "DELETE", null, query, null ).status() );
        final ArgumentCaptor< AuditEntry > entry = ArgumentCaptor.forClass( AuditEntry.class );
        verify( audit ).record( entry.capture() );
        assertTrue( entry.getValue().detail().contains( "cleanup" ) );
    }

    @Test
    void theRecordsOfAPageThatExistsAreNotDeleted() throws Exception {
        save( name, cid, "One." );
        approve( 1 );
        final Answer answer = delete( cid );
        assertEquals( 409, answer.status(), answer.body() );
        assertEquals( "page_exists", answer.reason() );
        assertEquals( 1, list().rows().size() );
        assertEquals( "invalid", delete( null ).reason() );
        verify( audit, never() ).record( org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void aPageWhoseBodyRowIsMarkedDeletedButStillStandsKeepsItsRecords() throws Exception {
        save( name, cid, "One." );
        approve( 1 );
        // The row says "gone" (the text lost its id on disk, a restored file, a reindex not yet run): the page is
        // there all the same, and its records still protect it.
        final PageBodyStateRepository bodies = engine.getManager( AttestationStore.class ).bodies();
        final PageBodyState row = bodies.find( cid ).orElseThrow();
        bodies.write( cid, row.slug(), row.version(), row.bodyHash(), true );

        final Answer answer = delete( cid );
        assertEquals( 409, answer.status(), answer.body() );
        assertEquals( "page_exists", answer.reason() );
        assertEquals( 1, list().rows().size() );
        assertThrows( ProviderException.class, () -> pages.deletePage( name ), "the page is still protected" );
    }

    @Test
    void aNameTakenByAnotherPageDoesNotKeepTheRecordsOfTheGoneOne() throws Exception {
        save( name, cid, "One." );
        final long id = approve( 1 );
        AttestationFixture.withdraw( id, cid, name );
        pages.deletePage( name );
        save( name, AttestationFixture.newCanonicalId(), "A new page under the old name." );

        final Answer answer = delete( cid );
        assertEquals( 200, answer.status(), answer.body() );
        assertEquals( 2, answer.json().get( "deleted" ).getAsInt() );
    }

    // ---- off (DPA-07) and permission

    @Test
    void switchedOffEveryCallAnswers404() throws Exception {
        final TestEngine off = AttestationFixture.start( false );
        try {
            final AdminAttestationsResource closed = new AdminAttestationsResource( off );
            assertEquals( 404, call( closed, "GET", null, Map.of(), null ).status() );
            assertEquals( 404, call( closed, "POST", "/release", Map.of(), "{\"canonicalId\":\"a\",\"note\":\"n\"}" )
                    .status() );
            assertEquals( 404, call( closed, "DELETE", null, Map.of( "canonicalId", cid ), null ).status() );
        } finally {
            off.stop();
        }
    }

    /** Through the filters {@code /admin/*} has: nobody without the admin permission reaches the controller. */
    @Test
    void anonymousANonAdminAndAnAttestKeyAreRefused() throws Exception {
        final FilterConfig config = HttpMockFactory.createFilterConfig( engine.getServletContext() );
        final BasicAuthFilter basic = new BasicAuthFilter();
        basic.init( config );
        final AdminAuthFilter adminFilter = new AdminAuthFilter();
        adminFilter.init( config );
        save( name, cid, "One." );
        approve( 1 );
        final String attestKey = new com.wikantik.auth.apikeys.ApiKeyService( PostgresTestDb.createDataSource() )
                .generate( "work", "k", com.wikantik.auth.apikeys.ApiKeyService.Scope.ATTEST, "admin" ).plaintext();
        final String person = newUser();
        final String signedIn = "Basic " + Base64.getEncoder()
                .encodeToString( ( person + ":" + PASSWORD ).getBytes( StandardCharsets.UTF_8 ) );

        for ( final String authorization : new String[] { null, signedIn, "Bearer " + attestKey } ) {
            for ( final String[] call : new String[][] { { "GET", "/admin/attestations" },
                    { "POST", "/admin/attestations/release" }, { "DELETE", "/admin/attestations" } } ) {
                final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( call[ 1 ] );
                Mockito.doReturn( call[ 0 ] ).when( request ).getMethod();
                Mockito.doReturn( call[ 1 ] ).when( request ).getRequestURI();
                Mockito.doReturn( "" ).when( request ).getContextPath();
                Mockito.doReturn( authorization ).when( request ).getHeader( "Authorization" );
                Mockito.doReturn( "application/json" ).when( request ).getHeader( "Accept" );
                final HttpServletResponse response = HttpMockFactory.createHttpResponse();
                final StringWriter written = new StringWriter();
                Mockito.doReturn( new PrintWriter( written ) ).when( response ).getWriter();
                final FilterChain controller = mock( FilterChain.class );

                run( List.of( basic, adminFilter ), 0, controller ).doFilter( request, response );

                verify( controller, never() ).doFilter( org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any() );
                verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
                assertFalse( written.toString().contains( cid ), written.toString() );
            }
        }
    }

    private static FilterChain run( final List< Filter > filters, final int i, final FilterChain last ) {
        return i == filters.size() ? last : ( request, response ) -> {
            try {
                filters.get( i ).doFilter( request, response, run( filters, i + 1, last ) );
            } catch ( final ServletException e ) {
                throw new AssertionError( e );
            }
        };
    }
}
