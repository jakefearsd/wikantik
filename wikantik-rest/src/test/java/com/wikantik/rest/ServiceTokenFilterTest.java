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
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.auth.apikeys.ApiKeyService.ServiceIdentity;
import com.wikantik.auth.apikeys.ServiceTokens;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Where a program's access token counts (SA-125), what answers a bad one, and what a good one lets its bearer read. */
class ServiceTokenFilterTest {

    private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2ln";
    private static final ServiceIdentity ONCALL = new ServiceIdentity( "https://auth.example.com/realms/internal", "sub-1" );

    private final ServiceTokens tokens = mock( ServiceTokens.class );
    private final ApiKeyService keys = mock( ApiKeyService.class );
    private final ServiceTokenFilter filter = new ServiceTokenFilter( tokens, () -> keys );
    private final HttpServletResponse response = mock( HttpServletResponse.class );
    private final StringWriter written = new StringWriter();
    private final FilterChain chain = mock( FilterChain.class );

    @BeforeEach
    void setUp() throws Exception {
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        when( tokens.check( TOKEN ) ).thenReturn( Optional.of( ONCALL ) );
    }

    private void holds( final Scope scope ) {
        when( keys.findService( ONCALL ) ).thenReturn( Optional.of( record( scope ) ) );
    }

    private static ApiKeyService.Record record( final Scope scope ) {
        return new ApiKeyService.Record( 7, null, "alice", "svc-wikantikoncall", scope, Instant.EPOCH, "admin", null, null, null, false, new ApiKeyService.Service( ONCALL, null ) );
    }

