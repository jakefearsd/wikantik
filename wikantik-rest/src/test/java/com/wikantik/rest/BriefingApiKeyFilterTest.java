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
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Set;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Which keys {@code /api/briefing} takes, and what such a key lets the briefing show. */
@RequiresPostgres
class BriefingApiKeyFilterTest {

    private final ApiKeyService keys = new ApiKeyService( PostgresTestDb.createDataSource() );
    private final BriefingApiKeyFilter filter = new BriefingApiKeyFilter( () -> keys );

    private static HttpServletRequest request( final String authorization ) {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getHeader( "Authorization" ) ).thenReturn( authorization );
        return request;
    }

    /** The request the filter hands on to the briefing. */
    private HttpServletRequest passedOn( final HttpServletRequest request ) throws Exception {
        final FilterChain chain = mock( FilterChain.class );
        filter.doFilter( request, mock( HttpServletResponse.class ), chain );
        final ArgumentCaptor< HttpServletRequest > passed = ArgumentCaptor.forClass( HttpServletRequest.class );
        verify( chain ).doFilter( passed.capture(), any() );
        return passed.getValue();
    }

    private String bearer( final Scope scope ) {
        return "Bearer " + keys.generate( "alice", "k", scope, "admin" ).plaintext();
    }

    private void assertRefused( final BriefingApiKeyFilter by, final String authorization, final int status, final String body )
            throws Exception {
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final StringWriter written = new StringWriter();
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        final FilterChain chain = mock( FilterChain.class );
        by.doFilter( request( authorization ), response, chain );
        verify( response ).setStatus( status );
        assertEquals( body, written.toString() );
        verify( chain, never().description( "a refused key must not reach the briefing as a guest" ) ).doFilter( any(), any() );
    }

    @Test
    void aRequestWithoutAKeyIsUntouched() throws Exception {
        for ( final String authorization : new String[] { null, "Basic YTpi" } ) {
            final HttpServletRequest request = request( authorization );
            assertSame( request, passedOn( request ) );
        }
    }

    @Test
    void aBadRevokedOrTooNarrowKeyIsRefusedNotIgnored() throws Exception {
        assertRefused( filter, "Bearer wkk_not-a-key", 401, ApiKeyRequests.INVALID_KEY_BODY );
        assertRefused( filter, "Bearer", 401, ApiKeyRequests.INVALID_KEY_BODY );
        final ApiKeyService.Generated revoked = keys.generate( "alice", "k", Scope.MCP_AGENT, "admin" );
        keys.revoke( revoked.record().id(), "admin" );
        assertRefused( filter, "Bearer " + revoked.plaintext(), 401, ApiKeyRequests.INVALID_KEY_BODY );
        assertRefused( filter, bearer( Scope.MCP_READ ), 403, BriefingApiKeyFilter.SCOPE_BODY );
        assertRefused( filter, bearer( Scope.TOOLS ), 403, BriefingApiKeyFilter.SCOPE_BODY );
    }

    @Test
    void anUnreachableKeyStoreIs503() throws Exception {
        final BriefingApiKeyFilter broken = new BriefingApiKeyFilter( () -> {
            throw new ApiKeyService.LookupFailedException( new java.sql.SQLException( "down" ) );
        } );
        assertRefused( broken, "Bearer wkk_any", 503, ApiKeyRequests.UNAVAILABLE_BODY );
    }

    @Test
    void anAgentKeyArrivesAsAKeyAndNeverAsItsOwner() throws Exception {
        for ( final Scope scope : List.of( Scope.MCP_AGENT, Scope.MCP_ADMIN, Scope.ALL ) ) {
            final HttpServletRequest passed = passedOn( request( bearer( scope ) ) );
            assertEquals( scope, ( ( ApiKeyService.Record ) passed.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) ).scope() );
            assertNull( passed.getUserPrincipal() );
            assertNull( passed.getRemoteUser() );
        }
    }

    @Test
    void theKeyOpensPrivateClustersButNotLockedPages() throws Exception {
        final TestEngine engine = TestEngine.build( with( "wikantik.access.privateClusters", "secret-lab" ) );
        try {
            engine.saveText( "BriefPrivate", "---\ncluster: secret-lab\n---\nBody.\n" );
            engine.saveText( "BriefLocked", "---\ncluster: secret-lab\n---\n[{ALLOW view Admin}]\n\nBody.\n" );
            engine.saveText( "BriefPublic", "Body.\n" );
            final BriefingResource resource = new BriefingResource( engine );
            final List< String > all = List.of( "BriefPrivate", "BriefLocked", "BriefPublic" );

            assertEquals( Set.of( "BriefPrivate", "BriefPublic" ),
                    resource.filterViewable( passedOn( request( bearer( Scope.MCP_AGENT ) ) ), all ) );
            assertEquals( Set.of( "BriefPublic" ), resource.filterViewable( request( null ), all ) );
        } finally {
            engine.deleteQuietly( "BriefPrivate", "BriefLocked", "BriefPublic" );
            engine.stop();
        }
    }
}
