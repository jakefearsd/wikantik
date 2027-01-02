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
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiCallEvent;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Turns an {@code Authorization: Bearer} API key on one endpoint into a request carrying the verified key record and
 * <b>no user principal</b> ({@link ApiKeyRequests.KeyRequest}); the endpoint then authorizes from the key's scope.
 * Exposing the key owner as the principal would let the cookie-based filters downstream log the owner in.
 *
 * <ul>
 *   <li>No bearer header: untouched (session or Basic authentication applies, as before).</li>
 *   <li>Unknown, malformed, empty or revoked key: 401 {@code {"error":"Invalid API key"}}.</li>
 *   <li>A valid key whose scope does not cover the endpoint's scope: 403 with the endpoint's own body.</li>
 *   <li>The key store unreachable: 503 {@code {"error":"Service temporarily unavailable"}}.</li>
 *   <li>A valid key that covers it: the request, wrapped.</li>
 * </ul>
 *
 * A key that is present but no good is always refused, never ignored: a caller who sent one must not be answered as if
 * it had not. Every writing call with a known key writes one {@link ApiCallEvent}. Denials go to the {@code SecurityLog} logger (key id and scope only, never the token).
 */
abstract class BearerScopeFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( BearerScopeFilter.class );
    private static final Logger SECURITY = LogManager.getLogger( "SecurityLog" );
    private static final String BEARER = "Bearer ";

    private final String surface;
    private final ApiKeyService.Scope required;
    private final String scopeBody;
    private Supplier< ApiKeyService > keys;

    /**
     * @param surface   the endpoint's name in log lines, e.g. {@code Attachment}
     * @param required  the scope a key must cover
     * @param scopeBody the JSON body for a valid key that does not cover it
     * @param keys      the key service, or null to have {@link #init} wire it from the engine
     */
    BearerScopeFilter( final String surface, final ApiKeyService.Scope required, final String scopeBody,
                       final Supplier< ApiKeyService > keys ) {
        this.surface = surface;
        this.required = required;
        this.scopeBody = scopeBody;
        this.keys = keys;
    }

    /** The JSON body for a key that is unknown, malformed, empty or revoked. */
    String invalidKeyBody() {
        return ApiKeyRequests.INVALID_KEY_BODY;
    }

    /** The request's route as a pattern, for the {@code api_called} event; never a name or id from the path. */
    abstract String route( HttpServletRequest request );

    @Override
    public void init( final FilterConfig filterConfig ) {
        final Engine engine = Wiki.engine().find( filterConfig.getServletContext(), null );
        keys = () -> ApiKeyServiceHolder.get( engine.getWikiProperties() );
        LOG.info( "{} API key filter initialized", surface );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        final HttpServletRequest req = ( HttpServletRequest ) request;
        final HttpServletResponse resp = ( HttpServletResponse ) response;
        if ( !ApiKeyRequests.hasBearer( req ) ) {
            chain.doFilter( request, response );
            return;
        }
        final String auth = req.getHeader( "Authorization" );
        final String token = auth.length() > BEARER.length() ? auth.substring( BEARER.length() ).trim() : "";
        final Optional< ApiKeyService.Record > found;
        try {
            final ApiKeyService service = keys == null ? null : keys.get();
            found = service == null ? Optional.empty() : service.verify( token );
        } catch ( final ApiKeyService.LookupFailedException e ) {
            LOG.warn( "{} credential lookup failed; answered 503: {}", surface, e.getCause() == null ? e.getMessage()
                : e.getCause().getClass().getSimpleName() );
            ApiKeyRequests.deny( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, ApiKeyRequests.UNAVAILABLE_BODY );
            return;
        }
        if ( found.isEmpty() ) {
            SECURITY.warn( "{} API access denied: invalid key, ip={}", surface, req.getRemoteAddr() );
            ApiKeyRequests.deny( resp, HttpServletResponse.SC_UNAUTHORIZED, invalidKeyBody() );
            return;
        }
        final ApiKeyService.Record record = found.get();
        ApiCallEvent.around( record, this::route, req, resp, () -> answer( record, req, resp, chain ) );
    }

    private void answer( final ApiKeyService.Record record, final HttpServletRequest req, final HttpServletResponse resp,
                         final FilterChain chain ) throws IOException, ServletException {
        if ( !record.scope().matches( required ) ) {
            SECURITY.warn( "{} API access denied: key id={} scope={} does not cover {}, ip={}",
                surface, record.id(), record.scope().wire(), required.wire(), req.getRemoteAddr() );
            ApiKeyRequests.deny( resp, HttpServletResponse.SC_FORBIDDEN, scopeBody );
            return;
        }
        chain.doFilter( new ApiKeyRequests.KeyRequest( req, record ), resp );
    }
}
