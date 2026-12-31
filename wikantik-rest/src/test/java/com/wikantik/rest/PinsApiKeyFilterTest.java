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
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Who may call {@code /api/pins}: a bearer key holding {@code attest}, nothing else (DPA-01, DPA-07). */
@RequiresPostgres
class PinsApiKeyFilterTest {

    private final ApiKeyService keys = new ApiKeyService( PostgresTestDb.createDataSource() );
    private final PinsApiKeyFilter on = new PinsApiKeyFilter( () -> keys, true );
    private final PinsApiKeyFilter off = new PinsApiKeyFilter( () -> keys, false );

    private static HttpServletRequest request( final String authorization ) {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getHeader( "Authorization" ) ).thenReturn( authorization );
        return request;
    }

    private String bearer( final Scope scope ) {
        return "Bearer " + keys.generate( "alice", "k", scope, "admin" ).plaintext();
    }

    private static void assertRefused( final PinsApiKeyFilter filter, final String authorization, final int status,
                                       final String reason ) throws Exception {
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final StringWriter written = new StringWriter();
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        final FilterChain chain = mock( FilterChain.class );
        filter.doFilter( request( authorization ), response, chain );
        verify( response ).setStatus( status );
        final JsonObject body = JsonParser.parseString( written.toString() ).getAsJsonObject();
        assertEquals( status, body.get( "status" ).getAsInt() );
        assertEquals( reason, body.has( "reason" ) ? body.get( "reason" ).getAsString() : null );
        verify( chain, never() ).doFilter( any(), any() );
    }

    @Test
    void anAttestKeyPassesAsTheKeyAndNotAsItsOwner() throws Exception {
        final FilterChain chain = mock( FilterChain.class );
        on.doFilter( request( bearer( Scope.ATTEST ) ), mock( HttpServletResponse.class ), chain );
        final ArgumentCaptor< HttpServletRequest > passed = ArgumentCaptor.forClass( HttpServletRequest.class );
        verify( chain ).doFilter( passed.capture(), any() );
        assertNotNull( passed.getValue().getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) );
        assertNull( passed.getValue().getUserPrincipal() );
    }

    @Test
    void noKeyNoBasicAndNoBadKeyGetsIn() throws Exception {
        assertRefused( on, null, 401, null );
        assertRefused( on, "Basic YTpi", 401, null );
        assertRefused( on, "Bearer wkk_not-a-key", 401, null );
        assertRefused( on, "Bearer", 401, null );
    }

    @Test
    void aKeyOfEveryOtherScopeIsForbidden() throws Exception {
        for ( final Scope scope : Scope.values() ) {
            if ( scope != Scope.ATTEST && scope != Scope.UNKNOWN ) {
                assertRefused( on, bearer( scope ), 403, "scope" );
            }
        }
    }

    @Test
    void switchedOffEveryCallIs404BeforeAnyOtherCheck() throws Exception {
        assertRefused( off, null, 404, null );
        assertRefused( off, "Bearer wkk_not-a-key", 404, null );
        assertRefused( off, bearer( Scope.ALL ), 404, null );
        assertRefused( off, bearer( Scope.ATTEST ), 404, null );
        assertFalse( Scope.ALL.matches( Scope.ATTEST ) );
    }
}
