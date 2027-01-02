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

import com.wikantik.auth.apikeys.ApiCallEvent;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Which calls to the REST paths that take a key write {@code api_called}, and with which route (SA-114). */
class ApiCalledOnRestTest {

    private static BearerScopeFilter filterFor( final String path, final ApiKeyService keys ) {
        if ( path.startsWith( "/api/attachments" ) ) {
            return new AttachmentApiKeyFilter( () -> keys );
        }
        return path.startsWith( "/api/briefing" ) ? new BriefingApiKeyFilter( () -> keys ) : new PinsApiKeyFilter( () -> keys, true );
    }

    /** @param scope the scope of the key sent; null for a key nobody knows */
    private static List< Map< String, String > > call( final String path, final String authorization, final Scope scope )
            throws Exception {
        return call( "POST", path, authorization, scope );
    }

    private static List< Map< String, String > > call( final String method, final String path, final String authorization,
                                                       final Scope scope ) throws Exception {
        final ApiKeyService keys = mock( ApiKeyService.class );
        when( keys.verify( "wkk_x" ) ).thenReturn( scope == null ? Optional.empty() : Optional.of( new ApiKeyService.Record(
                5, "h", "alice", "label", scope, Instant.now(), "admin", null, null, null, false, null ) ) );
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getMethod() ).thenReturn( method );
        when( request.getRequestURI() ).thenReturn( path );
        when( request.getHeader( "Authorization" ) ).thenReturn( authorization );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        when( response.getWriter() ).thenReturn( new PrintWriter( new StringWriter() ) );
        when( response.getStatus() ).thenReturn( 200 );
        doAnswer( i -> when( response.getStatus() ).thenReturn( i.< Integer >getArgument( 0 ) ) )
                .when( response ).setStatus( anyInt() );
        return ReaderEventCapture.capture( ApiCallEvent.LOGGER_NAME,
                () -> filterFor( path, keys ).doFilter( request, response, ( q, s ) -> { } ) );
    }

    @ParameterizedTest
    @CsvSource( {
        "/api/briefing,                            MCP_AGENT, /api/briefing",
        "/api/attachments/SecretPlans,             MCP_ADMIN, /api/attachments/{page}",
        "/api/attachments/SecretPlans/plan.pdf,    MCP_ADMIN, /api/attachments/{page}/{file}",
        "/api/attachments/Blog/Jan/plan.pdf,       MCP_ADMIN, /api/attachments/{page}/{file}",
        "/api/pins/check,                          ATTEST,    /api/pins/check",
        "/api/pins/changes,                        ATTEST,    /api/pins/changes",
        "/api/pins/pages,                          ATTEST,    /api/pins/pages",
        "/api/pins/pages/01ABC,                    ATTEST,    /api/pins/pages/{id}",
        "/api/pins/wkk_pasted,                     ATTEST,    /api/pins/{other}",
        "/api/attestations,                        ATTEST,    /api/attestations" } )
    void aKnownKeysCallIsLoggedWithItsRouteAsAPattern( final String path, final Scope scope, final String route ) throws Exception {
        final List< Map< String, String > > out = call( path, "Bearer wkk_x", scope );
        assertEquals( 1, out.size(), out.toString() );
        assertEquals( route, out.get( 0 ).get( "http.route" ) );
        assertEquals( "200", out.get( 0 ).get( "http.response.status_code" ) );
        assertEquals( "5", out.get( 0 ).get( "caller.id" ) );
    }

    @Test
    void aKeyOfTheWrongScopeIsLoggedAsARefusal() throws Exception {
        final Map< String, String > e = call( "/api/briefing", "Bearer wkk_x", Scope.TOOLS ).get( 0 );
        assertEquals( "403", e.get( "http.response.status_code" ) );
        assertEquals( "failure", e.get( "event.outcome" ) );
    }

    /** SA-127, refused reads included. */
    @Test
    void aReadWithAKeyWritesNothing() throws Exception {
        assertEquals( List.of(), call( "GET", "/api/briefing", "Bearer wkk_x", Scope.MCP_AGENT ) );
        assertEquals( List.of(), call( "GET", "/api/briefing", "Bearer wkk_x", Scope.TOOLS ) );
        assertEquals( List.of(), call( "GET", "/api/attachments/P/plan.pdf", "Bearer wkk_x", Scope.MCP_ADMIN ) );
    }

    @Test
    void anUnknownKeyBasicSignInAndABrowserWriteNothing() throws Exception {
        assertEquals( List.of(), call( "/api/briefing", "Bearer wkk_x", null ) );
        assertEquals( List.of(), call( "/api/briefing", "Basic YTpi", Scope.MCP_AGENT ) );
        assertEquals( List.of(), call( "/api/briefing", null, Scope.MCP_AGENT ) );
    }
}
