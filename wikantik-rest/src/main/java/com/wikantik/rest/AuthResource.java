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
import com.wikantik.auth.ProfileChangeNotifier;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.permissions.WikiPermission;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.sso.SSOConfig;
import com.wikantik.auth.user.ProfileConflictException;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.auth.validate.PasswordValidator;
import com.wikantik.util.MailUtil;
import com.wikantik.util.TextUtil;
import com.wikantik.util.TimedCounterList;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.security.Principal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Properties;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * REST servlet for authentication operations.
 * <p>
 * Mapped to {@code /api/auth/*}. Handles:
 * <ul>
 *   <li>{@code GET /api/auth/user} - Returns current session/user info</li>
 *   <li>{@code GET /api/auth/profile} - Returns authenticated user's profile</li>
 *   <li>{@code POST /api/auth/login} - Authenticate with username/password</li>
 *   <li>{@code POST /api/auth/logout} - Invalidate session</li>
 *   <li>{@code POST /api/auth/reset-password} - Send password reset email</li>
 *   <li>{@code PUT /api/auth/profile} - Update authenticated user's own profile</li>
 * </ul>
 */
public class AuthResource extends RestServletBase {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LogManager.getLogger( AuthResource.class );

    /** Profile attribute holding the user's preferred editor mode. */
    static final String EDITOR_MODE_ATTRIBUTE = "wikantik.editor.mode";
    private static final java.util.Set< String > VALID_EDITOR_MODES = java.util.Set.of( "source", "live" );

    /** Rate limiter for password reset requests: max 3 per email per hour. */
    private static final TimedCounterList< String > RESET_ATTEMPTS = new TimedCounterList<>();
    private static final int MAX_RESET_PER_HOUR = 3;
    private static final long ONE_HOUR_MS = 60 * 60 * 1000L;

    /** Generic response for password reset to prevent email enumeration. */
    private static final String RESET_GENERIC_MESSAGE =
            "If an account exists with that email, a new password has been sent.";

    /**
     * What an auth endpoint runs, against the servlet that dispatched it (passed in rather than captured, so a
     * table copied along with a spied servlet still reaches the spy).
     */
    @FunctionalInterface
    private interface Route {
        void run( AuthResource self, HttpServletRequest request, HttpServletResponse response ) throws IOException;
    }

    /**
     * One table per HTTP method, keyed on the raw path parameter (so {@code login/} is not {@code login}),
     * rebuilt lazily because servlets are serializable (see {@link PathRouteTable}).
     */
    private transient volatile Map< String, PathRouteTable< Route > > routes;

    private Map< String, PathRouteTable< Route > > routes() {
        Map< String, PathRouteTable< Route > > r = routes;
        if ( r == null ) {
            r = Map.of(
                "GET", PathRouteTable.< Route >builder()
                        .exact( "user", ( self, req, resp ) -> self.handleGetUser( req, resp ) )
                        .exact( "profile", ( self, req, resp ) -> self.handleGetProfile( req, resp ) )
                        // D24: idiomatic /me alias plus /session and /status which agents commonly try.
                        // All three return the same compact { authenticated, login, fullName, roles } shape.
                        .exact( "me", ( self, req, resp ) -> self.handleGetMe( req, resp ) )
                        .exact( "session", ( self, req, resp ) -> self.handleGetMe( req, resp ) )
                        .exact( "status", ( self, req, resp ) -> self.handleGetMe( req, resp ) )
                        .build(),
                "POST", PathRouteTable.< Route >builder()
                        .exact( "login", ( self, req, resp ) -> self.handleLogin( req, resp ) )
                        .exact( "logout", ( self, req, resp ) -> self.handleLogout( req, resp ) )
                        .exact( "reset-password", ( self, req, resp ) -> self.handleResetPassword( req, resp ) )
                        .build(),
                "PUT", PathRouteTable.< Route >builder()
                        .exact( "profile", ( self, req, resp ) -> self.handleUpdateProfile( req, resp ) )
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

    @Override
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "GET", request, response );
    }

    /**
     * D24: returns a small JSON object describing the current session. Always 200.
     * For anonymous callers, {@code authenticated} is false, {@code login} is null,
     * and {@code roles} is an empty list.
     */
    private void handleGetMe( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "authenticated", session.isAuthenticated() );
        if ( session.isAuthenticated() ) {
            result.put( "login", session.getLoginPrincipal().getName() );
            result.put( "fullName", session.getUserPrincipal().getName() );
            result.put( "mustChangePassword",
                    PasswordChangeGate.mustChangePassword( engine, request,
                            session.getLoginPrincipal().getName() ) );
        } else {
            result.put( "login", null );
            result.put( "fullName", null );
        }
        final List< String > roles = Arrays.stream( session.getRoles() )
                .map( Principal::getName )
                .toList();
        result.put( "roles", roles );

        sendJson( response, result );
    }

    @Override
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "POST", request, response );
    }

    @Override
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "PUT", request, response );
    }

    @Override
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

        if ( sessionHoldsAdminRole( session ) ) {
            sendError( response, HttpServletResponse.SC_CONFLICT,
                    "Administrators cannot delete their own account here. Ask another administrator to "
                    + "remove it, or relinquish the Admin role first." );
            return;
        }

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
        sendJson( response, result );
    }

    /**
     * Returns current user session information.
     */
    private void handleGetUser( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "GET auth/user" );

        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "authenticated", session.isAuthenticated() );

        if ( session.isAuthenticated() ) {
            result.put( "username", session.getUserPrincipal().getName() );
            result.put( "loginPrincipal", session.getLoginPrincipal().getName() );
            // The caller's own opaque uid. Clients compare it with the authorId on shared content
            // (comments, ...) to recognise "mine" without any login name being published.
            result.put( "userId", getSubsystems().auth().publicIdentity()
                    .userIdForLogin( session.getLoginPrincipal().getName() ).orElse( null ) );
            result.put( "mustChangePassword",
                    PasswordChangeGate.mustChangePassword( engine, request, session.getLoginPrincipal().getName() ) );
        } else {
            result.put( "username", "anonymous" );
            result.put( "loginPrincipal", session.getLoginPrincipal().getName() );
            result.put( "userId", null );
        }

        final List< String > roles = Arrays.stream( session.getRoles() )
                .map( Principal::getName )
                .toList();
        result.put( "roles", roles );

        // Silent check (isPermitted, never checkPermission) so polling this endpoint writes no
        // access.denied audit rows; drives the SPA's "Import from Obsidian" menu item.
        result.put( "canCreatePages", session.isAuthenticated()
                && AuthSubsystemBridge.fromLegacyEngine( engine ).authorization()
                        .isPermitted( session, WikiPermission.CREATE_PAGES ) );

        // Tell the SPA whether SSO is available and where to start it, so the
        // login UI can render a "Continue with <provider>" button (which is
        // also the account-creation path under auto-provisioning). Present for
        // anonymous callers too — that's exactly when the login UI needs it.
        result.put( "sso", ssoInfo( engine, request ) );

        sendJson( response, result );
    }

    /**
     * Builds the {@code sso} descriptor for the auth/user response: whether SSO
     * is enabled, the URL that starts the flow, and a human-friendly provider
     * label derived from the OIDC discovery URI (Google / Facebook / generic).
     */
    private Map< String, Object > ssoInfo( final Engine engine, final HttpServletRequest request ) {
        final Properties props = engine.getWikiProperties();
        final boolean enabled = TextUtil.getBooleanProperty( props, SSOConfig.PROP_SSO_ENABLED, false );
        final Map< String, Object > sso = new LinkedHashMap<>();
        sso.put( "enabled", enabled );
        if ( enabled ) {
            sso.put( "loginUrl", request.getContextPath() + "/sso/login" );
            sso.put( "providerLabel", ssoProviderLabel( props ) );
        }
        return sso;
    }

    /**
     * Derives a display label for the SSO button from the configured OIDC
     * discovery URI. Falls back to a generic label for SAML or unknown OIDC
     * providers so the button always reads sensibly.
     */
    private static String ssoProviderLabel( final Properties props ) {
        final String discovery = props.getProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, "" ).toLowerCase( Locale.ROOT );
        if ( discovery.contains( "google" ) ) {
            return "Google";
        }
        if ( discovery.contains( "facebook" ) ) {
            return "Facebook";
        }
        return "single sign-on";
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
            sendProfile( response, profile );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.warn( "Profile not found for authenticated user: {}", session.getLoginPrincipal().getName() );
            sendNotFound( response, "Profile not found" );
        }
    }

    /**
     * The {@code editorMode} of a profile PUT: absent ({@code present == false}) leaves the preference alone, a JSON
     * null ({@code mode == null}) clears it, {@code "source"}/{@code "live"} sets it.
     */
    private record EditorModeChange( boolean present, String mode ) {
        static final EditorModeChange ABSENT = new EditorModeChange( false, null );

        void applyTo( final UserProfile profile ) {
            if ( !present ) {
                return;
            }
            if ( mode == null ) {
                profile.getAttributes().remove( EDITOR_MODE_ATTRIBUTE );
            } else {
                profile.getAttributes().put( EDITOR_MODE_ATTRIBUTE, mode );
            }
        }
    }

    /**
     * Reads {@code editorMode} from a profile PUT body. Anything but absent, JSON null, {@code "source"} or
     * {@code "live"} sends a 400 and returns {@code null}.
     */
    private EditorModeChange parseEditorMode( final JsonObject body, final HttpServletResponse response )
            throws IOException {
        if ( !body.has( "editorMode" ) ) {
            return EditorModeChange.ABSENT;
        }
        final com.google.gson.JsonElement raw = body.get( "editorMode" );
        if ( raw.isJsonNull() ) {
            return new EditorModeChange( true, null );
        }
        if ( raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString() && VALID_EDITOR_MODES.contains( raw.getAsString() ) ) {
            return new EditorModeChange( true, raw.getAsString() );
        }
        sendError( response, HttpServletResponse.SC_BAD_REQUEST, "editorMode must be 'source' or 'live'" );
        return null;
    }

    /**
     * A changed display name must satisfy the display-name rules (length, characters, not reserved, not another
     * account's login, unique ignoring case) and the wiki name derived from it must not be reserved or another
     * login; an unchanged name is not re-checked. 409 = collision, 400 = malformed.
     *
     * @return {@code true} when applied; {@code false} when a violation response has been written
     */
    private boolean applyFullNameChange( final HttpServletResponse response, final Engine engine,
                                         final UserDatabase db, final UserProfile profile, final String fullName )
            throws IOException, WikiSecurityException {
        final java.util.Optional< ProfileNameRules.NameViolation > nameViolation =
                ProfileNameRules.fullNameChangeViolation( engine, db, profile, fullName );
        if ( nameViolation.isPresent() ) {
            RestJson.sendNameViolation( response, nameViolation.get() );
            return false;
        }
        ProfileNameRules.applyFullName( engine, db, profile, fullName );
        return true;
    }

    /** Applies whichever of email and bio were supplied; {@code false} means a 400 was written for an over-long bio. */
    private boolean applyEmailAndBio( final HttpServletResponse response, final UserProfile profile,
                                      final String email, final String bio ) throws IOException {
        if ( email != null ) {
            profile.setEmail( email );
        }
        return bio == null || applyBio( response, profile, bio );
    }

    /** Sets the bio unless it exceeds 1000 characters, in which case a 400 is written and {@code false} returned. */
    private boolean applyBio( final HttpServletResponse response, final UserProfile profile, final String bio )
            throws IOException {
        if ( bio.length() > 1000 ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Bio must be 1000 characters or fewer" );
            return false;
        }
        profile.setBio( bio );
        return true;
    }

    /**
     * Updates the authenticated user's own profile (self-service).
     */
    private void handleUpdateProfile( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "PUT auth/profile" );

        final Engine engine = getEngine();
        final Session session = Wiki.session().find( engine, request );

        if ( !session.isAuthenticated() ) {
            sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required" );
            return;
        }

        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) return;

        try {
            final String loginName = session.getLoginPrincipal().getName();
            final UserDatabase db = getSubsystems().auth().users().getUserDatabase();
            final UserProfile profile = db.findByLoginName( loginName );

            // Validate the editor-mode preference first so a 400 leaves the profile entirely unchanged.
            final EditorModeChange editorMode = parseEditorMode( body, response );
            if ( editorMode == null ) return;

            // Update fullName (the display name) if provided
            final String fullName = getJsonString( body, "fullName" );
            if ( fullName != null && !applyFullNameChange( response, engine, db, profile, fullName ) ) {
                return;
            }

            if ( !applyEmailAndBio( response, profile, getJsonString( body, "email" ), getJsonString( body, "bio" ) ) ) {
                return;
            }

            // Handle password change if requested
            final String newPassword = getJsonString( body, "newPassword" );
            if ( !applyPasswordChangeIfRequested( body, newPassword, db, loginName, profile, engine, response ) ) {
                return;
            }

            editorMode.applyTo( profile );

            db.save( profile );
            ProfileChangeNotifier.profileSaved( engine, loginName );
            if ( newPassword != null && !newPassword.isBlank() ) {
                PasswordChangeGate.cache( request, false );
            }
            LOG.info( "User {} updated their own profile", loginName );

            // Return updated profile
            sendProfile( response, db.findByLoginName( loginName ) );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.warn( "Profile not found for authenticated user: {}", session.getLoginPrincipal().getName() );
            sendNotFound( response, "Profile not found" );
        } catch ( final ProfileConflictException e ) {
            LOG.warn( "Profile update conflicts with an existing account: {}", e.getMessage() );
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, ProfileConflictException.MESSAGE );
        } catch ( final WikiSecurityException e ) {
            LOG.error( "Failed to update profile: {}", e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to update profile" );
        }
    }

    /**
     * Validates and applies a requested password change onto {@code profile}. A blank/missing
     * {@code newPassword} is a no-op. Returns {@code false} (having already sent an error response)
     * when the change should be rejected.
     */
    private boolean applyPasswordChangeIfRequested( final JsonObject body, final String newPassword,
            final UserDatabase db, final String loginName, final UserProfile profile, final Engine engine,
            final HttpServletResponse response ) throws IOException {

        if ( newPassword == null || newPassword.isBlank() ) {
            return true;
        }

        final String currentPassword = getJsonString( body, "currentPassword" );
        if ( currentPassword == null || currentPassword.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Current password is required to set a new password" );
            return false;
        }

        // Verify current password
        if ( !db.validatePassword( loginName, currentPassword ) ) {
            sendError( response, HttpServletResponse.SC_FORBIDDEN, "Current password is incorrect" );
            return false;
        }

        // Validate new password strength
        final List< String > passwordErrors =
                PasswordValidator.validate( newPassword, com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties() );
        if ( !passwordErrors.isEmpty() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    passwordErrors.stream()
                            .map( PasswordValidator::describeError )
                            .collect( Collectors.joining( "; " ) ) );
            return false;
        }

        profile.setPassword( newPassword );
        profile.setPasswordMustChange( false );
        return true;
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
        request.getSession( true );
        final Session wikiSession = Wiki.session().find( engine, request );

        try {
            final boolean success = authManager.login( wikiSession, request, username, password );

            if ( success ) {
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
     * Invalidates the current session.
     */
    private void handleLogout( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "POST auth/logout" );

        // Clear the remember-me cookie too, otherwise a logged-out user would be
        // silently re-authenticated from it on the next request.
        com.wikantik.auth.login.CookieAuthenticationLoginModule
                .clearLoginCookie( getEngine(), request, response );
        request.getSession().invalidate();

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );

        sendJson( response, result );
    }

    /**
     * Sends a password reset email with a new random password.
     * Always returns a generic success message to prevent email enumeration.
     * Rate limited to {@value #MAX_RESET_PER_HOUR} requests per email per hour.
     */
    private void handleResetPassword( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "POST auth/reset-password" );

        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) return;

        final String email = getJsonString( body, "email" );
        if ( email == null || email.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Email address is required" );
            return;
        }

        // Rate limiting: clean up old entries, then check count
        RESET_ATTEMPTS.cleanup( ONE_HOUR_MS );
        if ( RESET_ATTEMPTS.count( email.toLowerCase( Locale.ROOT ) ) >= MAX_RESET_PER_HOUR ) {
            LOG.warn( "Rate limit exceeded for password reset: {}", email );
            // Still return generic success to prevent enumeration
            sendJson( response, Map.of( "success", true, "message", RESET_GENERIC_MESSAGE ) );
            return;
        }

        // Record this attempt
        RESET_ATTEMPTS.add( email.toLowerCase( Locale.ROOT ) );

        final Engine engine = getEngine();
        final UserDatabase db = getSubsystems().auth().users().getUserDatabase();

        try {
            final UserProfile profile = db.findByEmail( email );
            final String randomPassword = TextUtil.generateRandomPassword();

            // Send email first (more likely to fail)
            final String subject = engine.getApplicationName() + " - Password Reset";
            final String mailBody = "Your password for " + engine.getApplicationName()
                    + " has been reset.\n\n"
                    + "Login name: " + profile.getLoginName() + "\n"
                    + "New password: " + randomPassword + "\n\n"
                    + "Please change your password after logging in.";

            MailUtil.sendMessage( com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties(), profile.getEmail(), subject, mailBody );

            // Email succeeded, now save the new password and require the user to
            // change it on first login after the reset.
            profile.setPassword( randomPassword );
            profile.setPasswordMustChange( true );
            db.save( profile );

            LOG.info( "Password reset for user '{}' (email: {})", profile.getLoginName(), email );
        } catch ( final NoSuchPrincipalException e ) {
            // User not found — log but return generic success to prevent enumeration
            LOG.info( "Password reset requested for unknown email: {}", email );
        } catch ( final Exception e ) {
            // Mail or save failed — log but still return generic success
            LOG.error( "Failed to process password reset for email {}: {}", email, e.getMessage() );
        }

        // Always return generic success
        sendJson( response, Map.of( "success", true, "message", RESET_GENERIC_MESSAGE ) );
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

    // ----- Helper methods -----

    /**
     * The self-service profile JSON: the shared core fields plus {@code editorMode}, which is emitted as an
     * explicit JSON null when unset (Gson would otherwise drop the key). Other profile attributes are never exposed.
     */
    private com.google.gson.JsonObject profileToJson( final UserProfile profile ) {
        final com.google.gson.JsonObject tree =
                GSON.toJsonTree( UserProfileMapping.coreFields( profile, this::formatDate ) ).getAsJsonObject();
        final Object mode = profile.getAttributes().get( EDITOR_MODE_ATTRIBUTE );
        tree.add( "editorMode", mode instanceof String m && VALID_EDITOR_MODES.contains( m )
                ? new com.google.gson.JsonPrimitive( m ) : com.google.gson.JsonNull.INSTANCE );
        return tree;
    }

    private void sendProfile( final HttpServletResponse response, final UserProfile profile ) throws IOException {
        RestJson.sendJsonKeepingNulls( response, profileToJson( profile ) );
    }

}
