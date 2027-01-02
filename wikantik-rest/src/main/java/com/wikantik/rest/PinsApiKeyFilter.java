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

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.attestation.AttestationWiring;
import com.wikantik.auth.apikeys.ApiCallEvent;
import com.wikantik.auth.apikeys.ApiKeyService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The only way into {@code /api/pins/*} and {@code /api/attestations}: a bearer API key holding {@code attest} (DPA-01), which a key with the scope
 * {@code all} does not. No session and no Basic sign-in is accepted, so this filter runs before those and answers
 * every other request itself.
 *
 * <p>While {@code wikantik.attestation.enabled} is false every request is a 404, before anything about it is checked
 * (DPA-07).</p>
 */
public class PinsApiKeyFilter extends BearerScopeFilter {

    private static final String SCOPE_BODY =
            "{\"error\":true,\"status\":403,\"message\":\"The key does not hold the attest scope\",\"reason\":\"scope\"}";
    private static final String NO_KEY_BODY = "{\"error\":true,\"status\":401,\"message\":\"Invalid API key\"}";

    /** The calls of {@link PinsResource} whose path holds no id. */
    private static final Set< String > CALLS = Set.of( "check", "changes", "pages" );

    private boolean enabled;

    /** The container's constructor; {@link #init} wires the key service and the switch from the engine. */
    public PinsApiKeyFilter() {
        this( null, false );
    }

    PinsApiKeyFilter( final Supplier< ApiKeyService > keys, final boolean enabled ) {
        super( "Pins", ApiKeyService.Scope.ATTEST, SCOPE_BODY, keys );
        this.enabled = enabled;
    }

    @Override
    public void init( final FilterConfig filterConfig ) {
        super.init( filterConfig );
        final Engine engine = Wiki.engine().find( filterConfig.getServletContext(), null );
        // The one decision of the feature: the setting, and a page store that keeps history (DPA-07, DPA-26).
        enabled = engine instanceof WikiEngine we
                && AttestationWiring.isOn( we.getWikiProperties(), we.getManager( PageManager.class ) );
    }

    @Override
    String invalidKeyBody() {
        return NO_KEY_BODY;
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        final HttpServletResponse resp = ( HttpServletResponse ) response;
        if ( !enabled ) {
            RestJson.sendError( resp, HttpServletResponse.SC_NOT_FOUND, "Not found" );
        } else if ( !ApiKeyRequests.hasBearer( ( HttpServletRequest ) request ) ) {
            ApiKeyRequests.deny( resp, HttpServletResponse.SC_UNAUTHORIZED, NO_KEY_BODY );
        } else {
            super.doFilter( request, response, chain );
        }
    }

    @Override
    String route( final HttpServletRequest request ) {
        final String call = ApiCallEvent.pathAfter( request, "/api/pins/" );
        if ( call.isEmpty() ) {
            return "/api/attestations";
        } else if ( CALLS.contains( call ) ) {
            return "/api/pins/" + call;
        }
        return call.startsWith( "pages/" ) ? "/api/pins/pages/{id}" : "/api/pins/{other}";
    }
}
