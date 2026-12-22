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
import com.wikantik.auth.ProfileChangeNotifier;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.user.DeletedLoginException;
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

/**
 * Create and update of a user for {@link AdminUserResource} ({@code POST /admin/users}, {@code PUT /admin/users/{login}}).
 * Invariants: validation (login, password policy, display-name rules, bio length) runs before the single save;
 * a store conflict is reported without the store's detail; the profile is saved then announced via
 * {@link ProfileChangeNotifier}. Logs under {@link AdminUserResource}'s logger name.
 */
final class AdminUserWrites {

    private static final Logger LOG = LogManager.getLogger( AdminUserResource.class );

    /** The longest bio, in characters, create and update accept. */
    private static final int MAX_BIO_LENGTH = 1000;

    private final AdminUserResource servlet;

    AdminUserWrites( final AdminUserResource servlet ) {
        this.servlet = servlet;
    }

    /**
     * The checks that run before any database access on create: login name present, password present, password meets
     * the policy. Checked in that order so the first failing field is the one reported.
     *
     * @return {@code true} when valid; otherwise a 400 has been written and the caller must return
     */
    private boolean validateCreateCredentials( final HttpServletResponse response, final String loginName,
                                               final String password ) throws IOException {
        if ( loginName == null || loginName.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "loginName is required" );
            return false;
        }
        if ( password == null || password.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "password is required" );
            return false;
        }
        final List<String> passwordErrors = PasswordValidator.validate( password, servlet.getSubsystems().core().properties().asProperties() );
        if ( !passwordErrors.isEmpty() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    passwordErrors.stream().map( PasswordValidator::describeError ).collect( java.util.stream.Collectors.joining( "; " ) ) );
            return false;
        }
        return true;
    }

    void create( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        final String loginName = servlet.getJsonString( body, "loginName" );
        final String fullName = servlet.getJsonString( body, "fullName" );
        final String email = servlet.getJsonString( body, "email" );
        final String bio = servlet.getJsonString( body, "bio" );
        final String password = servlet.getJsonString( body, "password" );

        if ( !validateCreateCredentials( response, loginName, password ) ) {
            return;
        }

        try {
            final UserDatabase db = servlet.getUserDatabase();
            // The display name is required on create: a missing/blank one is a 400, a taken one a 409 (a null name used to
            // count as "unchanged" and slipped through). The rules also cover the wiki name derived from it.
            final java.util.Optional< ProfileNameRules.NameViolation > nameViolation =
                    ProfileNameRules.displayNameViolation( servlet.getEngine(), db, loginName, fullName );
            if ( nameViolation.isPresent() ) {
                RestJson.sendNameViolation( response, nameViolation.get() );
                return;
            }
            final UserProfile profile = db.newProfile();
            profile.setLoginName( loginName );
            ProfileNameRules.applyFullName( servlet.getEngine(), db, profile, fullName );
            if ( email != null ) profile.setEmail( email );
            if ( bio != null ) {
                if ( bio.length() > MAX_BIO_LENGTH ) {
                    servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                            "Bio must be " + MAX_BIO_LENGTH + " characters or fewer" );
                    return;
                }
                profile.setBio( bio );
            }
            profile.setPassword( password );
            profile.setPasswordMustChange( true );
            db.save( profile );
            ProfileChangeNotifier.profileSaved( servlet.getEngine(), loginName );

            LOG.info( "Created user: {}", loginName );
            response.setStatus( HttpServletResponse.SC_CREATED );
            servlet.sendJson( response, servlet.profileToMap( db.findByLoginName( loginName ) ) );
        } catch ( final ProfileConflictException e ) {
            LOG.warn( "Creation of user {} conflicts with an existing account", loginName, e );
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, ProfileConflictException.MESSAGE );
        } catch ( final DeletedLoginException e ) {
            LOG.warn( "Creation of user {} refused: the login belonged to a deleted account", loginName );
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, DeletedLoginException.MESSAGE );
        } catch ( final WikiSecurityException e ) {
            // A taken login, name or email never arrives here: those are the 400/409 answers above (ProfileNameRules,
            // ProfileConflictException, DeletedLoginException). What is left is a storage failure.
            LOG.error( "Failed to create user {}: {}", loginName, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to create user" );
        } catch ( final Exception e ) {
            LOG.error( "Failed to create user {}", loginName, e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to create user" );
        }
    }

    void update( final HttpServletRequest request, final HttpServletResponse response,
                                    final String loginName ) throws IOException {
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        try {
            final UserDatabase db = servlet.getUserDatabase();
            final UserProfile profile = db.findByLoginName( loginName );

            final String fullName = servlet.getJsonString( body, "fullName" );
            final String email = servlet.getJsonString( body, "email" );
            final String password = servlet.getJsonString( body, "password" );
            final String bio = servlet.getJsonString( body, "bio" );

            if ( fullName != null ) {
                final java.util.Optional< ProfileNameRules.NameViolation > nameViolation =
                        ProfileNameRules.fullNameChangeViolation( servlet.getEngine(), db, profile, fullName );
                if ( nameViolation.isPresent() ) {
                    RestJson.sendNameViolation( response, nameViolation.get() );
                    return;
                }
                ProfileNameRules.applyFullName( servlet.getEngine(), db, profile, fullName );
            }
            if ( email != null ) profile.setEmail( email );
            if ( bio != null ) {
                if ( bio.length() > MAX_BIO_LENGTH ) {
                    servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                            "Bio must be " + MAX_BIO_LENGTH + " characters or fewer" );
                    return;
                }
                profile.setBio( bio );
            }
            if ( password != null && !password.isBlank() ) {
                final List<String> passwordErrors = PasswordValidator.validate( password, servlet.getSubsystems().core().properties().asProperties() );
                if ( !passwordErrors.isEmpty() ) {
                    servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                            passwordErrors.stream().map( PasswordValidator::describeError ).collect( java.util.stream.Collectors.joining( "; " ) ) );
                    return;
                }
                profile.setPassword( password );
                profile.setPasswordMustChange( true );
            }

            db.save( profile );
            ProfileChangeNotifier.profileSaved( servlet.getEngine(), loginName );
            LOG.info( "Updated user: {}", loginName );
            servlet.sendJson( response, servlet.profileToMap( db.findByLoginName( loginName ) ) );
        } catch ( final ProfileConflictException e ) {
            LOG.warn( "Update of user {} conflicts with an existing account", loginName, e );
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, ProfileConflictException.MESSAGE );
        } catch ( final com.wikantik.auth.NoSuchPrincipalException e ) {
            LOG.warn( "Update of unknown user {}: {}", loginName, e.getMessage() );
            servlet.sendError( response, HttpServletResponse.SC_NOT_FOUND, "User not found: " + loginName );
        } catch ( final Exception e ) {
            LOG.error( "Failed to update user {}: {}", loginName, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to update user: " + loginName );
        }
    }
}
