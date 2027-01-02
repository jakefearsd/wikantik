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

import com.wikantik.WikiContext;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * What the bearer-key filters share: the fixed denial bodies, the bearer test, the JSON denial writer and the request
 * wrapper that carries a verified key and no user principal.
 */
final class ApiKeyRequests {

    private static final String BEARER = "Bearer ";

    /** The one body for a key that is unknown, malformed, empty or revoked. */
    static final String INVALID_KEY_BODY = "{\"error\":\"Invalid API key\"}";
    /** A key that could not be checked because the key store is unreachable: retryable. */
    static final String UNAVAILABLE_BODY = "{\"error\":\"Service temporarily unavailable\"}";

    private ApiKeyRequests() {
    }

    /** Whether the request carries a bearer credential (the scheme is case-insensitive, like the CSRF filter's). */
    static boolean hasBearer( final HttpServletRequest request ) {
        final String auth = request.getHeader( "Authorization" );
        return auth != null && auth.regionMatches( true, 0, BEARER, 0, BEARER.length() )
            || auth != null && "Bearer".equalsIgnoreCase( auth.trim() );
    }

    /** Writes a fixed JSON denial. */
    static void deny( final HttpServletResponse response, final int status, final String body ) throws IOException {
        response.setStatus( status );
        response.setContentType( "application/json" );
        response.getWriter().write( body );
    }

    /**
     * A request that authenticated with an API key. It carries the verified key record as the one request attribute
     * {@link ApiKeyPrincipalRequest#ATTR_API_KEY_RECORD} and exposes <b>no</b> user principal and no remote user: the
     * owner of a key must never be visible to a later filter or login module, or the key could be turned into a login
     * session of its owner. {@link #getAuthType()} says {@code API_KEY} so session lookup treats the request as stateless.
     */
    static final class KeyRequest extends HttpServletRequestWrapper {

        private final ApiKeyService.Record record;

        KeyRequest( final HttpServletRequest request, final ApiKeyService.Record record ) {
            super( request );
            this.record = record;
        }

        @Override
        public Object getAttribute( final String name ) {
            return ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD.equals( name ) ? record : super.getAttribute( name );
        }

        @Override
        public java.security.Principal getUserPrincipal() {
            return null;
        }

        @Override
        public String getRemoteUser() {
            return null;
        }

        @Override
        public String getAuthType() {
            return ApiKeyPrincipalRequest.AUTH_TYPE;
        }
    }

    /**
     * Whose rights count for reading pages. A program that brought an access token ({@link ServiceTokenFilter}) reads as a
     * guest, or, when its record holds {@code mcp_agent}, as a coding agent does, who also sees private clusters.
     * Everybody else, a caller with an API key included, has the session of the request.
     */
    static Session readerSession( final Engine engine, final HttpServletRequest request ) {
        return request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) instanceof ApiKeyService.Record caller
                && caller.isService() && caller.scope().matches( ApiKeyService.Scope.MCP_AGENT )
                ? WikiSession.agentReaderSession( engine ) : Wiki.session().find( engine, request );
    }

    /**
     * What draws {@code page} for the one who asks, with the rights of {@link #readerSession}. A program limited to one page
     * type draws as a guest: a plugin in a page it may read must not bring it another page of a private cluster.
     */
    static Context readerContext( final Engine engine, final HttpServletRequest request, final Page page ) {
        final Context own = Wiki.context().create( engine, request, page );
        if ( ProgramPageLimit.of( request ) != null ) {
            return own;
        }
        final Session reader = readerSession( engine, request );
        return reader == own.getWikiSession() ? own : WikiContext.forSession( engine, page, reader );
    }
}
