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

import com.wikantik.auth.apikeys.AgentTokenAuth;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.jdbc.testing.FaultInjectingDataSource;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@RequiresPostgres
class AttachmentApiKeyFilterTest {

    private ApiKeyService keys;
    private AttachmentApiKeyFilter filter;
    private FilterChain chain;
    private HttpServletResponse resp;
    private StringWriter body;
    private final AtomicInteger status = new AtomicInteger( 0 );

    @BeforeEach
    void setUp() throws Exception {
        keys = new ApiKeyService( PostgresTestDb.createDataSource() );
        filter = new AttachmentApiKeyFilter( () -> keys );
        chain = Mockito.mock( FilterChain.class );
        resp = Mockito.mock( HttpServletResponse.class );
        body = new StringWriter();
        Mockito.doReturn( new PrintWriter( body ) ).when( resp ).getWriter();
        Mockito.doAnswer( inv -> {
            status.set( inv.getArgument( 0 ) );
            return null;
        } ).when( resp ).setStatus( Mockito.anyInt() );
    }

    private HttpServletRequest request( final String authorization ) {
        final HttpServletRequest req = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( authorization ).when( req ).getHeader( "Authorization" );
        Mockito.doReturn( "10.0.0.1" ).when( req ).getRemoteAddr();
        final Map< String, Object > attrs = new HashMap<>();
        Mockito.doAnswer( inv -> attrs.put( inv.getArgument( 0 ), inv.getArgument( 1 ) ) ).when( req )
            .setAttribute( Mockito.anyString(), Mockito.any() );
        Mockito.doAnswer( inv -> attrs.get( ( String ) inv.getArgument( 0 ) ) ).when( req )
            .getAttribute( Mockito.anyString() );
        return req;
    }

    private String token( final ApiKeyService.Scope scope ) {
        return keys.generate( "alice", "k", scope, "admin" ).plaintext();
    }

    private void run( final HttpServletRequest req ) throws Exception {
        filter.doFilter( req, resp, chain );
        resp.getWriter().flush();
    }

    private void reset() {
        status.set( 0 );
        body.getBuffer().setLength( 0 );
    }

    @Test
    void noBearerAndBasicPassThroughUntouched() throws Exception {
        final HttpServletRequest none = request( null );
        run( none );
        Mockito.verify( chain ).doFilter( none, resp );
        final HttpServletRequest basic = request( "Basic YTpi" );
        run( basic );
        Mockito.verify( chain ).doFilter( basic, resp );
        assertEquals( 0, status.get() );
    }

    @Test
    void adminAndAllAndLegacyKeysAreForwardedWithRecordAndNoPrincipal() throws Exception {
        for ( final ApiKeyService.Scope scope : new ApiKeyService.Scope[] { ApiKeyService.Scope.MCP_ADMIN,
            ApiKeyService.Scope.ALL } ) {
            final HttpServletRequest req = request( "Bearer " + token( scope ) );
            run( req );
            final ArgumentCaptor< ServletRequest > passed = ArgumentCaptor.forClass( ServletRequest.class );
            Mockito.verify( chain, Mockito.atLeastOnce() ).doFilter( passed.capture(), Mockito.eq( resp ) );
            final HttpServletRequest wrapped = ( HttpServletRequest ) passed.getValue();
            final ApiKeyService.Record rec =
                ( ApiKeyService.Record ) wrapped.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD );
            assertEquals( scope, rec.scope() );
            assertEquals( "alice", rec.principalLogin() );
            assertNull( wrapped.getUserPrincipal() );
            assertNull( wrapped.getRemoteUser() );
            assertEquals( ApiKeyPrincipalRequest.AUTH_TYPE, wrapped.getAuthType() );
        }
        assertEquals( 0, status.get() );
    }

    @Test
    void mixedCaseSchemeIsStillBearer() throws Exception {
        run( request( "bearer nope" ) );
        assertEquals( 401, status.get() );
    }

    @Test
    void unknownMalformedAndEmptyKeysAre401() throws Exception {
        for ( final String header : new String[] { "Bearer wkk_not-a-real-token", "Bearer ", "Bearer", "Bearer    " } ) {
            reset();
            run( request( header ) );
            assertEquals( 401, status.get(), header );
            assertEquals( "{\"error\":\"Invalid API key\"}", body.toString(), header );
        }
        Mockito.verify( chain, Mockito.never() ).doFilter( Mockito.any(), Mockito.any() );
    }

    @Test
    void revokedKeyIs401() throws Exception {
        final ApiKeyService.Generated g = keys.generate( "alice", "k", ApiKeyService.Scope.MCP_ADMIN, "admin" );
        run( request( "Bearer " + g.plaintext() ) );
        keys.revoke( g.record().id(), "admin" );
        reset();
        run( request( "Bearer " + g.plaintext() ) );
        assertEquals( 401, status.get() );
        Mockito.verify( chain, Mockito.times( 1 ) ).doFilter( Mockito.any(), Mockito.eq( resp ) );
    }

    @Test
    void narrowScopesAre403() throws Exception {
        for ( final ApiKeyService.Scope scope : new ApiKeyService.Scope[] { ApiKeyService.Scope.MCP_READ,
            ApiKeyService.Scope.TOOLS, ApiKeyService.Scope.WORK } ) {
            reset();
            run( request( "Bearer " + token( scope ) ) );
            assertEquals( 403, status.get(), scope.wire() );
            assertEquals( "{\"error\":\"Key not authorized for attachments\"}", body.toString(), scope.wire() );
        }
        Mockito.verify( chain, Mockito.never() ).doFilter( Mockito.any(), Mockito.any() );
    }

    @Test
    void denialBodiesArePinnedByteForByte() {
        assertEquals( "{\"error\":\"Invalid API key\"}", ApiKeyRequests.INVALID_KEY_BODY );
        assertEquals( "{\"error\":\"Service temporarily unavailable\"}", ApiKeyRequests.UNAVAILABLE_BODY );
    }

    @Test
    void agentTokenIs403() throws Exception {
        assertTrue( AgentTokenAuth.isAgentToken( "wka_something" ) );
        run( request( "Bearer wka_something" ) );
        assertEquals( 403, status.get() );
        assertEquals( "{\"error\":\"Key not authorized for attachments\"}", body.toString() );
        Mockito.verify( chain, Mockito.never() ).doFilter( Mockito.any(), Mockito.any() );
    }

    @Test
    void noKeyServiceIs401() throws Exception {
        keys = null;
        run( request( "Bearer wkk_whatever" ) );
        assertEquals( 401, status.get() );
    }

    @Test
    void keyLookupFailureIs503AndRecovers() throws Exception {
        final FaultInjectingDataSource faulty = new FaultInjectingDataSource( PostgresTestDb.createDataSource() );
        keys = new ApiKeyService( faulty );
        final String token = token( ApiKeyService.Scope.MCP_ADMIN );
        faulty.reset();
        faulty.failOn( 1, new IllegalStateException( "test: database blip" ) );
        run( request( "Bearer " + token ) );
        assertEquals( 503, status.get() );
        assertEquals( "{\"error\":\"Service temporarily unavailable\"}", body.toString() );
        Mockito.verify( chain, Mockito.never() ).doFilter( Mockito.any(), Mockito.any() );
        run( request( "Bearer " + token ) );
        Mockito.verify( chain ).doFilter( Mockito.any( ApiKeyRequests.KeyRequest.class ), Mockito.eq( resp ) );
    }
}