    private static HttpServletRequest request( final String method, final String uri, final String authorization ) {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getMethod() ).thenReturn( method );
        when( request.getRequestURI() ).thenReturn( uri );
        // what the container makes of the address: decoded, without ";x" parameters, doubled slashes and the context path
        when( request.getServletPath() ).thenReturn( java.net.URLDecoder.decode( uri.replaceAll( ";[^/]*", "" ), java.nio.charset.StandardCharsets.UTF_8 )
                .replaceAll( "//+", "/" ).replaceFirst( "^/wiki-app", "" ) );
        when( request.getHeader( "Authorization" ) ).thenReturn( authorization );
        return request;
    }

    private HttpServletRequest passedOn( final HttpServletRequest request ) throws Exception {
        filter.doFilter( request, response, chain );
        final ArgumentCaptor< HttpServletRequest > passed = ArgumentCaptor.forClass( HttpServletRequest.class );
        verify( chain ).doFilter( passed.capture(), any() );
        return passed.getValue();
    }

    private void assertRefused( final int status, final String body ) throws Exception {
        filter.doFilter( request( "GET", "/api/pages/Runbook", "Bearer " + TOKEN ), response, chain );
        verify( response ).setStatus( status );
        assertEquals( body, written.toString() );
        verify( chain, never().description( "a refused token must not read as a guest" ) ).doFilter( any(), any() );
    }

    @ParameterizedTest
    @CsvSource( { "GET, /api/pages/Runbook", "HEAD, /api/pages/Runbook", "GET, /wiki-app/api/pages/Run%20book", "GET, /api/structure/pages",
            "GET, /api/structure/pages;x=1", "GET, /api//pages/Runbook", "GET, /api;a=b/pages/Runbook;c", "GET, /api/%70ages/Runbook" } )
    void aKnownProgramArrivesAsItselfAndNeverAsItsOwner( final String method, final String uri ) throws Exception {
        holds( Scope.MCP_READ );
        final HttpServletRequest passed = passedOn( request( method, uri, "bearer " + TOKEN ) );
        assertEquals( record( Scope.MCP_READ ), passed.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) );
        assertNull( passed.getUserPrincipal() );
        assertNull( passed.getRemoteUser() );
        verify( response ).setHeader( "Cache-Control", "private, no-store" );
    }

    /** Everywhere else a token is what it was before: nothing. */
    @ParameterizedTest
    @CsvSource( { "PUT, /api/pages/Runbook", "DELETE, /api/pages/Runbook", "POST, /api/structure/pages", "GET, /api/pages", "GET, /api/pages/",
            "GET, /api/pages/Runbook/similar", "GET, /api/pages/Runbook%2Fsimilar", "GET, /api/pages/Runbook%2fblocks",
            "GET, /api/pages/by-id/01X", "GET, /api/structure/clusters", "GET, /api/structure/pages/x", "GET, /api/pages/x/api/structure/pages", "GET, /api/search" } )
    void noOtherPathOrMethodTakesOne( final String method, final String uri ) throws Exception {
        final HttpServletRequest request = request( method, uri, "Bearer " + TOKEN );
        assertSame( request, passedOn( request ) );
        verifyNoInteractions( tokens, keys );
    }

    @Test
    void otherCredentialsAreLeftAsTheyWere() throws Exception {
        for ( final String authorization : new String[] { null, "Basic YTpi", "Bearer wkk_abc", "Bearer" } ) {
            final HttpServletRequest request = request( "GET", "/api/pages/Runbook", authorization );
            final FilterChain next = mock( FilterChain.class );
            filter.doFilter( request, response, next );
            verify( next ).doFilter( request, response );
        }
        verifyNoInteractions( tokens, keys );
    }

    /** A program that is read as a guest copies the public pages and believes that it worked. */
    @ParameterizedTest
    @CsvSource( { "GET, /api/pages/Runbook", "HEAD, /api/pages/Runbook", "GET, /api/structure/pages" } )
    void aWikiThatTakesNoTokensSaysSo( final String method, final String uri ) throws Exception {
        for ( final String sent : new String[] { TOKEN, "eyJhbGciOiJSUzI1NiJ9.cut-short", "eyJhbGciOiJkaXIifQ.a.b.c.d" } ) {
            final HttpServletResponse answer = mock( HttpServletResponse.class );
            final StringWriter body = new StringWriter();
            when( answer.getWriter() ).thenReturn( new PrintWriter( body ) );
            new ServiceTokenFilter( null, () -> keys ).doFilter( request( method, uri, "Bearer " + sent ), answer, chain );
            verify( answer ).setStatus( 401 );
            assertEquals( ServiceTokenFilter.NO_TOKENS_BODY, body.toString() );
        }
        verifyNoInteractions( chain, keys );
    }

    @Test
    void aWikiThatTakesNoTokensLeavesEverythingElseAsItWas() throws Exception {
        final ServiceTokenFilter off = new ServiceTokenFilter( null, () -> keys );
        for ( final String authorization : new String[] { null, "Basic YTpi", "Bearer wkk_abc", "Bearer wkk_eyJ.b.c", "Bearer other", "Bearer" } ) {
            final HttpServletRequest request = request( "GET", "/api/pages/Runbook", authorization );
            final FilterChain next = mock( FilterChain.class );
            off.doFilter( request, response, next );
            verify( next ).doFilter( request, response );
        }
        final HttpServletRequest elsewhere = request( "GET", "/api/search", "Bearer " + TOKEN );
        off.doFilter( elsewhere, response, chain );
        verify( chain ).doFilter( elsewhere, response );
        verifyNoInteractions( keys );
    }

    @Test
    void aBadTokenIsRefused() throws Exception {
        when( tokens.check( TOKEN ) ).thenReturn( Optional.empty() );
        assertRefused( 401, ServiceTokenFilter.INVALID_TOKEN_BODY );
    }

    @Test
    void aGoodTokenWithoutARecordIsRefused() throws Exception {
        when( keys.findService( ONCALL ) ).thenReturn( Optional.empty() );
        assertRefused( 403, ServiceTokenFilter.UNKNOWN_CALLER_BODY );
    }

    @Test
    void aRecordThatMayNotReadPagesIsRefused() throws Exception {
        holds( Scope.UNKNOWN );
        assertRefused( 403, ServiceTokenFilter.UNKNOWN_CALLER_BODY );
    }

    @Test
    void whatCannotBeCheckedNowMayBeTriedAgain() throws Exception {
        when( keys.findService( ONCALL ) ).thenThrow( new ApiKeyService.LookupFailedException( new java.sql.SQLException( "down" ) ) );
        assertRefused( 503, ApiKeyRequests.UNAVAILABLE_BODY );
    }

    @Test
    void theProvidersKeysMissingIs503() throws Exception {
        when( tokens.check( TOKEN ) ).thenThrow( mock( ServiceTokens.KeysUnavailableException.class ) );
        assertRefused( 503, ApiKeyRequests.UNAVAILABLE_BODY );
    }

    @Test
    void withNoKeyStoreNobodyIsKnown() throws Exception {
        new ServiceTokenFilter( tokens, () -> null ).doFilter( request( "GET", "/api/pages/Runbook", "Bearer " + TOKEN ), response, chain );
        verify( response ).setStatus( 503 );
        verify( chain, never() ).doFilter( any(), any() );
    }

    /** The scope decides, as it does for a key at the knowledge endpoint: mcp_read reads as a signed-out reader. */
    @Test
    void mcpAgentOpensPrivateClustersButNotLockedPages() throws Exception {
        final TestEngine engine = TestEngine.build( with( "wikantik.access.privateClusters", "secret-lab" ) );
        try {
            engine.saveText( "SvcPrivate", "---\ncluster: secret-lab\n---\nBody.\n" );
            engine.saveText( "SvcLocked", "---\ncluster: secret-lab\n---\n[{ALLOW view Admin}]\n\nBody.\n" );
            engine.saveText( "SvcPublic", "Body.\n" );
            final RestServletBase resource = new PageResource( engine );
            final List< String > all = List.of( "SvcPrivate", "SvcLocked", "SvcPublic" );

            final HttpServletRequest agent = as( record( Scope.MCP_AGENT ) );
            assertEquals( Set.of( "SvcPrivate", "SvcPublic" ), resource.filterViewable( agent, all ) );
            assertFalse( resource.isHiddenAsMissing( agent, "SvcPrivate" ) );
            assertTrue( resource.checkPagePermission( agent, response, "SvcPrivate", "view" ) );
            assertFalse( resource.checkPagePermission( agent, response, "SvcLocked", "view" ) );
            assertFalse( resource.hasPagePermission( agent, "SvcPrivate", "edit" ), "it reads; it never writes" );

            engine.saveText( "SvcHost", "[{InsertPage page='SvcPrivate'}]()\n" );
            assertTrue( rendered( engine, Scope.MCP_AGENT ).contains( "Body." ), "the drawn page shows what the program may see" );
            assertFalse( rendered( engine, Scope.MCP_READ ).contains( "Body." ) );

            final HttpServletRequest reader = as( record( Scope.MCP_READ ) );
            assertEquals( Set.of( "SvcPublic" ), resource.filterViewable( reader, all ) );
            assertTrue( resource.isHiddenAsMissing( reader, "SvcPrivate" ) );

            final ApiKeyService.Record key = new ApiKeyService.Record( 8, "h", "alice", "k", Scope.MCP_AGENT, Instant.EPOCH, "admin", null, null, null, false, null );
            assertEquals( Set.of( "SvcPublic" ), resource.filterViewable( as( key ), all ), "a key opens no more here than before" );
        } finally {
            engine.deleteQuietly( "SvcPrivate", "SvcLocked", "SvcPublic", "SvcHost" );
            engine.stop();
        }
    }

    private static String rendered( final TestEngine engine, final Scope scope ) throws Exception {
        final HttpServletRequest plain = com.wikantik.HttpMockFactory.createIsolatedHttpRequest( "/api/pages/SvcHost" );
        doReturn( "/SvcHost" ).when( plain ).getPathInfo();
        doReturn( "true" ).when( plain ).getParameter( "render" );
        final StringWriter body = new StringWriter();
        final HttpServletResponse answer = com.wikantik.HttpMockFactory.createHttpResponse();
        doReturn( new PrintWriter( body ) ).when( answer ).getWriter();
        new PageResource( engine ).doGet( new ApiKeyRequests.KeyRequest( plain, record( scope ) ), answer );
        return com.google.gson.JsonParser.parseString( body.toString() ).getAsJsonObject().get( "contentHtml" ).getAsString();
    }

    private static HttpServletRequest as( final ApiKeyService.Record record ) {
        return new ApiKeyRequests.KeyRequest( com.wikantik.HttpMockFactory.createIsolatedHttpRequest( "/api/pages/x" ), record );
    }
}
