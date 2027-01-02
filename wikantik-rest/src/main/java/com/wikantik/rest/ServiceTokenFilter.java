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
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import com.wikantik.auth.apikeys.ServiceTokens;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The two reads that take a program's access token from the identity provider (SA-125): {@code GET /api/pages/{name}} and
 * {@code GET /api/structure/pages}. The token says who calls; the caller's record here says what it may read, and the
 * request goes on with that record and <b>no user principal</b> ({@link ApiKeyRequests.KeyRequest}).
 *
 * <ul>
 *   <li>Any other path, method or credential, a key of the wiki's own included: untouched, as before.</li>
 *   <li>A token that is not good, or any token while the settings name no issuer: 401. It is never ignored: its bearer
 *       must not be answered as a guest, and take the public pages for all there is.</li>
 *   <li>A good token whose caller has no record, or one that may not read: 403.</li>
 *   <li>The provider's keys or the key store out of reach: 503, to be tried again.</li>
 * </ul>
 */
public class ServiceTokenFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( ServiceTokenFilter.class );
    private static final Logger SECURITY = LogManager.getLogger( "SecurityLog" );

    static final String INVALID_TOKEN_BODY = "{\"error\":\"Invalid access token\"}";
    static final String NO_TOKENS_BODY = "{\"error\":\"This wiki takes no access tokens\"}";
    static final String UNKNOWN_CALLER_BODY = "{\"error\":\"This program may not read pages here\"}";

    private static final int BEARER_LENGTH = "Bearer ".length();
    private static final String PAGES = "/api/pages/";
    private static final String STRUCTURE = "/api/structure/pages";

    private ServiceTokens tokens;
    private Supplier< ApiKeyService > records;

    /** The container's constructor; {@link #init} wires the rest from the engine. */
    public ServiceTokenFilter() {
        this( null, null );
    }

    /** @param tokens null while the settings name no issuer, or cannot be used: then every token is refused */
    ServiceTokenFilter( final ServiceTokens tokens, final Supplier< ApiKeyService > records ) {
        this.tokens = tokens;
        this.records = records;
    }

    @Override
    public void init( final FilterConfig filterConfig ) {
        final Engine engine = Wiki.engine().find( filterConfig.getServletContext(), null );
        records = () -> ApiKeyServiceHolder.get( engine.getWikiProperties() );
        tokens = ServiceTokens.from( engine.getWikiProperties() ).orElse( null );
        LOG.info( "Access tokens of programs: {}", tokens == null ? "none is taken" : "those of " + tokens.issuer() );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        final HttpServletRequest req = ( HttpServletRequest ) request;
        final HttpServletResponse resp = ( HttpServletResponse ) response;
        final String token = isCovered( req ) && ApiKeyRequests.hasBearer( req )
                ? StringUtils.substring( req.getHeader( "Authorization" ), BEARER_LENGTH ).trim() : "";
        if ( !ServiceTokens.looksLikeToken( token ) ) {
            chain.doFilter( request, response );
            return;
        }
        if ( tokens == null ) {
            refuse( req, resp, HttpServletResponse.SC_UNAUTHORIZED, NO_TOKENS_BODY, "this wiki takes no access tokens" );
            return;
        }
        try {
            final Optional< ApiKeyService.ServiceIdentity > caller = tokens.check( token );
            if ( caller.isEmpty() ) {
                refuse( req, resp, HttpServletResponse.SC_UNAUTHORIZED, INVALID_TOKEN_BODY, "the access token is not good" );
                return;
            }
            final ApiKeyService service = records.get();
            if ( service == null ) {
                refuse( req, resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, ApiKeyRequests.UNAVAILABLE_BODY, "there is no key store" );
                return;
            }
            final ApiKeyService.Record record = service.findService( caller.get() ).orElse( null );
            if ( record == null || !record.scope().matches( ApiKeyService.Scope.MCP_READ ) ) {
                refuse( req, resp, HttpServletResponse.SC_FORBIDDEN, UNKNOWN_CALLER_BODY, record == null
                        ? "no record for subject " + caller.get().subject() : "the scope of record " + record.id() + " does not cover it" );
                return;
            }
            resp.setHeader( "Cache-Control", "private, no-store" ); // it may hold pages of a private cluster
            chain.doFilter( new ApiKeyRequests.KeyRequest( req, record ), resp );
        } catch ( final ServiceTokens.KeysUnavailableException | ApiKeyService.LookupFailedException e ) {
            LOG.warn( "A program's access token could not be checked; answered 503: {}", e.getMessage() );
            ApiKeyRequests.deny( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, ApiKeyRequests.UNAVAILABLE_BODY );
        }
    }

    /**
     * The list, or a page by its name and not one of the things below it. Judged on the path the container chose the
     * endpoint by: on the address as sent, another spelling of it would let a bad token through as a guest.
     */
    private static boolean isCovered( final HttpServletRequest request ) {
        if ( !"GET".equals( request.getMethod() ) && !"HEAD".equals( request.getMethod() ) ) {
            return false;
        }
        final String path = request.getServletPath() + StringUtils.defaultString( request.getPathInfo() );
        final String name = StringUtils.removeStart( path, PAGES );
        return STRUCTURE.equals( path ) || path.startsWith( PAGES ) && !name.isEmpty() && !name.contains( "/" )
                && !StringUtils.containsIgnoreCase( name, "%2f" );
    }

    private static void refuse( final HttpServletRequest request, final HttpServletResponse response, final int status,
                                final String body, final String why ) throws IOException {
        SECURITY.warn( "Program's API access denied: {}, ip={}", why, request.getRemoteAddr() );
        ApiKeyRequests.deny( response, status, body );
    }
}
