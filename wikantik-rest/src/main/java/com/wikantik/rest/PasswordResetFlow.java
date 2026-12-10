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
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.SlidingWindowCounter;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.util.MailUtil;
import com.wikantik.util.TextUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * The password-reset flow of {@link AuthResource} ({@code POST /api/auth/reset-password}). Invariants: the response
 * is the same generic success whether or not the email matches an account, the limit is hit or the mail fails
 * (no enumeration oracle); the new password is saved only after the mail was sent; at most
 * {@value #MAX_RESET_PER_HOUR} attempts per email per hour are counted in one process-wide list. Logs under
 * {@link AuthResource}'s logger name.
 */
final class PasswordResetFlow {

    private static final Logger LOG = LogManager.getLogger( AuthResource.class );

    /** Rate limiter for password reset requests: max 3 per email per hour. */
    private static volatile SlidingWindowCounter resetAttempts = new SlidingWindowCounter( Duration.ofHours( 1 ) );
    private static final int MAX_RESET_PER_HOUR = 3;

    /** Generic response for password reset to prevent email enumeration. */
    private static final String RESET_GENERIC_MESSAGE =
            "If an account exists with that email, a new password has been sent.";

    /** Test seam: replaces the process-wide attempt counter (e.g. with one on a fake clock). */
    static void useAttemptsForTest( final SlidingWindowCounter counter ) {
        resetAttempts = counter;
    }

    /**
     * Counts a reset request for {@code email} (case-insensitive) and returns {@code true}, or returns {@code false}
     * without counting when the email already has {@value #MAX_RESET_PER_HOUR} requests in the last hour.
     */
    static boolean admitAttempt( final String email ) {
        final String key = email.toLowerCase( Locale.ROOT );
        synchronized( PasswordResetFlow.class ) {
            if( resetAttempts.count( key ) >= MAX_RESET_PER_HOUR ) {
                return false;
            }
            resetAttempts.record( key );
            return true;
        }
    }

    private final AuthResource servlet;

    PasswordResetFlow( final AuthResource servlet ) {
        this.servlet = servlet;
    }

    /**
     * Sends a password reset email with a new random password.
     * Always returns a generic success message to prevent email enumeration.
     * Rate limited to {@value #MAX_RESET_PER_HOUR} requests per email per hour.
     */
    void handle( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "POST auth/reset-password" );

        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        final String email = servlet.getJsonString( body, "email" );
        if ( email == null || email.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Email address is required" );
            return;
        }

        // Rate limiting: a refused request is not counted; an accepted one is counted before it is processed
        if ( !admitAttempt( email ) ) {
            LOG.warn( "Rate limit exceeded for password reset: {}", email );
            // Still return generic success to prevent enumeration
            servlet.sendJson( response, Map.of( "success", true, "message", RESET_GENERIC_MESSAGE ) );
            return;
        }

        final Engine engine = servlet.getEngine();
        final UserDatabase db = servlet.getSubsystems().auth().users().getUserDatabase();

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
        servlet.sendJson( response, Map.of( "success", true, "message", RESET_GENERIC_MESSAGE ) );
    }
}
