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

import com.wikantik.TestEngine;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SelfApiKeysResourceTest {

    private TestEngine engine;
    private ApiKeyService mockService;
    private String stubLogin;            // null => anonymous
    private boolean stubAdmin;           // true => caller holds AllPermission

    private SelfApiKeysResource newServlet() throws Exception {
        final SelfApiKeysResource servlet = new SelfApiKeysResource( engine ) {
            @Override
            String authenticatedLogin( final HttpServletRequest request ) {
                return stubLogin;
            }
            @Override
            boolean callerIsAdmin( final HttpServletRequest request ) {
                return stubAdmin;
            }
        };
        return servlet;
    }

    private static ApiKeyService.Record rec( final int id, final String principal,
            final String label, final ApiKeyService.Scope scope ) {
        return new ApiKeyService.Record( id, "hash" + id, principal, label, scope,
                Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, false, null );
    }

    private static HttpServletResponse mockResponse( final StringWriter sw ) throws Exception {
        final HttpServletResponse response = mock( HttpServletResponse.class );
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        return response;
    }

    @BeforeEach
    void setUp() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        engine = new TestEngine( props );
        mockService = mock( ApiKeyService.class );
        ApiKeyServiceHolder.setForTesting( mockService );
        stubLogin = "alice";
        stubAdmin = false;
    }

    private HttpServletRequest postRequest( final String pathInfo, final String body ) throws Exception {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( pathInfo );
        if ( body != null ) {
            when( request.getReader() ).thenReturn( new java.io.BufferedReader( new java.io.StringReader( body ) ) );
        }
        return request;
    }

    private void stubGenerate( final ApiKeyService.Scope scope ) {
        when( mockService.generate( eq( "alice" ), any(), eq( scope ), eq( "alice" ) ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_SECRET", rec( 9, "alice", "x", scope ) ) );
    }

    @AfterEach
    void tearDown() {
        ApiKeyServiceHolder.setForTesting( null );
        if ( engine != null ) engine.stop();
    }

    @Test
    void getListsOnlyCallersKeysAndNeverHashOrPrincipal() throws Exception {
        when( mockService.listByPrincipal( "alice" ) )
                .thenReturn( List.of( rec( 1, "alice", "laptop", ApiKeyService.Scope.TOOLS ) ) );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( null );
        final StringWriter sw = new StringWriter();

        servlet.doGet( request, mockResponse( sw ) );

        verify( mockService ).listByPrincipal( "alice" );
        final String json = sw.toString();
        // GSON.setPrettyPrinting() emits "key": "value" (with space after colon)
        assertTrue( json.contains( "\"label\": \"laptop\"" ) );
        assertTrue( json.contains( "\"scope\": \"tools\"" ) );
        assertFalse( json.contains( "hash" ), "key_hash must never be serialized" );
        assertFalse( json.contains( "agentKey" ) || json.contains( "\"agent\"" ),
            "listingsCarryNoAgentFields: an agent's credential is not an API key and is not listed here" );
    }

    @Test
    void getRejectsAnonymousWith401() throws Exception {
        stubLogin = null;
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( null );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doGet( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_UNAUTHORIZED );
        verify( mockService, never() ).listByPrincipal( anyString() );
    }

    @Test
    void postRejectsAnonymousWith401() throws Exception {
        stubLogin = null;
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( null );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_UNAUTHORIZED );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void deleteRejectsAnonymousWith401() throws Exception {
        stubLogin = null;
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( "/7" );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doDelete( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_UNAUTHORIZED );
        verify( mockService, never() ).findById( anyInt() );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
    }

    @Test
    void postGeneratesKeyBoundToCallerAndReturnsTokenOnce() throws Exception {
        stubAdmin = true;
        final ApiKeyService.Record r = rec( 7, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN );
        when( mockService.generate( eq( "alice" ), eq( "ci" ), eq( ApiKeyService.Scope.MCP_ADMIN ), eq( "alice" ) ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_SECRET", r ) );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( null );
        when( request.getReader() ).thenReturn( new java.io.BufferedReader(
                new java.io.StringReader( "{\"label\":\"ci\",\"scope\":\"mcp\"}" ) ) );
        final StringWriter sw = new StringWriter();

        servlet.doPost( request, mockResponse( sw ) );

        verify( mockService ).generate( "alice", "ci", ApiKeyService.Scope.MCP_ADMIN, "alice" );
        assertTrue( sw.toString().contains( "wkk_SECRET" ) );
        assertFalse( sw.toString().contains( "internalBaseUrl" ), "no inside address is set" );
    }

    /** ICL-04: a new key and a rotated one come with the address a program is to use. */
    @Test
    void aTokenComesWithTheInsideAddressWhenOneIsSet() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.internal.baseURL", "http://wiki.lan:8080" );
        stubGenerate( ApiKeyService.Scope.TOOLS );
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "x", ApiKeyService.Scope.TOOLS ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( true );
        for ( final HttpServletRequest request : List.of( postRequest( null, "{\"scope\":\"tools\"}" ), postRequest( "/7/rotate", null ) ) ) {
            final StringWriter sw = new StringWriter();
            newServlet().doPost( request, mockResponse( sw ) );
            assertTrue( sw.toString().contains( "\"http://wiki.lan:8080\"" ), sw.toString() );
        }
    }

    @Test
    void rotateRevokesOwnKeyThenIssuesReplacement() throws Exception {
        stubAdmin = true;
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( true );
        when( mockService.generate( "alice", "ci", ApiKeyService.Scope.MCP_ADMIN, "alice" ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_NEW", rec( 8, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( "/7/rotate" );
        final StringWriter sw = new StringWriter();

        servlet.doPost( request, mockResponse( sw ) );

        verify( mockService ).revoke( 7, "alice" );
        verify( mockService ).generate( "alice", "ci", ApiKeyService.Scope.MCP_ADMIN, "alice" );
        assertTrue( sw.toString().contains( "wkk_NEW" ) );
    }

    @Test
    void rotateOfAnotherUsersKeyReturns404AndDoesNotRevoke() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "bob", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( "/7/rotate" );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    /** SA-125: the record of a calling program names its owner but is an administrator's: rotating it here would mint a key from it. */
    @Test
    void aCallingProgramsRecordIsNotOneOfItsOwnersKeys() throws Exception {
        stubAdmin = true;
        final ApiKeyService.Record program = new ApiKeyService.Record( 7, null, "alice", "svc-x", ApiKeyService.Scope.MCP_AGENT,
                java.time.Instant.EPOCH, "admin", null, null, null, false, new ApiKeyService.Service( new ApiKeyService.ServiceIdentity( "https://auth.example.com", "sub-1" ), null ) );
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( program ) );
        when( mockService.listByPrincipal( "alice" ) ).thenReturn( List.of( program, rec( 8, "alice", "my-key", ApiKeyService.Scope.TOOLS ) ) );
        final HttpServletRequest get = mock( HttpServletRequest.class );
        final StringWriter listed = new StringWriter();
        newServlet().doGet( get, mockResponse( listed ) );
        assertTrue( listed.toString().contains( "my-key" ), "control: " + listed );
        assertFalse( listed.toString().contains( "svc-x" ), listed.toString() );

        final HttpServletResponse rotated = mockResponse( new StringWriter() );
        newServlet().doPost( postRequest( "/7/rotate", null ), rotated );
        verify( rotated ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        final HttpServletRequest delete = mock( HttpServletRequest.class );
        when( delete.getPathInfo() ).thenReturn( "/7" );
        final HttpServletResponse deleted = mockResponse( new StringWriter() );
        newServlet().doDelete( delete, deleted );
        verify( deleted ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void deleteRevokesOwnKey() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( true );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( "/7" );
        final StringWriter sw = new StringWriter();

        servlet.doDelete( request, mockResponse( sw ) );

        verify( mockService ).revoke( 7, "alice" );
        assertTrue( sw.toString().contains( "\"success\": true" ) );
    }

    @Test
    void deleteOfAnotherUsersKeyReturns404() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "bob", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( "/7" );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doDelete( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
    }

    /** Characterisation of path dispatch edges: what each odd path answers, pinned before the PathRouteTable move. */
    @Test
    void postToAnUnknownPathReturns404() throws Exception {
        for ( final String pathInfo : new String[] { "/nope", "/7/rotate/extra", "/abc/rotate", "/7", "/7/" } ) {
            final SelfApiKeysResource servlet = newServlet();
            final HttpServletRequest request = mock( HttpServletRequest.class );
            when( request.getPathInfo() ).thenReturn( pathInfo );
            final StringWriter out = new StringWriter();
            final HttpServletResponse response = mockResponse( out );

            servlet.doPost( request, response );

            verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
            assertTrue( out.toString().contains( "Not found" ), pathInfo + ": " + out );
        }
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
    }

    /**
     * Pinned in 2.7.4: the route table drops empty path segments (as Tomcat collapses {@code //}). POST {@code //}
     * was a 404 and now generates a key; DELETE {@code //7} was a 400 and now revokes key 7.
     */
    @Test
    void doubledSlashesAreDroppedBeforeDispatch() throws Exception {
        stubAdmin = true;
        when( mockService.generate( "alice", "ci", ApiKeyService.Scope.MCP_ADMIN, "alice" ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_SECRET", rec( 9, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( true );
        final HttpServletRequest post = postRequest( "//", "{\"label\":\"ci\",\"scope\":\"mcp\"}" );
        final StringWriter posted = new StringWriter();
        final HttpServletRequest delete = mock( HttpServletRequest.class );
        when( delete.getPathInfo() ).thenReturn( "//7" );
        final StringWriter deleted = new StringWriter();

        newServlet().doPost( post, mockResponse( posted ) );
        newServlet().doDelete( delete, mockResponse( deleted ) );

        assertTrue( posted.toString().contains( "wkk_SECRET" ), posted.toString() );
        verify( mockService ).revoke( 7, "alice" );
        assertTrue( deleted.toString().contains( "\"success\": true" ), deleted.toString() );
    }

    @Test
    void deleteWithoutAWholeNumberIdReturns400() throws Exception {
        for ( final String pathInfo : new String[] { null, "/", "/abc", "/7/rotate" } ) {
            final SelfApiKeysResource servlet = newServlet();
            final HttpServletRequest request = mock( HttpServletRequest.class );
            when( request.getPathInfo() ).thenReturn( pathInfo );
            final StringWriter out = new StringWriter();
            final HttpServletResponse response = mockResponse( out );

            servlet.doDelete( request, response );

            verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
            assertTrue( out.toString().contains( "Key id required in path" ), pathInfo + ": " + out );
        }
        verify( mockService, never() ).revoke( anyInt(), anyString() );
    }

    @Test
    void postWithInvalidScopeReturns400() throws Exception {
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( null );
        when( request.getReader() ).thenReturn( new java.io.BufferedReader(
                new java.io.StringReader( "{\"label\":\"x\",\"scope\":\"bogus\"}" ) ) );
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = mockResponse( out );

        servlet.doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        assertTrue( out.toString().contains( ApiKeyService.Scope.validWireNames() ),
                "400 message must list every valid scope: " + out );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminCannotMintMcpScope() throws Exception {
        final SelfApiKeysResource servlet = newServlet();
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = mockResponse( out );

        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"mcp\"}" ), response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        final String message = com.google.gson.JsonParser.parseString( out.toString() )
                .getAsJsonObject().get( "message" ).getAsString();
        assertTrue( message.endsWith( "you may create keys with scope mcp_read, tools" ),
                "403 must name exactly the scopes the caller may mint: " + message );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminCannotMintAgentScope() throws Exception {
        final SelfApiKeysResource servlet = newServlet();
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = mockResponse( out );

        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"mcp_agent\"}" ), response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        final String message = com.google.gson.JsonParser.parseString( out.toString() )
                .getAsJsonObject().get( "message" ).getAsString();
        assertTrue( message.endsWith( "you may create keys with scope mcp_read, tools" ),
                "403 must name exactly the scopes the caller may mint: " + message );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminCannotMintAttestScope() throws Exception {
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"attest\"}" ), response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminCannotMintAllScope() throws Exception {
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"all\"}" ), response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminOmittedScopeDefaultsToMcpRead() throws Exception {
        stubGenerate( ApiKeyService.Scope.MCP_READ );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( postRequest( null, "{\"label\":\"x\"}" ), response );

        verify( response ).setStatus( HttpServletResponse.SC_CREATED );
        verify( mockService ).generate( "alice", "x", ApiKeyService.Scope.MCP_READ, "alice" );
        verify( mockService, never() ).generate( anyString(), any(), eq( ApiKeyService.Scope.ALL ), anyString() );
    }

    @Test
    void nonAdminMayMintToolsAndMcpRead() throws Exception {
        stubGenerate( ApiKeyService.Scope.TOOLS );
        stubGenerate( ApiKeyService.Scope.MCP_READ );
        final SelfApiKeysResource servlet = newServlet();

        final HttpServletResponse r1 = mockResponse( new StringWriter() );
        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"tools\"}" ), r1 );
        verify( r1 ).setStatus( HttpServletResponse.SC_CREATED );

        final HttpServletResponse r2 = mockResponse( new StringWriter() );
        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"mcp_read\"}" ), r2 );
        verify( r2 ).setStatus( HttpServletResponse.SC_CREATED );

        verify( mockService ).generate( "alice", "x", ApiKeyService.Scope.TOOLS, "alice" );
        verify( mockService ).generate( "alice", "x", ApiKeyService.Scope.MCP_READ, "alice" );
    }

    @Test
    void creatingAKeyWithAnUnrecognisedScopeIsRefused() throws Exception {
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletResponse r = mockResponse( new StringWriter() );

        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"retired\"}" ), r );

        verify( r ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void anUnknownStoredScopeKeyIsListedAsUnknownAndRefusesRotationButRevokes() throws Exception {
        final ApiKeyService.Record old = new ApiKeyService.Record( 8, "h", "alice", "old", ApiKeyService.Scope.UNKNOWN,
                java.time.Instant.parse( "2026-04-01T10:00:00Z" ), "admin", null, null, null, false, null );
        when( mockService.listByPrincipal( "alice" ) ).thenReturn( java.util.List.of( old ) );
        when( mockService.findById( 8 ) ).thenReturn( Optional.of( old ) );
        when( mockService.revoke( 8, "alice" ) ).thenReturn( true );

        final StringWriter listed = new StringWriter();
        newServlet().doGet( postRequest( null, null ), mockResponse( listed ) );
        assertTrue( listed.toString().contains( "\"scope\": \"unknown\"" ), listed.toString() );

        stubAdmin = true;
        final HttpServletResponse rotate = mockResponse( new StringWriter() );
        newServlet().doPost( postRequest( "/8/rotate", null ), rotate );
        verify( rotate ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).revoke( anyInt(), anyString() );

        final HttpServletResponse del = mockResponse( new StringWriter() );
        newServlet().doDelete( postRequest( "/8", null ), del );
        verify( mockService ).revoke( 8, "alice" );
    }

    @Test
    void adminMayMintAllScope() throws Exception {
        stubAdmin = true;
        stubGenerate( ApiKeyService.Scope.ALL );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( postRequest( null, "{\"label\":\"x\",\"scope\":\"all\"}" ), response );

        verify( response ).setStatus( HttpServletResponse.SC_CREATED );
        verify( mockService ).generate( "alice", "x", ApiKeyService.Scope.ALL, "alice" );
    }

    @Test
    void nonAdminRotateOfPrivilegedKeyIsRefusedAndKeyKept() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.MCP_ADMIN ) ) );
        final SelfApiKeysResource servlet = newServlet();
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = mockResponse( out );

        servlet.doPost( postRequest( "/7/rotate", null ), response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminRotateOfAgentKeyIsRefusedAndKeyKept() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.MCP_AGENT ) ) );
        final SelfApiKeysResource servlet = newServlet();
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = mockResponse( out );

        servlet.doPost( postRequest( "/7/rotate", null ), response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void nonAdminRotateOfSelfServiceKeySucceeds() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.TOOLS ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( true );
        stubGenerate( ApiKeyService.Scope.TOOLS );
        final SelfApiKeysResource servlet = newServlet();
        final HttpServletResponse response = mockResponse( new StringWriter() );

        servlet.doPost( postRequest( "/7/rotate", null ), response );

        verify( response ).setStatus( HttpServletResponse.SC_CREATED );
        verify( mockService ).revoke( 7, "alice" );
    }

    /** A servlet with no test seams overridden: identity and admin standing come from the real session. */
    private SelfApiKeysResource realServlet() throws Exception {
        final SelfApiKeysResource servlet = new SelfApiKeysResource( engine );
        return servlet;
    }

    private HttpServletRequest loggedInRequest( final String login, final String password, final String body ) throws Exception {
        final HttpServletRequest request = com.wikantik.HttpMockFactory.createIsolatedHttpRequest( "/api/self/apikeys" );
        when( request.getPathInfo() ).thenReturn( null );
        when( request.getReader() ).thenReturn( new java.io.BufferedReader( new java.io.StringReader( body ) ) );
        final com.wikantik.api.core.Session session = com.wikantik.api.spi.Wiki.session().find( engine, request );
        engine.getManager( com.wikantik.auth.AuthenticationManager.class ).login( session, request, login, password );
        assertTrue( session.isAuthenticated(), "test precondition: " + login + " is logged in" );
        return request;
    }

    @Test
    void realNonAdminSessionCannotMintMcpScope() throws Exception {
        final HttpServletRequest request = loggedInRequest( com.wikantik.auth.Users.JANNE,
                com.wikantik.auth.Users.JANNE_PASS, "{\"label\":\"x\",\"scope\":\"mcp\"}" );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        realServlet().doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void realAdminSessionMayMintAllScope() throws Exception {
        when( mockService.generate( eq( "admin" ), any(), eq( ApiKeyService.Scope.ALL ), eq( "admin" ) ) )
                .thenReturn( new ApiKeyService.Generated( "wkk_ADMIN", rec( 11, "admin", "x", ApiKeyService.Scope.ALL ) ) );
        final HttpServletRequest request = loggedInRequest( com.wikantik.auth.Users.ADMIN,
                com.wikantik.auth.Users.ADMIN_PASS, "{\"label\":\"x\",\"scope\":\"all\"}" );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        realServlet().doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_CREATED );
        verify( mockService ).generate( "admin", "x", ApiKeyService.Scope.ALL, "admin" );
    }

    @Test
    void realAdminSessionCannotMintAttestScope() throws Exception {
        final HttpServletRequest request = loggedInRequest( com.wikantik.auth.Users.ADMIN,
                com.wikantik.auth.Users.ADMIN_PASS, "{\"label\":\"x\",\"scope\":\"attest\"}" );
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = mockResponse( out );

        realServlet().doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        final String message = com.google.gson.JsonParser.parseString( out.toString() )
                .getAsJsonObject().get( "message" ).getAsString();
        assertTrue( message.contains( "/admin/apikeys" ), "403 must say where the key is issued: " + message );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void selfServiceRotateOfAnAttestKeyIsRefusedForAnAdminAndKeyKept() throws Exception {
        final HttpServletRequest request = loggedInRequest( com.wikantik.auth.Users.ADMIN,
                com.wikantik.auth.Users.ADMIN_PASS, "" );
        when( request.getPathInfo() ).thenReturn( "/7/rotate" );
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "admin", "ci", ApiKeyService.Scope.ATTEST ) ) );
        final HttpServletResponse response = mockResponse( new StringWriter() );

        realServlet().doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    private HttpServletResponse doPostWith( final String pathInfo, final String body, final StringWriter out )
            throws Exception {
        final HttpServletResponse response = mockResponse( out );
        newServlet().doPost( postRequest( pathInfo, body ), response );
        return response;
    }

    @Test
    void generateRefusedByTheServiceAs400CarriesItsMessage() throws Exception {
        when( mockService.generate( anyString(), any(), any(), anyString() ) )
                .thenThrow( new IllegalArgumentException( "label too long" ) );
        final StringWriter out = new StringWriter();

        final HttpServletResponse response = doPostWith( null, "{\"label\":\"x\",\"scope\":\"tools\"}", out );

        verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        assertTrue( out.toString().contains( "label too long" ), out.toString() );
    }

    @Test
    void generateFailingInTheStoreIs500WithAGenericMessage() throws Exception {
        when( mockService.generate( anyString(), any(), any(), anyString() ) )
                .thenThrow( new IllegalStateException( "jdbc detail" ) );
        final StringWriter out = new StringWriter();

        final HttpServletResponse response = doPostWith( null, "{\"label\":\"x\",\"scope\":\"tools\"}", out );

        verify( response ).setStatus( HttpServletResponse.SC_INTERNAL_SERVER_ERROR );
        assertTrue( out.toString().contains( "Key generation failed" ) );
        assertFalse( out.toString().contains( "jdbc detail" ), "store detail must not leak" );
    }

    @Test
    void rotateLosingTheRevokeRaceIs404AndIssuesNothing() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.TOOLS ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( false );
        final StringWriter out = new StringWriter();

        final HttpServletResponse response = doPostWith( "/7/rotate", null, out );

        verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        assertTrue( out.toString().contains( "Key not found or already revoked: 7" ), out.toString() );
        verify( mockService, never() ).generate( anyString(), any(), any(), anyString() );
    }

    @Test
    void rotateWhoseReissueFailsIs500AfterTheOldKeyWasRevoked() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.TOOLS ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( true );
        when( mockService.generate( "alice", "ci", ApiKeyService.Scope.TOOLS, "alice" ) )
                .thenThrow( new IllegalStateException( "db down" ) );
        final StringWriter out = new StringWriter();

        final HttpServletResponse response = doPostWith( "/7/rotate", null, out );

        verify( response ).setStatus( HttpServletResponse.SC_INTERNAL_SERVER_ERROR );
        assertTrue( out.toString().contains( "Key rotation failed" ) );
        verify( mockService ).revoke( 7, "alice" );
    }

    @Test
    void rotateWithANonNumericIdIs404() throws Exception {
        final StringWriter out = new StringWriter();
        final HttpServletResponse response = doPostWith( "/abc/rotate", null, out );
        verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        verify( mockService, never() ).revoke( anyInt(), anyString() );
    }

    @Test
    void deleteLosingTheRevokeRaceIs404() throws Exception {
        when( mockService.findById( 7 ) ).thenReturn( Optional.of( rec( 7, "alice", "ci", ApiKeyService.Scope.TOOLS ) ) );
        when( mockService.revoke( 7, "alice" ) ).thenReturn( false );
        final StringWriter out = new StringWriter();
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getPathInfo() ).thenReturn( "/7" );
        final HttpServletResponse response = mockResponse( out );

        newServlet().doDelete( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        assertTrue( out.toString().contains( "Key not found or already revoked: 7" ), out.toString() );
    }

    @Test
    void crossOriginIsNeverAllowed() throws Exception {
        assertFalse( newServlet().isCrossOriginAllowed() );
    }
}
