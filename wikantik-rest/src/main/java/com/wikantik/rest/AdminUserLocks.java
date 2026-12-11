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
import com.wikantik.audit.AuditService;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.security.Principal;
import java.util.Date;
import java.util.Map;
import java.util.Optional;

/**
 * Account lock and unlock for {@link AdminUserResource}: the per-login operations shared by the single-user
 * endpoints and the bulk action, and the two HTTP handlers. Invariant: when the engine has an audit service the
 * change goes through {@link com.wikantik.auth.UserLifecycleService} (so it is audited); otherwise the same lock
 * expiry is saved inline. The user database is always fetched through the servlet's overridable accessor.
 * Logs under {@link AdminUserResource}'s logger name.
 */
final class AdminUserLocks {

    private static final Logger LOG = LogManager.getLogger( AdminUserResource.class );

    private final AdminUserResource servlet;

    AdminUserLocks( final AdminUserResource servlet ) {
        this.servlet = servlet;
    }

    private AuditService auditService() {
        return servlet.getEngine() instanceof com.wikantik.WikiEngine we ? we.getAuditService() : null;
    }

    private static String messageOr( final Exception e, final String fallback ) {
        return e.getMessage() != null ? e.getMessage() : fallback;
    }

    /**
     * Locks {@code loginName} indefinitely via {@link com.wikantik.auth.UserLifecycleService}
     * (when an audit service is available) or falls back to the inline mechanism.
     * Returns empty on success, an error message on failure.
     */
    Optional< String > tryLock( final String loginName, final String actor ) {
        final AuditService audit = auditService();
        if ( audit != null ) {
            try {
                new com.wikantik.auth.UserLifecycleService( servlet.getUserDatabase(), audit )
                        .deactivate( loginName, actor, "admin-ui" );
                return Optional.empty();
            } catch ( final WikiSecurityException e ) {
                LOG.warn( "tryLockUser: failed to deactivate user={}: {}", loginName, e.getMessage(), e );
                return Optional.of( messageOr( e, "Failed to lock user" ) );
            } catch ( final Exception e ) {
                LOG.warn( "tryLockUser: failed to deactivate user={}: {}", loginName, e.getMessage(), e );
                return Optional.of( messageOr( e, "Failed to lock user" ) );
            }
        }
        // Fallback: no audit subsystem — inline mechanism
        try {
            final UserDatabase db = servlet.getUserDatabase();
            final UserProfile profile = db.findByLoginName( loginName );
            profile.setLockExpiry( AdminUserResource.INDEFINITE_LOCK_EXPIRY );
            db.save( profile );
            return Optional.empty();
        } catch ( final Exception e ) {
            LOG.warn( "tryLockUser: failed to lock user={}: {}", loginName, e.getMessage(), e );
            return Optional.of( messageOr( e, "Failed to lock user" ) );
        }
    }

    /**
     * Unlocks {@code loginName} via {@link com.wikantik.auth.UserLifecycleService}
     * (when an audit service is available) or falls back to the inline mechanism.
     * Returns empty on success, error message on failure.
     */
    Optional< String > tryUnlock( final String loginName, final String actor ) {
        final AuditService audit = auditService();
        if ( audit != null ) {
            try {
                new com.wikantik.auth.UserLifecycleService( servlet.getUserDatabase(), audit )
                        .reactivate( loginName, actor, "admin-ui" );
                return Optional.empty();
            } catch ( final WikiSecurityException e ) {
                LOG.warn( "tryUnlockUser: failed to reactivate user={}: {}", loginName, e.getMessage(), e );
                return Optional.of( messageOr( e, "Failed to unlock user" ) );
            } catch ( final Exception e ) {
                LOG.warn( "tryUnlockUser: failed to reactivate user={}: {}", loginName, e.getMessage(), e );
                return Optional.of( messageOr( e, "Failed to unlock user" ) );
            }
        }
        // Fallback: no audit subsystem — inline mechanism
        try {
            final UserDatabase db = servlet.getUserDatabase();
            final UserProfile profile = db.findByLoginName( loginName );
            profile.setLockExpiry( null );
            db.save( profile );
            return Optional.empty();
        } catch ( final Exception e ) {
            LOG.warn( "tryUnlockUser: failed to unlock user={}: {}", loginName, e.getMessage(), e );
            return Optional.of( messageOr( e, "Failed to unlock user" ) );
        }
    }

