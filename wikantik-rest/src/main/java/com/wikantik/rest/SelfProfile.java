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
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.ProfileChangeNotifier;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.user.ProfileConflictException;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.auth.validate.PasswordValidator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The self-service profile concept of {@link AuthResource}: the caller's own profile as JSON and the validated
 * update ({@code PUT /api/auth/profile}). Extracted so the servlet keeps only routing, login/logout and deletion.
 * Invariant: every validation (editor mode, display name, email/bio, password change) runs before the single save,
 * so a rejected request leaves the profile unchanged. Logs under {@link AuthResource}'s logger name.
 */
final class SelfProfile {

    private static final Logger LOG = LogManager.getLogger( AuthResource.class );

    /** Profile attribute holding the user's preferred editor mode. */
    static final String EDITOR_MODE_ATTRIBUTE = "wikantik.editor.mode";
    private static final int MAX_BIO_CHARS = 1000;
    private static final java.util.Set< String > VALID_EDITOR_MODES = java.util.Set.of( "source", "live" );

    private final AuthResource servlet;

    SelfProfile( final AuthResource servlet ) {
        this.servlet = servlet;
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
        servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "editorMode must be 'source' or 'live'" );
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

    /** Sets the bio unless it exceeds {@value #MAX_BIO_CHARS} characters, in which case a 400 is written and {@code false} returned. */
    private boolean applyBio( final HttpServletResponse response, final UserProfile profile, final String bio )
            throws IOException {
        if ( bio.length() > MAX_BIO_CHARS ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Bio must be 1000 characters or fewer" );
            return false;
        }
        profile.setBio( bio );
        return true;
    }

    /**
     * True, with a 403 written, for a new address asked for by an administrator whose session may not administer. With an
     * address of their own and "forgot password", whoever holds such a session would get a password, and with it the
     * administration that the session does not have.
     */
    private boolean refusesEmailChange( final Session session, final UserProfile profile, final String email,
                                        final HttpServletResponse response ) throws IOException {
        if ( email == null || email.equals( profile.getEmail() )
                || !servlet.getSubsystems().auth().authorization().isWithheldAdministrator( session ) ) {
            return false;
        }
        servlet.sendError( response, HttpServletResponse.SC_FORBIDDEN,
                "You administer this wiki. Sign in as staff to change your email address." );
        return true;
    }

    /**
     * Updates the authenticated user's own profile (self-service). 401 when anonymous; 400 for a malformed field or a
     * weak new password; 403 for a wrong current password; 409/400 from the display-name rules; 404 when the account has
     * no stored profile.
     */
    void update( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "PUT auth/profile" );

        final Engine engine = servlet.getEngine();
        final Session session = Wiki.session().find( engine, request );

        if ( !session.isAuthenticated() ) {
            servlet.sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required" );
            return;
        }

        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        try {
            final String loginName = session.getLoginPrincipal().getName();
            final UserDatabase db = servlet.getSubsystems().auth().users().getUserDatabase();
            final UserProfile profile = db.findByLoginName( loginName );

            final String email = servlet.getJsonString( body, "email" );
            if ( refusesEmailChange( session, profile, email, response ) ) return;

            // Validate the editor-mode preference first so a 400 leaves the profile entirely unchanged.
            final EditorModeChange editorMode = parseEditorMode( body, response );
            if ( editorMode == null ) return;

            // Update fullName (the display name) if provided
            final String fullName = servlet.getJsonString( body, "fullName" );
            if ( fullName != null && !applyFullNameChange( response, engine, db, profile, fullName ) ) {
                return;
            }

            if ( !applyEmailAndBio( response, profile, email, servlet.getJsonString( body, "bio" ) ) ) {
                return;
            }

            // Handle password change if requested
            final String newPassword = servlet.getJsonString( body, "newPassword" );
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
            servlet.sendNotFound( response, "Profile not found" );
        } catch ( final ProfileConflictException e ) {
            LOG.warn( "Profile update conflicts with an existing account: {}", e.getMessage() );
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, ProfileConflictException.MESSAGE );
        } catch ( final WikiSecurityException e ) {
            LOG.error( "Failed to update profile: {}", e.getMessage() );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to update profile" );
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

        final String currentPassword = servlet.getJsonString( body, "currentPassword" );
        if ( currentPassword == null || currentPassword.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Current password is required to set a new password" );
            return false;
        }

        // Verify current password
        if ( !db.validatePassword( loginName, currentPassword ) ) {
            servlet.sendError( response, HttpServletResponse.SC_FORBIDDEN, "Current password is incorrect" );
            return false;
        }

        if ( newPassword.equals( currentPassword ) ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "The new password must differ from the current one" );
            return false;
        }

        // Validate new password strength
        final List< String > passwordErrors =
                PasswordValidator.validate( newPassword, com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties() );
        if ( !passwordErrors.isEmpty() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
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
     * The self-service profile JSON: the shared core fields plus {@code editorMode}, which is emitted as an
     * explicit JSON null when unset (Gson would otherwise drop the key). Other profile attributes are never exposed.
     */
    private com.google.gson.JsonObject profileToJson( final UserProfile profile ) {
        final com.google.gson.JsonObject tree = RestServletBase.GSON
                .toJsonTree( UserProfileMapping.coreFields( profile, servlet::formatDate ) ).getAsJsonObject();
        final Object mode = profile.getAttributes().get( EDITOR_MODE_ATTRIBUTE );
        tree.add( "editorMode", mode instanceof String m && VALID_EDITOR_MODES.contains( m )
                ? new com.google.gson.JsonPrimitive( m ) : com.google.gson.JsonNull.INSTANCE );
        return tree;
    }

    void sendProfile( final HttpServletResponse response, final UserProfile profile ) throws IOException {
        RestJson.sendJsonKeepingNulls( response, profileToJson( profile ) );
    }
}
