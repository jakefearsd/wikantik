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

import com.wikantik.RequestScopedSessions;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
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
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Base64;

/**
 * Servlet filter that authenticates REST/admin requests via the standard HTTP
 * Basic {@code Authorization} header.
 *
 * <p>Without this filter the wiki treats every API client as anonymous even
 * when {@code Authorization: Basic} credentials are attached, because the web
 * container is configured with no {@code <login-config>} and the JSPWiki
 * filter chain only authenticates cookie/JAAS sessions. Automation (curl, CI
 * scripts, the admin API key provisioning flow in CLAUDE.md) expects Basic
 * auth to Just Work — hence this filter.
 *
 * <p>Behavior:
 * <ul>
 *   <li>No {@code Authorization} header → pass through unchanged. The downstream
 *       filter chain decides whether anonymous access is allowed.</li>
 *   <li>{@code Authorization: Basic} with malformed base64 → 400.</li>
 *   <li>{@code Authorization: Basic user:pass} with bad credentials → 401.</li>
 *   <li>Valid credentials → {@link AuthenticationManager#login} is invoked
 *       against the current wiki session; all the usual role principals
 *       (Authenticated, Admin if applicable, custom roles) are attached, so
 *       the existing {@link AdminAuthFilter} and ACL checks see the user as a
 *       proper wiki principal.</li>
 *   <li>Non-{@code Basic} scheme → pass through so Bearer token filters down
 *       the chain still fire.</li>
 * </ul>
 *
 * <p>Credentials are never cached: a request re-authenticates every time, except
 * that one whose session cookie already names an authenticated session for the same
 * user skips the password check (see {@code doFilter}). Credentials are never held
 * in memory between requests, which avoids the session-fixation surface of caching them.</p>
 *
 * <p>A request that carries no session cookie (stateless automation: curl, cron,
 * monitoring) creates no container session: it logs in on a request-scoped
 * {@link WikiSession} that lives only as long as the request (see
 * {@link RequestScopedSessions}), so it leaves no {@code HttpSession} behind. A request
 * that names a session (a session cookie, live or stale) logs into that session.</p>
 */