    private static String currentLogin( final HttpServletRequest request ) {
        final Principal p = request.getUserPrincipal();
        return p != null ? p.getName() : null;
    }

    /** {@code POST /admin/users/{login}/lock}: a timed lock when the body carries {@code expiry}, else indefinite. */
    void handleLock( final HttpServletRequest request, final HttpServletResponse response, final String loginName )
            throws IOException {
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        final String actor = currentLogin( request );
        final String expiryStr = servlet.getJsonString( body, "expiry" );

        if ( expiryStr != null && !expiryStr.isBlank() ) {
            lockUntil( response, loginName, actor, expiryStr );
        } else {
            // Indefinite lock — delegate to tryLockUser so the lifecycle service handles audit.
            final Optional< String > err = servlet.tryLockUser( loginName, actor );
            if ( err.isEmpty() ) {
                LOG.info( "Locked user: {} indefinitely", loginName );
                servlet.sendJson( response, Map.of( "locked", true,
                        "lockExpiry", servlet.formatDate( AdminUserResource.INDEFINITE_LOCK_EXPIRY ) ) );
            } else {
                LOG.error( "Failed to lock user {}: {}", loginName, err.get() );
                sendLifecycleFailure( response, loginName, "Failed to lock user: " + loginName );
            }
        }
    }

    /** Timed lock with a specific expiry date — routed through the lifecycle service for audit when available. */
    private void lockUntil( final HttpServletResponse response, final String loginName, final String actor,
                            final String expiryStr ) throws IOException {
        final Date expiry;
        try {
            // strict ISO date: the lenient SimpleDateFormat rolled 2030-02-31 into March and ignored trailing text
            expiry = java.util.Date.from( java.time.LocalDate.parse( expiryStr.trim() )
                    .atStartOfDay( java.time.ZoneId.systemDefault() ).toInstant() );
        } catch ( final java.time.format.DateTimeParseException e ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid date format. Use yyyy-MM-dd" );
            return;
        }
        final AuditService audit = auditService();
        try {
            if ( audit != null ) {
                new com.wikantik.auth.UserLifecycleService( servlet.getUserDatabase(), audit )
                        .deactivate( loginName, expiry, actor, "admin-ui" );
            } else {
                // Fallback: no audit subsystem — inline mechanism
                final UserDatabase db = servlet.getUserDatabase();
                final UserProfile profile = db.findByLoginName( loginName );
                profile.setLockExpiry( expiry );
                db.save( profile );
            }
            LOG.info( "Locked user: {} until {}", loginName, expiry );
            servlet.sendJson( response, Map.of( "locked", true, "lockExpiry", servlet.formatDate( expiry ) ) );
        } catch ( final com.wikantik.auth.NoSuchPrincipalException e ) {
            LOG.warn( "Failed to lock user {}: no such user", loginName, e );
            servlet.sendNotFound( response, "User not found: " + loginName );
        } catch ( final Exception e ) {
            LOG.error( "Failed to lock user {}: {}", loginName, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to lock user: " + loginName );
        }
    }

    /**
     * Reports a failed indefinite lock/unlock: 404 only when the user really does not exist, otherwise 500. The
     * {@code tryLock}/{@code tryUnlock} contract carries only a message, so the user is looked up again to tell the two apart.
     */
    private void sendLifecycleFailure( final HttpServletResponse response, final String loginName, final String message )
            throws IOException {
        try {
            servlet.getUserDatabase().findByLoginName( loginName );
        } catch ( final com.wikantik.auth.NoSuchPrincipalException e ) {
            servlet.sendNotFound( response, "User not found: " + loginName );
            return;
        } catch ( final Exception e ) {
            LOG.error( "User lookup failed while reporting a lock change failure for {}: {}", loginName, e.getMessage(), e );
        }
        servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, message );
    }

    /** {@code POST /admin/users/{login}/unlock}. */
    void handleUnlock( final HttpServletRequest request, final HttpServletResponse response, final String loginName )
            throws IOException {
        final String actor = currentLogin( request );
        final Optional< String > err = servlet.tryUnlockUser( loginName, actor );
        if ( err.isEmpty() ) {
            LOG.info( "Unlocked user: {}", loginName );
            servlet.sendJson( response, Map.of( "locked", false ) );
        } else {
            LOG.error( "Failed to unlock user {}: {}", loginName, err.get() );
            sendLifecycleFailure( response, loginName, "Failed to unlock user: " + loginName );
        }
    }
}
