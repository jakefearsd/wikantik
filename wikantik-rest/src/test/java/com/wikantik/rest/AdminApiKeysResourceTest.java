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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSubsystems;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import com.wikantik.auth.subsystem.AuthSubsystem;
import com.wikantik.auth.user.UserDatabase;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * REST-layer tests for {@link AdminApiKeysResource}. The underlying
 * {@link ApiKeyService} is mocked via {@link ApiKeyServiceHolder#setForTesting}
 * so the tests exercise parsing, validation, and JSON shaping without
 * spinning up a database.
 */
class AdminApiKeysResourceTest {

    private static TestEngine engine;
    private static AdminApiKeysResource servlet;
    private ApiKeyService mockService;
    private final Gson gson = new Gson();

    // Per-class engine (see RestTestSupport javadoc): the servlet's principalExists
    // override is stateless ("janne" always resolves, everything else doesn't), so
    // constructing it once is safe. ApiKeyServiceHolder is a static holder external
    // to the engine, not per-engine state — mockService is recreated and
    // re-installed fresh in @BeforeEach so per-test stubbing/verifyNoInteractions
    // never leaks across tests, and cleared in @AfterEach as before.
    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
        servlet = RestTestSupport.initServlet( e -> new AdminApiKeysResource( e ) {
            @Override
            boolean principalExists( final String login ) {
                return "janne".equals( login );
            }

        }, engine );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @BeforeEach
    void setUp() {
        mockService = mock( ApiKeyService.class );
        ApiKeyServiceHolder.setForTesting( mockService );
    }

    @AfterEach
    void tearDown() {
        ApiKeyServiceHolder.setForTesting( null );
    }

    // ----- GET -----

    @Test
    void listReturnsMaskedRows() throws Exception {
        final ApiKeyService.Record active = new ApiKeyService.Record(
                1, "abcdef0123456789aa", "alice", "laptop", ApiKeyService.Scope.TOOLS,
                Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, false, null );
        final ApiKeyService.Record revoked = new ApiKeyService.Record(
                2, "ffffffffffffffffff", "bob", null, ApiKeyService.Scope.MCP_ADMIN,
                Instant.parse( "2026-04-02T10:00:00Z" ), "admin",
                Instant.parse( "2026-04-03T12:00:00Z" ),
                Instant.parse( "2026-04-04T12:00:00Z" ), "admin", false, null );
        when( mockService.list() ).thenReturn( List.of( active, revoked ) );

        final JsonObject obj = gson.fromJson( doGet(), JsonObject.class );
        final JsonArray keys = obj.getAsJsonArray( "keys" );
        assertEquals( 2, keys.size() );

        final JsonObject row0 = keys.get( 0 ).getAsJsonObject();
        assertEquals( 1, row0.get( "id" ).getAsInt() );
        assertFalse( row0.has( "agentKey" ) || row0.has( "agent" ), "an agent's credential is not an API key" );
        assertEquals( "alice", row0.get( "principalLogin" ).getAsString() );
        assertEquals( "tools", row0.get( "scope" ).getAsString() );
        assertEquals( "abcdef012345", row0.get( "fingerprint" ).getAsString(),
                "Fingerprint must be first 12 chars of hash, never the full value" );
        assertTrue( row0.get( "active" ).getAsBoolean() );
        assertFalse( row0.has( "revokedAt" ) && !row0.get( "revokedAt" ).isJsonNull(),
                "Active key must not report a revokedAt timestamp" );

        final JsonObject row1 = keys.get( 1 ).getAsJsonObject();
        assertFalse( row1.get( "active" ).getAsBoolean() );
        assertEquals( "2026-04-04T12:00:00Z", row1.get( "revokedAt" ).getAsString() );
    }

    @Test
    void listReturns503WhenServiceUnavailable() throws Exception {
        ApiKeyServiceHolder.setForTesting( null );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( createRequest( null, null ), response );

        verify( response ).setStatus( HttpServletResponse.SC_SERVICE_UNAVAILABLE );
    }

    // ----- POST -----

    @Test
    void createMintsKeyAndReturnsPlaintextOnce() throws Exception {
        final ApiKeyService.Record record = new ApiKeyService.Record(
                5, "hash-hash-hash-hash", "alice", "laptop", ApiKeyService.Scope.ALL,
                Instant.parse( "2026-04-19T09:00:00Z" ), "admin", null, null, null, false, null );
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_plaintext-once", record ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        body.addProperty( "label", "laptop" );
        body.addProperty( "scope", "all" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( createRequest( null, body.toString() ), response );

        verify( response ).setStatus( HttpServletResponse.SC_CREATED );
        final JsonObject payload = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( "wkk_plaintext-once", payload.get( "token" ).getAsString(),
                "Plaintext token must appear once on create" );
        assertEquals( 5, payload.get( "id" ).getAsInt() );
        assertEquals( "all", payload.get( "scope" ).getAsString() );
        assertFalse( payload.has( "internalBaseUrl" ), "no inside address is set" );
    }

    /** ICL-04: the key goes into a program, and with it the address that program is to use. */
    @Test
    void createNamesTheInsideAddressWhenOneIsSet() throws Exception {
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_x", new ApiKeyService.Record( 5, "hash-hash-hash-hash", "janne", "laptop",
                        ApiKeyService.Scope.ALL, Instant.parse( "2026-04-19T09:00:00Z" ), "admin", null, null, null, false, null ) ) );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        engine.getWikiProperties().setProperty( "wikantik.internal.baseURL", "http://wiki.lan:8080/" );
        try {
            servlet.doPost( createRequest( null, "{\"principalLogin\":\"janne\",\"scope\":\"all\"}" ), response );
        } finally {
            engine.getWikiProperties().remove( "wikantik.internal.baseURL" );
        }
        assertEquals( "http://wiki.lan:8080", gson.fromJson( sw.toString(), JsonObject.class ).get( "internalBaseUrl" ).getAsString() );
    }

    @Test
    void listFlagsAKeyStoredUnderTheLegacyMcpScope() throws Exception {
        final ApiKeyService.Record legacy = new ApiKeyService.Record(
                3, "abcdef0123456789aa", "alice", "old-harness", ApiKeyService.Scope.MCP_ADMIN,
                Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, true, null );
        final ApiKeyService.Record current = new ApiKeyService.Record(
                4, "bbbbbbbbbbbbbbbbbb", "alice", "new-harness", ApiKeyService.Scope.MCP_ADMIN,
                Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, false, null );
        when( mockService.list() ).thenReturn( List.of( legacy, current ) );

        final JsonArray keys = gson.fromJson( doGet(), JsonObject.class ).getAsJsonArray( "keys" );
        assertEquals( "mcp_admin", keys.get( 0 ).getAsJsonObject().get( "scope" ).getAsString() );
        assertTrue( keys.get( 0 ).getAsJsonObject().get( "legacyScope" ).getAsBoolean() );
        assertFalse( keys.get( 1 ).getAsJsonObject().get( "legacyScope" ).getAsBoolean() );
    }

    @Test
    void listShowsAnUnknownStoredScopeAsUnknown() throws Exception {
        when( mockService.list() ).thenReturn( List.of( new ApiKeyService.Record(
                3, "abcdef0123456789aa", "alice", "old", ApiKeyService.Scope.UNKNOWN,
                Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, false, null ) ) );

        final JsonArray keys = gson.fromJson( doGet(), JsonObject.class ).getAsJsonArray( "keys" );

        assertEquals( "unknown", keys.get( 0 ).getAsJsonObject().get( "scope" ).getAsString() );
    }

    @Test
    void createWithAnUnrecognisedScopeIs400() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        body.addProperty( "label", "agent" );
        body.addProperty( "scope", "retired" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();

        servlet.doPost( createRequest( null, body.toString() ), response );

        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        Mockito.verify( mockService, Mockito.never() ).generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() );
    }

    @Test
    void createWithTheLegacyMcpNameMintsAnMcpAdminKey() throws Exception {
        final ApiKeyService.Record record = new ApiKeyService.Record(
                6, "hash-hash-hash-hash", "janne", "agent", ApiKeyService.Scope.MCP_ADMIN,
                Instant.parse( "2026-04-19T09:00:00Z" ), "admin", null, null, null, false, null );
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_plaintext-once", record ) );
        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        body.addProperty( "label", "agent" );
        body.addProperty( "scope", "mcp" );

        final JsonObject payload = gson.fromJson( doPost( body.toString() ), JsonObject.class );

        verify( mockService ).generate( eq( "janne" ), eq( "agent" ), eq( ApiKeyService.Scope.MCP_ADMIN ), any() );
        assertEquals( "mcp_admin", payload.get( "scope" ).getAsString() );
    }

    private static final String ISSUER = "https://auth.example.com/realms/internal";

    /** With the identity provider set, as a wiki that takes programs' access tokens has it. */
    private JsonObject register( final String json ) throws Exception {
        final java.util.Properties settings = engine.getWikiProperties();
        settings.setProperty( "wikantik.serviceTokens.issuer", ISSUER );
        settings.setProperty( "wikantik.serviceTokens.keysUri", "http://localhost:1/certs" );
        try {
            return gson.fromJson( doPost( json ), JsonObject.class );
        } finally {
            settings.remove( "wikantik.serviceTokens.issuer" );
            settings.remove( "wikantik.serviceTokens.keysUri" );
        }
    }

    private static final String PROGRAM = "{\"principalLogin\":\"janne\",\"label\":\"svc-wikantikoncall\",\"scope\":\"mcp_agent\",\"subject\":\" sub-1 \"}";

    /** SA-125: a program that brings an access token gets a record and no secret; the issuer is the wiki's setting, never the caller's word. */
    @Test
    void aSubjectMakesTheRecordOfACallingProgram() throws Exception {
        final ApiKeyService.ServiceIdentity caller = new ApiKeyService.ServiceIdentity( ISSUER, "sub-1" );
        when( mockService.registerService( eq( caller ), eq( "svc-wikantikoncall" ), eq( "janne" ), eq( ApiKeyService.Scope.MCP_AGENT ), isNull(), any() ) )
                .thenReturn( Optional.of( new ApiKeyService.Record( 9, null, "janne", "svc-wikantikoncall", ApiKeyService.Scope.MCP_AGENT,
                        Instant.parse( "2026-04-19T09:00:00Z" ), "admin", null, null, null, false, new ApiKeyService.Service( caller, null ) ) ) );
        final JsonObject made = register( PROGRAM.replace( "{\"p", "{\"issuer\":\"https://evil.example.com\",\"p" ) );
        assertEquals( 9, made.get( "id" ).getAsInt() );
        assertEquals( "service", made.get( "kind" ).getAsString() );
        assertEquals( "sub-1", made.get( "subject" ).getAsString() );
        assertEquals( ISSUER, made.get( "issuer" ).getAsString() );
        assertFalse( made.has( "token" ), "there is no secret to show" );
        verify( mockService, Mockito.never() ).generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() );
    }

    @Test
    void aProgramThatCannotBeRegisteredIsToldWhy() throws Exception {
        when( mockService.registerService( any(), any(), any(), any(), any(), any() ) ).thenReturn( Optional.empty() );
        assertEquals( 409, register( PROGRAM ).get( "status" ).getAsInt() );
        final JsonObject off = gson.fromJson( doPost( PROGRAM ), JsonObject.class );
        assertEquals( 400, off.get( "status" ).getAsInt() );
        assertTrue( off.get( "message" ).getAsString().contains( "wikantik.serviceTokens.issuer" ) );
        Mockito.doThrow( new IllegalArgumentException( "may hold mcp_read or mcp_agent" ) ).when( mockService ).registerService( any(), any(), any(), any(), any(), any() );
        assertEquals( 400, register( PROGRAM ).get( "status" ).getAsInt() );
        // null or a number is no subject, and must not become a key
        Mockito.doThrow( new IllegalArgumentException( "needs a subject" ) ).when( mockService ).registerService( any(), any(), any(), any(), any(), any() );
        assertEquals( 400, register( PROGRAM.replace( "\" sub-1 \"", "null" ) ).get( "status" ).getAsInt() );
        verify( mockService, Mockito.never() ).generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() );
    }

    /** A program's record may be limited to one page type; the row says so. */
    @Test
    void aProgramsRecordMayBeLimitedToOnePageType() throws Exception {
        final ApiKeyService.ServiceIdentity caller = new ApiKeyService.ServiceIdentity( ISSUER, "sub-1" );
        when( mockService.registerService( eq( caller ), any(), any(), any(), eq( "runbook" ), any() ) )
                .thenReturn( Optional.of( new ApiKeyService.Record( 9, null, "janne", "svc-wikantikoncall", ApiKeyService.Scope.MCP_AGENT,
                        Instant.parse( "2026-04-19T09:00:00Z" ), "admin", null, null, null, false,
                        new ApiKeyService.Service( caller, "runbook" ) ) ) );
        final JsonObject made = register( PROGRAM.replace( "{\"p", "{\"pageType\":\"runbook\",\"p" ) );
        assertEquals( "runbook", made.get( "pageType" ).getAsString(), made.toString() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "\"report\"", "\"Runbook\"", "\"unknown\"", "\"\"", "null", "7", "[\"runbook\"]" } )
    void aPageTypeThatIsNoneIs400AndMakesNothing( final String pageType ) throws Exception {
        final JsonObject answer = register( PROGRAM.replace( "{\"p", "{\"pageType\":" + pageType + ",\"p" ) );
        assertEquals( 400, answer.get( "status" ).getAsInt(), answer.toString() );
        assertTrue( answer.get( "message" ).getAsString().contains( "runbook" ), answer.toString() );
        Mockito.verifyNoInteractions( mockService );
    }

    /** A key has no such limit: asking for one must not make an unlimited key. */
    @Test
    void aPageTypeWithoutASubjectIs400() throws Exception {
        final JsonObject answer = gson.fromJson( doPost( "{\"principalLogin\":\"janne\",\"scope\":\"mcp_read\",\"pageType\":\"runbook\"}" ),
                JsonObject.class );
        assertEquals( 400, answer.get( "status" ).getAsInt(), answer.toString() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void createRejectsMissingPrincipalLogin() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "label", "laptop" );
        body.addProperty( "scope", "tools" );

        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "principalLogin" ) );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void createRejectsBlankPrincipalLogin() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "   " );
        body.addProperty( "scope", "tools" );

        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    /**
     * Regression guard: admins must not be able to mint a key bound to a principal
     * that does not exist in the user database. A phantom principal would either
     * authenticate as a guest (silent downgrade that confuses auditing) or, worse,
     * might be accepted by some future loose-matching policy evaluator. Reject at
     * creation time so the wire never sees a non-existent identity.
     */
    @Test
    void createRejectsPrincipalLoginThatDoesNotResolveToAUser() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "ghost-user-that-does-not-exist" );
        body.addProperty( "scope", "tools" );

        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().toLowerCase().contains( "principal" ),
                "Error should name the principalLogin field so admins can see what went wrong" );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void createIssuesAnAttestKey() throws Exception {
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenAnswer( inv -> new ApiKeyService.Generated( "wkk_t", new ApiKeyService.Record(
                        8, "h", inv.getArgument( 0 ), null, inv.getArgument( 2 ),
                        Instant.now(), "admin", null, null, null, false, null ) ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        body.addProperty( "scope", "attest" );

        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );

        assertEquals( "wkk_t", obj.get( "token" ).getAsString(), "no token issued: " + obj );
        assertEquals( "attest", obj.get( "scope" ).getAsString() );
    }

    @Test
    void createRejectsUnknownScope() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        body.addProperty( "scope", "bogus" );

        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().toLowerCase().contains( "scope" ) );
        assertTrue( obj.get( "message" ).getAsString().endsWith( ApiKeyService.Scope.validWireNames() ),
                "400 message must list every valid scope: " + obj );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void createDefaultsScopeToAllWhenOmitted() throws Exception {
        final ApiKeyService.Record record = new ApiKeyService.Record(
                7, "h", "alice", null, ApiKeyService.Scope.ALL,
                Instant.now(), "admin", null, null, null, false, null );
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_t", record ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );

        doPost( body.toString() );

        verify( mockService ).generate(
                Mockito.eq( "janne" ), Mockito.isNull(),
                Mockito.eq( ApiKeyService.Scope.ALL ), any() );
    }

    @Test
    void createRejectsMalformedJson() throws Exception {
        final JsonObject obj = gson.fromJson( doPost( "not json" ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void createSurfacesIllegalArgumentFromService() throws Exception {
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenThrow( new IllegalArgumentException( "principalLogin is required" ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void createSurfacesInternalErrorFromService() throws Exception {
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenThrow( new IllegalStateException( "db down" ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        final JsonObject obj = gson.fromJson( doPost( body.toString() ), JsonObject.class );
        assertEquals( 500, obj.get( "status" ).getAsInt() );
    }

    @Test
    void createRecordsCurrentUserAsCreatedBy() throws Exception {
        final ApiKeyService.Record record = new ApiKeyService.Record(
                9, "h", "alice", null, ApiKeyService.Scope.TOOLS,
                Instant.now(), "ops-user", null, null, null, false, null );
        when( mockService.generate( anyString(), any(), any( ApiKeyService.Scope.class ), any() ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_t", record ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "principalLogin", "janne" );
        body.addProperty( "scope", "tools" );

        final HttpServletRequest request = createRequest( null, body.toString() );
        final Principal principal = mock( Principal.class );
        when( principal.getName() ).thenReturn( "ops-user" );
        Mockito.doReturn( principal ).when( request ).getUserPrincipal();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        verify( mockService ).generate( Mockito.eq( "janne" ), Mockito.isNull(),
                Mockito.eq( ApiKeyService.Scope.TOOLS ), Mockito.eq( "ops-user" ) );
    }

    // ----- DELETE -----

    @Test
    void revokeSucceeds() throws Exception {
        when( mockService.revoke( Mockito.eq( 42 ), any() ) ).thenReturn( true );

        final JsonObject obj = gson.fromJson( doDelete( "42" ), JsonObject.class );
        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( 42, obj.get( "id" ).getAsInt() );
    }

    @Test
    void revokeReturns404WhenAlreadyRevokedOrMissing() throws Exception {
        when( mockService.revoke( anyInt(), any() ) ).thenReturn( false );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( createRequest( "99", null ), response );

        verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
    }

    @Test
    void revokeRejectsMissingId() throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( createRequest( null, null ), response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void revokeRejectsNonNumericId() throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( createRequest( "not-a-number", null ), response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void adminEndpointIsNotCrossOriginAllowed() {
        assertFalse( servlet.isCrossOriginAllowed() );
    }

    // ----- POST /admin/apikeys/bulk-action -----

    @Test
    void bulkRevokeAllSucceed() throws Exception {
        when( mockService.revoke( 10, null ) ).thenReturn( true );
        when( mockService.revoke( 11, null ) ).thenReturn( true );

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "10" );
        ids.add( "11" );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 2, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 0, obj.getAsJsonArray( "failed" ).size() );
        assertTrue( obj.get( "message" ).getAsString().contains( "2 of 2" ) );
    }

    @Test
    void bulkRevokePartialFailure() throws Exception {
        when( mockService.revoke( 10, null ) ).thenReturn( true );
        when( mockService.revoke( 11, null ) ).thenReturn( false ); // already revoked

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "10" );
        ids.add( "11" );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( "10", obj.getAsJsonArray( "succeeded" ).get( 0 ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size() );
        final JsonObject failedItem = obj.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject();
        assertEquals( "11", failedItem.get( "id" ).getAsString() );
        assertTrue( failedItem.get( "error" ).getAsString().toLowerCase().contains( "revoked" ) );
    }

    @Test
    void bulkRevokeRejectsMissingAction() throws Exception {
        final JsonObject body = new JsonObject();
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "10" );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void bulkRevokeRejectsUnknownAction() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "delete" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "10" );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void bulkRevokeRejectsMissingIds() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void bulkRevokeRejectsEmptyIds() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );
        body.add( "ids", new com.google.gson.JsonArray() );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void bulkRevokeHandlesNonNumericIdAsFailure() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "not-a-number" );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 0, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size() );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void bulkRevokeHandlesBlankIdAsFailure() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "   " );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 0, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size() );
        final JsonObject failedItem = obj.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject();
        assertTrue( failedItem.get( "error" ).getAsString().contains( "non-blank" ) );
        Mockito.verifyNoInteractions( mockService );
    }

    @Test
    void bulkRevokeHandlesServiceExceptionAsFailure() throws Exception {
        Mockito.when( mockService.revoke( 99, null ) ).thenThrow( new RuntimeException( "db unavailable" ) );

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "revoke" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "99" );
        body.add( "ids", ids );

        final JsonObject obj = gson.fromJson( doBulkPost( body.toString() ), JsonObject.class );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 0, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size() );
        final JsonObject failedItem = obj.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject();
        assertEquals( "99", failedItem.get( "id" ).getAsString() );
        assertEquals( "Could not revoke this key; see the server log.", failedItem.get( "error" ).getAsString(),
            "no exception text reaches the response" );
    }


    // ----- principalExists() (real, unoverridden method) -----

    @Test
    void principalExistsReturnsTrueForRealUserInDatabase() {
        // A plain instance (no test override) sharing the same real TestEngine,
        // so getSubsystems().auth().users() resolves to the actual UserManager.
        final AdminApiKeysResource plain = new AdminApiKeysResource( engine );

        assertTrue( plain.principalExists( "admin" ),
                "The seeded 'admin' account should resolve via the real UserManager" );
        assertFalse( plain.principalExists( "totally-bogus-user-xyz" ),
                "A nonexistent login should not resolve" );
    }

    @Test
    void principalExistsReturnsFalseWhenUserManagerIsNull() {
        final AdminApiKeysResource stub = new AdminApiKeysResource( null ) {
            @Override protected WikiSubsystems getSubsystems() {
                final WikiSubsystems subs = Mockito.mock( WikiSubsystems.class );
                final AuthSubsystem.Services auth =
                        new AuthSubsystem.Services( null, null, null, null, null, null, null, null );
                Mockito.when( subs.auth() ).thenReturn( auth );
                return subs;
            }
        };

        assertFalse( stub.principalExists( "anyone" ) );
    }

    @Test
    void principalExistsReturnsFalseWhenUserDatabaseIsNull() {
        final UserManager userManagerNullDb = Mockito.mock( UserManager.class );
        Mockito.when( userManagerNullDb.getUserDatabase() ).thenReturn( null );
        final AdminApiKeysResource stub = new AdminApiKeysResource( null ) {
            @Override protected WikiSubsystems getSubsystems() {
                final WikiSubsystems subs = Mockito.mock( WikiSubsystems.class );
                final AuthSubsystem.Services auth =
                        new AuthSubsystem.Services( null, null, userManagerNullDb, null, null, null, null, null );
                Mockito.when( subs.auth() ).thenReturn( auth );
                return subs;
            }
        };

        assertFalse( stub.principalExists( "anyone" ) );
    }

    @Test
    void principalExistsReturnsFalseWhenUserDatabaseThrowsNoSuchPrincipal() throws Exception {
        final UserDatabase throwingDb = Mockito.mock( UserDatabase.class );
        Mockito.when( throwingDb.findByLoginName( "ghost" ) ).thenThrow( new NoSuchPrincipalException( "ghost" ) );
        final UserManager userManager = Mockito.mock( UserManager.class );
        Mockito.when( userManager.getUserDatabase() ).thenReturn( throwingDb );
        final AdminApiKeysResource stub = new AdminApiKeysResource( null ) {
            @Override protected WikiSubsystems getSubsystems() {
                final WikiSubsystems subs = Mockito.mock( WikiSubsystems.class );
                final AuthSubsystem.Services auth =
                        new AuthSubsystem.Services( null, null, userManager, null, null, null, null, null );
                Mockito.when( subs.auth() ).thenReturn( auth );
                return subs;
            }
        };

        assertFalse( stub.principalExists( "ghost" ) );
    }

    // ----- Helper methods -----

    @Test
    void getWithAPathSegmentIs404NotTheList() throws Exception {
        for ( final String id : new String[] { "abc", "99999999999", "5" } ) {
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter sw = new StringWriter();
            Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
            servlet.doGet( createRequest( id, null ), response );
            final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
            assertEquals( 404, obj.get( "status" ).getAsInt(), id + " -> " + sw );
        }
    }

    private String doGet() throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doGet( createRequest( null, null ), response );
        return sw.toString();
    }

    private String doPost( final String body ) throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doPost( createRequest( null, body ), response );
        return sw.toString();
    }

    private String doBulkPost( final String body ) throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/admin/apikeys/bulk-action" );
        Mockito.doReturn( "/bulk-action" ).when( request ).getPathInfo();
        if ( body != null ) {
            try {
                Mockito.doReturn( new BufferedReader( new StringReader( body ) ) ).when( request ).getReader();
            } catch ( final Exception e ) {
                throw new RuntimeException( e );
            }
        }
        servlet.doPost( request, response );
        return sw.toString();
    }

    private String doDelete( final String pathId ) throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doDelete( createRequest( pathId, null ), response );
        return sw.toString();
    }

    private HttpServletRequest createRequest( final String pathId, final String body ) {
        final String path = pathId != null ? "/admin/apikeys/" + pathId : "/admin/apikeys";
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( path );
        Mockito.doReturn( pathId != null ? "/" + pathId : null ).when( request ).getPathInfo();
        if ( body != null ) {
            try {
                Mockito.doReturn( new BufferedReader( new StringReader( body ) ) ).when( request ).getReader();
            } catch ( final Exception e ) {
                throw new RuntimeException( e );
            }
        }
        return request;
    }

    // ----- a stored key whose scope this build does not know -----




    @Test
    void aKeyWithAnUnknownStoredScopeIsStillRevocableByAnAdmin() throws Exception {
        final AdminApiKeysResource real = RestTestSupport.initServlet( e -> new AdminApiKeysResource( e ), engine );
        when( mockService.findById( 42 ) ).thenReturn( Optional.of( new ApiKeyService.Record( 42, "h", "alice", "w",
            ApiKeyService.Scope.UNKNOWN, Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, false, null ) ) );
        when( mockService.revoke( Mockito.eq( 42 ), any() ) ).thenReturn( true );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        real.doDelete( createRequest( "42", null ), response );
        assertTrue( sw.toString().contains( "\"success\"" ), sw.toString() );
        Mockito.verify( mockService ).revoke( Mockito.eq( 42 ), any() );
    }
}
