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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.sso.SsoSessions;
import com.wikantik.auth.sso.SsoSignOut;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * REST controller for authentication operations.
 * <p>
 * Mapped to {@code /api/auth/*}. Handles:
 * <ul>
 *   <li>{@code GET /api/auth/user} - Returns current session/user info</li>
 *   <li>{@code GET /api/auth/profile} - Returns authenticated user's profile</li>
 *   <li>{@code POST /api/auth/login} - Authenticate with username/password</li>
 *   <li>{@code POST /api/auth/logout} - Invalidate session</li>
 *   <li>{@code POST /api/auth/reset-password} - Send password reset email</li>
 *   <li>{@code PUT /api/auth/profile} - Update authenticated user's own profile</li>
 *   <li>{@code DELETE /api/auth/profile} - Delete the caller's own account</li>
 *   <li>{@code GET /api/auth/me}, {@code /session}, {@code /status} - Compact session summary (same body for all three)</li>
 * </ul>
 * Anonymous callers may reach {@code user}, the three summary aliases, {@code login}, {@code logout} and
 * {@code reset-password}; the profile routes answer 401 unless the session is authenticated.
 */
@RestController
@RequestMapping( "/api/auth/**" )
public class AuthResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AuthResource.class );

    public AuthResource( final Engine engine ) {
        super( engine );
    }

    /**
     * What an auth endpoint runs, against the controller that dispatched it (passed in rather than captured, so a
     * table copied along with a spied controller still reaches the spy).
     */
    @FunctionalInterface
    private interface Route {
        void run( AuthResource self, HttpServletRequest request, HttpServletResponse response ) throws IOException;
    }

    /**
     * One table per HTTP method, keyed on the raw path parameter (so {@code login/} is not {@code login}),
     * built at the first request.
     */
    private volatile Map< String, PathRouteTable< Route > > routes;

    private Map< String, PathRouteTable< Route > > routes() {
        Map< String, PathRouteTable< Route > > r = routes;
        if ( r == null ) {
            r = Map.of(
                "GET", PathRouteTable.< Route >builder()
                        .exact( "user", ( self, req, resp ) -> new SessionInfoView( self ).user( req, resp ) )
                        .exact( "profile", ( self, req, resp ) -> self.handleGetProfile( req, resp ) )
                        // D24: idiomatic /me alias plus /session and /status which agents commonly try.
                        // All three return the same compact { authenticated, login, fullName, roles } shape.
                        .exact( "me", ( self, req, resp ) -> new SessionInfoView( self ).me( req, resp ) )
                        .exact( "session", ( self, req, resp ) -> new SessionInfoView( self ).me( req, resp ) )
                        .exact( "status", ( self, req, resp ) -> new SessionInfoView( self ).me( req, resp ) )
                        .build(),
                "POST", PathRouteTable.< Route >builder()
                        .exact( "login", ( self, req, resp ) -> self.handleLogin( req, resp ) )
                        .exact( "logout", ( self, req, resp ) -> self.handleLogout( req, resp ) )
                        .exact( "reset-password", ( self, req, resp ) -> new PasswordResetFlow( self ).handle( req, resp ) )
                        .build(),
                "PUT", PathRouteTable.< Route >builder()
                        .exact( "profile", ( self, req, resp ) -> new SelfProfile( self ).update( req, resp ) )
                        .build(),
                "DELETE", PathRouteTable.< Route >builder()
                        .exact( "profile", ( self, req, resp ) -> self.handleDeleteProfile( req, resp ) )
                        .build() );
            routes = r;
        }
        return r;
    }

    private void dispatch( final String method, final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final String action = extractPathParam( request );
        final Optional< Route > route = routes().get( method ).match( action );
        if ( route.isPresent() ) {
            route.get().run( this, request, response );
        } else {
            sendNotFound( response, "Unknown auth endpoint: " + action );
        }
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "GET", request, response );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "POST", request, response );
    }

    @PutMapping
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "PUT", request, response );
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "DELETE", request, response );
    }

    /**
     * Self-service account deletion. Deletes ONLY the authenticated session's own
     * account — the target is always the session principal, never a body value.
     * Requires confirmLoginName in the body to match the session login name, and
     * refuses if the caller holds the Admin role (admins cannot self-delete here;
     * lockout safety). Revokes owned API keys, removes group memberships, deletes
     * the profile, then invalidates the session. Past page edits remain (authorship
     * is not a user FK).
     */
    private void handleDeleteProfile( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );
        if ( !session.isAuthenticated() ) {
            sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required" );
            return;
        }

        // Target is ALWAYS the session's own login — never taken from the body.
        final String loginName = session.getLoginPrincipal().getName();

        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) return;
        final String confirm = getJsonString( body, "confirmLoginName" );
        if ( !confirmationMatches( loginName, confirm ) ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "confirmLoginName must match your own login name to delete your account" );
            return;
        }

        if ( sessionHoldsAdminRole( session ) || getSubsystems().auth().authorization().isWithheldAdministrator( session ) ) {
            sendError( response, HttpServletResponse.SC_CONFLICT,
                    "Administrators cannot delete their own account here. Ask another administrator to "
                    + "remove it, or relinquish the Admin role first." );
            return;
        }

        final Optional< String > signOutUrl = SsoSignOut.url( getEngine(), request );
        try {
            userDeletionService().delete( session, loginName );
        } catch ( final NoSuchPrincipalException e ) {
            sendNotFound( response, "Profile not found" );
            return;
        } catch ( final WikiSecurityException e ) {
            LOG.error( "Self-deletion failed for {}: {}", loginName, e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Account deletion failed" );
            return;
        }

        LOG.info( "User {} deleted their own account", loginName );

        final var httpSession = request.getSession( false );
        if ( httpSession != null ) {
            httpSession.invalidate();
        }

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "deleted", true );
        result.put( "loginName", loginName );
        signOutUrl.ifPresent( url -> result.put( "signOutUrl", url ) );
        sendJson( response, result );
    }

    /**
     * Returns the authenticated user's own profile.
     */
    private void handleGetProfile( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "GET auth/profile" );

        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );

        if ( !session.isAuthenticated() ) {
            sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required" );
            return;
        }

        try {
            final String loginName = session.getLoginPrincipal().getName();
            final UserDatabase db = getSubsystems().auth().users().getUserDatabase();
            final UserProfile profile = db.findByLoginName( loginName );
            new SelfProfile( this ).sendProfile( response, profile );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.warn( "Profile not found for authenticated user: {}", session.getLoginPrincipal().getName() );
            sendNotFound( response, "Profile not found" );
        }
    }

    /**
     * Authenticates a user with username and password.
     */
    private void handleLogin( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "POST auth/login" );

        // Parse JSON body
        final JsonObject body;
        try ( BufferedReader reader = request.getReader() ) {
            body = JsonParser.parseReader( reader ).getAsJsonObject();
        } catch ( final Exception e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid JSON body: " + e.getMessage() );
            return;
        }

        final String username = getJsonString( body, "username" );
        final String password = getJsonString( body, "password" );

        if ( username == null || username.isBlank() || password == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Username and password are required" );
            return;
        }

        final Engine engine = getEngine();
        final AuthenticationManager authManager = getSubsystems().auth().authentication();
        // Form login establishes server-side auth state, so it needs a persistent
        // HttpSession to log into. The anonymous fast path in WikiSession.getWikiSession
        // returns a transient shared guest for cookieless requests; credentials arrive in
        // the body (not detectable as an auth signal), so force the session here — find()
        // then resolves the real, registered WikiSession that login() authenticates.
        // A cookieless Basic header on this request gave it a request-scoped session; the form login is about the
        // persistent session, so let find() resolve that one.
        com.wikantik.RequestScopedSessions.close( request );
        request.getSession( true );
        final Session wikiSession = Wiki.session().find( engine, request );

        try {
            final boolean success = authManager.login( wikiSession, request, username, password );

            if ( success ) {
                // The browser may have signed in through an identity provider before: from here on it is a password
                // session, and a sign-out at that provider must not end it.
                SsoSessions.forget( request );
                // Remember-me: when cookie authentication is enabled, issue the
                // signed, httpOnly, Lax remember-me cookie so a later request can
                // silently re-authenticate after the server session is gone
                // (Tomcat restart/redeploy, session timeout) instead of bouncing
                // the user to the login screen. Secure follows the request scheme.
                if ( authManager.allowsCookieAuthentication() ) {
                    com.wikantik.auth.login.CookieAuthenticationLoginModule
                            .setLoginCookie( engine, response, username, request.isSecure() );
                }
                // Use the login principal name from the authenticated session in case the
                // auth system normalized the username (e.g. canonicalized case). If the
                // session principal is available, prefer it; fall back to the raw username.
                final String resolvedLogin = wikiSession.isAuthenticated()
                        ? wikiSession.getLoginPrincipal().getName()
                        : username;
                // Bypass PasswordChangeGate's session-cache path on purpose: login must
                // read the fresh DB state, not a potentially stale cache written earlier
                // on this session.
                boolean mustChange = false;
                try {
                    final UserDatabase udb = getSubsystems().auth().users().getUserDatabase();
                    mustChange = udb.findByLoginName( resolvedLogin ).isPasswordMustChange();
                } catch ( final NoSuchPrincipalException e ) {
                    LOG.warn( "No profile found for '{}' after successful login: {}", resolvedLogin, e.getMessage() );
                }
                PasswordChangeGate.cache( request, mustChange );

                final Map< String, Object > result = new LinkedHashMap<>();
                result.put( "success", true );
                result.put( "username", username );
                result.put( "mustChangePassword", mustChange );
                sendJson( response, result );
            } else {
                sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Invalid credentials" );
            }
        } catch ( final WikiSecurityException e ) {
            LOG.error( "Login error for user '{}': {}", username, e.getMessage() );
            sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Invalid credentials" );
        }
    }

    /**
     * Invalidates the current session. {@code signOutUrl} is in the answer only when this browser signed in through an
     * identity provider that can be signed out of: the page goes there to end that session too.
     */
    private void handleLogout( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "POST auth/logout" );

        // Read first: it depends on the session and the cookie that end below.
        final Optional< String > signOutUrl = SsoSignOut.url( getEngine(), request );

        // Clear the remember-me cookie too, otherwise a logged-out user would be
        // silently re-authenticated from it on the next request.
        com.wikantik.auth.login.CookieAuthenticationLoginModule
                .clearLoginCookie( getEngine(), request, response );
        // Invalidate only a session that exists: creating one just to invalidate it would hand a stateless
        // (cookieless) caller a session cookie.
        final var httpSession = request.getSession( false );
        if ( httpSession != null ) {
            httpSession.invalidate();
        }

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );
        signOutUrl.ifPresent( url -> result.put( "signOutUrl", url ) );

        sendJson( response, result );
    }

    // ----- Admin self-delete guard -----

    /**
     * Returns {@code true} if {@code confirm} is non-null and equals
     * {@code sessionLogin}. Extracted as a pure method so it can be unit-tested
     * without servlet plumbing.
     */
    static boolean confirmationMatches( final String sessionLogin, final String confirm ) {
        return confirm != null && confirm.equals( sessionLogin );
    }

    /**
     * Returns {@code true} if the session holds the {@code Admin} role. Admins
     * may not self-delete via the self-service endpoint (they would risk locking
     * the wiki out of all admin access; admin-source enumeration across the
     * roles table and Admin group is not reliably available here). An admin must
     * have another administrator remove the account, or relinquish the Admin
     * role first. Regular users are unaffected.
     */
    static boolean sessionHoldsAdminRole( final Session session ) {
        return java.util.Arrays.stream( session.getRoles() )
                .anyMatch( role -> "Admin".equals( role.getName() ) );
    }
}
