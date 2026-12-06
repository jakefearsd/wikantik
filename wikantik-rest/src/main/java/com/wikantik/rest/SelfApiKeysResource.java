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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Self-service REST resource: a logged-in user manages API keys bound to their OWN
 * principal. Rides the {@code /api/*} filter chain; every operation is scoped to the
 * caller's login and ownership is enforced server-side.
 *
 * <ul>
 *   <li>{@code GET    /api/self/apikeys}            — caller's active keys (metadata only)</li>
 *   <li>{@code POST   /api/self/apikeys}            — generate {label, scope}; token shown once.
 *       A caller without AllPermission may mint only {@link #SELF_SERVICE_SCOPES}</li>
 *   <li>{@code POST   /api/self/apikeys/{id}/rotate}— revoke + reissue (same label/scope)</li>
 *   <li>{@code DELETE /api/self/apikeys/{id}}       — revoke</li>
 * </ul>
 *
 * <p>A work agent's credential is not an API key and never appears here; a key with the {@code work} scope is an
 * ordinary personal key.</p>
 */
public class SelfApiKeysResource extends RestServletBase {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LogManager.getLogger( SelfApiKeysResource.class );

    /**
     * Scopes a caller without {@link AllPermission} may mint for themselves. {@code mcp_admin} and
     * {@code all} reach the admin MCP surface, so only administrators may self-mint them.
     */
    static final Set< ApiKeyService.Scope > SELF_SERVICE_SCOPES =
            Collections.unmodifiableSet( EnumSet.of( ApiKeyService.Scope.TOOLS, ApiKeyService.Scope.MCP_READ,
                    ApiKeyService.Scope.WORK ) );

    static final String SELF_SERVICE_SCOPE_NAMES = SELF_SERVICE_SCOPES.stream()
            .map( ApiKeyService.Scope::wire ).collect( Collectors.joining( ", " ) );

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    private ApiKeyService service() {
        // Pass subsystem properties so ApiKeyServiceHolder.get() can initialize the service
        // from configuration when no test override has been installed. Returns the cached
        // instance immediately when one is available (production start or test override).
        final com.wikantik.WikiSubsystems sub = getSubsystems();
        final java.util.Properties props = ( sub != null && sub.core() != null )
                ? sub.core().properties().asProperties() : null;
        return ApiKeyServiceHolder.get( props );
    }

    /**
     * Returns the caller's login name if authenticated, else {@code null}. Package-visible
     * so unit tests can inject an identity without a live session.
     */
    String authenticatedLogin( final HttpServletRequest request ) {
        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );
        return session.isAuthenticated() ? session.getLoginPrincipal().getName() : null;
    }

    /**
     * True when the caller holds {@link AllPermission} (silent check, no audit row). Package-visible
     * so unit tests can inject the decision without a live session.
     */
    boolean callerIsAdmin( final HttpServletRequest request ) {
        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );
        return AuthSubsystemBridge.fromLegacyEngine( engine ).authorization()
                .isPermitted( session, new AllPermission( engine.getApplicationName() ) );
    }

    @Override
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String login = authenticatedLogin( request );
        if ( login == null ) { unauthorized( response ); return; }
        final ApiKeyService svc = service();
        if ( svc == null ) { unavailable( response ); return; }

        final List< Map< String, Object > > rows = new ArrayList<>();
        for ( final ApiKeyService.Record r : svc.listByPrincipal( login ) ) {
            rows.add( SelfApiKeyOps.selfRow( r ) );
        }
        sendJson( response, Map.of( "keys", rows ) );
    }

    @Override
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String login = authenticatedLogin( request );
        if ( login == null ) { unauthorized( response ); return; }
        final ApiKeyService svc = service();
        if ( svc == null ) { unavailable( response ); return; }

        if ( !SegmentRouteTable.dispatch( ROUTES, new KeyCall( this, svc, login ), "POST", request, response ) ) {
            sendNotFound( response, "Not found" );
        }
    }

    @Override
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String login = authenticatedLogin( request );
        if ( login == null ) { unauthorized( response ); return; }
        final ApiKeyService svc = service();
        if ( svc == null ) { unavailable( response ); return; }

        if ( !SegmentRouteTable.dispatch( ROUTES, new KeyCall( this, svc, login ), "DELETE", request, response ) ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, KEY_ID_REQUIRED );
        }
    }

    /** What a key route acts on: this servlet, the key service, and the signed-in caller. */
    private record KeyCall( SelfApiKeysResource servlet, ApiKeyService svc, String login ) {
    }

    static final String KEY_ID_REQUIRED = "Key id required in path";

    private static final SegmentRouteTable< SegmentRouteTable.Action< KeyCall > > ROUTES =
        SegmentRouteTable.< SegmentRouteTable.Action< KeyCall > >builder()
            .add( "POST", "", ( k, req, resp, c ) -> new SelfApiKeyOps( k.servlet() ).generate( req, k.svc(), k.login(), resp ) )
            .add( "POST", "{}/rotate",
                ( k, req, resp, c ) -> new SelfApiKeyOps( k.servlet() ).rotateKey( req, resp, k.svc(), k.login(), c.get( 0 ) ) )
            .add( "DELETE", "{}", ( k, req, resp, c ) -> new SelfApiKeyOps( k.servlet() ).revokeKey( resp, k.svc(), k.login(), c.get( 0 ) ) )
            .build();

    private void unauthorized( final HttpServletResponse response ) throws IOException {
        sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required" );
    }

    private void unavailable( final HttpServletResponse response ) throws IOException {
        sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                "API key service unavailable — no datasource configured" );
    }
}