public class BasicAuthFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( BasicAuthFilter.class );
    private static final Logger SECURITY = LogManager.getLogger( "SecurityLog" );

    private static final String BASIC_PREFIX = "Basic ";
    private static final String AUTHORIZATION = "Authorization";
    private static final String WWW_AUTHENTICATE = "WWW-Authenticate";

    private Engine engine;

    @Override
    public void init( final FilterConfig filterConfig ) throws ServletException {
        engine = Wiki.engine().find( filterConfig.getServletContext(), null );
        LOG.info( "BasicAuthFilter initialized" );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response,
                           final FilterChain chain ) throws IOException, ServletException {

        final HttpServletRequest req = ( HttpServletRequest ) request;
        final HttpServletResponse resp = ( HttpServletResponse ) response;

        final String authHeader = req.getHeader( AUTHORIZATION );
        if ( authHeader == null || !authHeader.regionMatches( true, 0, BASIC_PREFIX, 0, BASIC_PREFIX.length() ) ) {
            chain.doFilter( request, response );
            return;
        }

        final String[] creds = decodeCredentials( authHeader );
        if ( creds == null ) {
            respondError( resp, HttpServletResponse.SC_BAD_REQUEST,
                "Malformed Authorization: Basic header" );
            return;
        }
        final String username = creds[ 0 ];
        final String password = creds[ 1 ];
        if ( username.isEmpty() ) {
            respondError( resp, HttpServletResponse.SC_BAD_REQUEST,
                "Authorization: Basic requires a username" );
            return;
        }

        if ( isStateless( req ) ) {
            serveStateless( req, resp, chain, username, password );
            return;
        }

        final Session session = Wiki.session().find( engine, req );
        // If the session is already authenticated as this user, don't re-login
        // on every request — saves a full bcrypt verify (~150-250ms at cost
        // factor 12) on chatty automation. This grants nothing new: a request
        // carrying only the session cookie and no Authorization header is
        // already authorized by that cookie alone, so skipping the password
        // check here is a CPU optimisation over an already-authenticated
        // session, not a new authentication bypass.
        if ( session.isAuthenticated() && identifiesSessionUser( session, username ) ) {
            chain.doFilter( request, response );
            return;
        }
        if ( authenticate( session, req, resp, username, password ) ) {
            chain.doFilter( request, response );
        }
    }

    /**
     * A request with no live HTTP session that names none (no session cookie, no URL session id) authenticates with
     * its credentials alone, and holds no session afterwards.
     */
    private static boolean isStateless( final HttpServletRequest req ) {
        return req.getRequestedSessionId() == null && req.getSession( false ) == null;
    }

    /**
     * Serves a stateless Basic request on its own request-scoped session ({@link RequestScopedSessions}): the
     * login, the authorisation downstream and the audit trail are those of any session, but no {@link
     * jakarta.servlet.http.HttpSession} is created, and the session is released when the request ends (when an
     * asynchronous request completes, if the chain went asynchronous).
     */
    private void serveStateless( final HttpServletRequest req, final HttpServletResponse resp, final FilterChain chain,
                                 final String username, final String password ) throws IOException, ServletException {
        final Session session = RequestScopedSessions.open( engine, req );
        try {
            if ( authenticate( session, req, resp, username, password ) ) {
                chain.doFilter( req, resp );
            }
        } finally {
            release( req );
        }
    }

    private static void release( final HttpServletRequest req ) {
        if ( req.isAsyncStarted() ) {
            req.getAsyncContext().addListener( new AsyncListener() {
                @Override
                public void onComplete( final AsyncEvent event ) {
                    RequestScopedSessions.close( req );
                }

                @Override
                public void onTimeout( final AsyncEvent event ) {
                    RequestScopedSessions.close( req );
                }

                @Override
                public void onError( final AsyncEvent event ) {
                    RequestScopedSessions.close( req );
                }

                @Override
                public void onStartAsync( final AsyncEvent event ) {
                    event.getAsyncContext().addListener( this );
                }
            } );
            return;
        }
        RequestScopedSessions.close( req );
    }

    /**
     * Logs {@code session} in with the Basic credentials. On failure the 401 is written here and {@code false}
     * returned; the failure is logged and audited exactly as before, whichever session it ran on.
     */
    private boolean authenticate( final Session session, final HttpServletRequest req, final HttpServletResponse resp,
                                  final String username, final String password ) throws IOException {
        final AuthenticationManager authMgr = AuthSubsystemBridge.fromLegacyEngine( engine ).authentication();
        final boolean ok;
        try {
            ok = authMgr.login( session, req, username, password );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "Basic-auth login for '{}' raised: {}", username, e.getMessage() );
            sendUnauthorized( resp, "Authentication failed" );
            return false;
        }
        if ( !ok ) {
            SECURITY.warn( "Basic-auth login failed: user='{}' ip={}", username, req.getRemoteAddr() );
            sendUnauthorized( resp, "Invalid credentials" );
            return false;
        }
        return true;
    }

    @Override
    public void destroy() {
    }

    /**
     * Does {@code username} identify the user this session is already
     * authenticated as? Basic auth supplies the LOGIN name, which lives on
     * {@link Session#getLoginPrincipal()}; {@link Session#getUserPrincipal()}
     * holds the full name (or wiki name) instead, so comparing only against
     * the latter meant this never matched for any user whose full name
     * differs from their login name — and every such request paid a full
     * bcrypt verify. Match against either principal: a caller could
     * legitimately present the login name (the common case) or, where it
     * happens to coincide, the display name already matched before.
     */
    private static boolean identifiesSessionUser( final Session session, final String username ) {
        final Principal login = session.getLoginPrincipal();
        if ( login != null && username.equals( login.getName() ) ) {
            return true;
        }
        final Principal user = session.getUserPrincipal();
        return user != null && username.equals( user.getName() );
    }

    /**
     * Decodes {@code Authorization: Basic <base64>}. Returns a 2-element array
     * {@code [username, password]} or {@code null} if the header is malformed.
     * A missing {@code :} separator yields {@code ["", ""]} which the caller
     * treats as a bad request.
     */
    static String[] decodeCredentials( final String authHeader ) {
        try {
            final String b64 = authHeader.substring( BASIC_PREFIX.length() ).trim();
            final byte[] decoded = Base64.getDecoder().decode( b64 );
            final String raw = new String( decoded, StandardCharsets.UTF_8 );
            final int colon = raw.indexOf( ':' );
            if ( colon < 0 ) return new String[] { "", "" };
            return new String[] { raw.substring( 0, colon ), raw.substring( colon + 1 ) };
        } catch ( final IllegalArgumentException e ) {
            LOG.info( "Rejecting Basic auth header — base64 decode failed: {}", e.getMessage() );
            return null;
        }
    }

    private static void respondError( final HttpServletResponse resp, final int code, final String message )
            throws IOException {
        resp.setStatus( code );
        resp.setContentType( "application/json" );
        resp.setCharacterEncoding( "UTF-8" );
        resp.getWriter().write( "{\"error\":true,\"status\":" + code
                + ",\"message\":\"" + escape( message ) + "\"}" );
    }

    private static void sendUnauthorized( final HttpServletResponse resp, final String message ) throws IOException {
        resp.setHeader( WWW_AUTHENTICATE, "Basic realm=\"Wikantik\"" );
        respondError( resp, HttpServletResponse.SC_UNAUTHORIZED, message );
    }

    private static String escape( final String s ) {
        return s.replace( "\\", "\\\\" ).replace( "\"", "\\\"" );
    }
}
