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
import com.wikantik.auth.apikeys.AgentTokenAuth;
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
 * Turns an {@code Authorization: Bearer} API key on {@code /api/attachments/*} into a request carrying the verified
 * key record and <b>no user principal</b> ({@link WorkKeyRequest}); {@link AttachmentResource} then authorizes from
 * the key's scope. Exposing the key owner as the principal would let the cookie-based filters downstream log the
 * owner in.
 *
 * <ul>
 *   <li>No bearer header: untouched (session or Basic authentication applies, as before).</li>
 *   <li>A work agent token: 403 {@code {"error":"Key not authorized for attachments"}} (agent tokens are for work).</li>
 *   <li>Unknown, malformed, empty or revoked key: 401 {@code {"error":"Invalid API key"}}.</li>
 *   <li>A valid key whose scope does not cover {@code mcp_admin}: 403 (same body as above).</li>
 *   <li>The key store unreachable: 503 {@code {"error":"Service temporarily unavailable"}}.</li>
 *   <li>A valid {@code mcp_admin}, legacy {@code mcp} or {@code all} key: the request, wrapped.</li>
 * </ul>
 *
 * Denials go to the {@code SecurityLog} logger (key id and scope only, never the token).
 */
public class AttachmentApiKeyFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( AttachmentApiKeyFilter.class );
    private static final Logger SECURITY = LogManager.getLogger( "SecurityLog" );
    private static final String BEARER = "Bearer ";

    static final String INVALID_KEY_BODY = WorkApiKeyFilter.INVALID_KEY_BODY;
    static final String SCOPE_BODY = "{\"error\":\"Key not authorized for attachments\"}";
    static final String UNAVAILABLE_BODY = WorkApiKeyFilter.UNAVAILABLE_BODY;

    private Supplier< ApiKeyService > keys = () -> null;

    /** The container's constructor; {@link #init} wires the key service from the engine. */
    public AttachmentApiKeyFilter() {
    }

    AttachmentApiKeyFilter( final Supplier< ApiKeyService > keys ) {
        this.keys = keys;
    }

    @Override
    public void init( final FilterConfig filterConfig ) {
        final Engine engine = Wiki.engine().find( filterConfig.getServletContext(), null );
        keys = () -> ApiKeyServiceHolder.get( engine.getWikiProperties() );
        LOG.info( "AttachmentApiKeyFilter initialized" );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        final HttpServletRequest req = ( HttpServletRequest ) request;
        final HttpServletResponse resp = ( HttpServletResponse ) response;
        if ( !WorkApiKeyFilter.hasBearer( req ) ) {
            chain.doFilter( request, response );
            return;
        }
        final String auth = req.getHeader( "Authorization" );
        final String token = auth.length() > BEARER.length() ? auth.substring( BEARER.length() ).trim() : "";
        if ( AgentTokenAuth.isAgentToken( token ) ) {
            SECURITY.warn( "Attachment API access denied: agent token, ip={}", req.getRemoteAddr() );
            WorkApiKeyFilter.deny( resp, HttpServletResponse.SC_FORBIDDEN, SCOPE_BODY );
            return;
        }
        final Optional< ApiKeyService.Record > found;
        try {
            final ApiKeyService service = keys.get();
            found = service == null ? Optional.empty() : service.verify( token );
        } catch ( final ApiKeyService.LookupFailedException e ) {
            LOG.warn( "Attachment credential lookup failed; answered 503: {}", e.getCause() == null ? e.getMessage()
                : e.getCause().getClass().getSimpleName() );
            WorkApiKeyFilter.deny( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, UNAVAILABLE_BODY );
            return;
        }
        if ( found.isEmpty() ) {
            SECURITY.warn( "Attachment API access denied: invalid key, ip={}", req.getRemoteAddr() );
            WorkApiKeyFilter.deny( resp, HttpServletResponse.SC_UNAUTHORIZED, INVALID_KEY_BODY );
            return;
        }
        final ApiKeyService.Record record = found.get();
        if ( !record.scope().matches( ApiKeyService.Scope.MCP_ADMIN ) ) {
            SECURITY.warn( "Attachment API access denied: key id={} scope={} does not cover mcp_admin, ip={}",
                record.id(), record.scope().wire(), req.getRemoteAddr() );
            WorkApiKeyFilter.deny( resp, HttpServletResponse.SC_FORBIDDEN, SCOPE_BODY );
            return;
        }
        chain.doFilter( new WorkKeyRequest( req, record ), response );
    }
}
