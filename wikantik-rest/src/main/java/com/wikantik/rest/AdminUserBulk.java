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
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.authorize.Group;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * {@code POST /admin/users/bulk-action} for {@link AdminUserResource}: lock, unlock, delete and add-to-group over a
 * list of logins. Invariants: one failing id never aborts the rest; a group problem is a request-level 400/500
 * (not a per-id failure); the actor's own login is never bulk-deleted. The per-login locks go through the servlet's
 * package methods so a spied servlet is still honoured. Logs under {@link AdminUserResource}'s logger name.
 *
 * <p>Request body:
 * {@code { "action": "lock"|"unlock"|"delete"|"add-to-group", "ids": ["bob","alice"], "group": "editors" }}
 * ({@code group} only for add-to-group); the response is the standard bulk-result envelope
 * ({@code succeeded}, {@code failed}, {@code status}, {@code message}). One audit log entry per call.</p>
 */
final class AdminUserBulk {

    private static final Logger LOG = LogManager.getLogger( AdminUserResource.class );

    private final AdminUserResource servlet;

    AdminUserBulk( final AdminUserResource servlet ) {
        this.servlet = servlet;
    }

    /** Handles the whole bulk request, sending the response itself. */
    void handle( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        final String actor = currentLogin( request );
        final BulkTarget target = new BulkTarget();
        BulkActions.handle( request, response, "users", List.of(
                userAction( "lock", "users locked", id -> servlet.tryLockUser( id, actor ) ),
                userAction( "unlock", "users unlocked", id -> servlet.tryUnlockUser( id, actor ) ),
                userAction( "delete", "users deleted", id -> servlet.tryDeleteUser( id, actor, target.session ) ),
                new BulkActions.Action( "add-to-group", "users added to group",
                        perUser( id -> servlet.tryAddToGroup( id, target.group, target.session, actor ) ),
                        "id must be a non-blank string",
                        body -> " group=" + servlet.getJsonString( body, "group" ) ) ),
                ( action, body, resp ) -> prepareBulk( action, request, body, resp, target ) );
    }

    private static String currentLogin( final HttpServletRequest request ) {
        final Principal p = request.getUserPrincipal();
        return p != null ? p.getName() : null;
    }

    private static BulkActions.Action userAction( final String name, final String pastTense,
            final Function< String, Optional< String > > perUser ) {
        return new BulkActions.Action( name, pastTense, perUser( perUser ) );
    }

    /** Adapts a per-login attempt (empty on success, a message on failure) to the template's per-id handler. */
    private static BulkActions.IdHandler perUser( final Function< String, Optional< String > > attempt ) {
        return ( id, result ) -> {
            final Optional< String > err = attempt.apply( id );
            if ( err.isEmpty() ) {
                result.succeed( id );
            } else {
                result.fail( id, err.get() );
            }
        };
    }

    /** What the pre-step resolved for one bulk request: the add-to-group target and the acting session. */
    private static final class BulkTarget {
        private Group group;
        private Session session;
    }

    /**
     * The pre-step of the bulk template: {@code add-to-group} resolves its group once (a 400 when absent) and
     * {@code delete} looks up the acting session. Returns {@code false} when it has sent the error response.
     */
    private boolean prepareBulk( final String action, final HttpServletRequest request, final JsonObject body,
            final HttpServletResponse response, final BulkTarget target ) throws IOException {
        if ( "add-to-group".equals( action ) ) {
            return resolveGroupForBulkAdd( request, body, response, target );
        }
        if ( "delete".equals( action ) ) {
            target.session = Wiki.session().find( servlet.getEngine(), request );
        }
        return true;
    }

    /**
     * Resolves the target group (and acting session) for a bulk {@code add-to-group} request.
     * On failure, sends the appropriate error response itself and returns {@code false}.
     */
    private boolean resolveGroupForBulkAdd( final HttpServletRequest request, final JsonObject body,
            final HttpServletResponse response, final BulkTarget target ) throws IOException {
        final String groupName = servlet.getJsonString( body, "group" );
        if ( groupName == null || groupName.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "group is required for action 'add-to-group'" );
            return false;
        }
        try {
            target.group = servlet.getSubsystems().auth().groups().getGroup( groupName );
            target.session = Wiki.session().find( servlet.getEngine(), request );
            return true;
        } catch ( final NoSuchPrincipalException e ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Group not found: " + groupName );
            return false;
        } catch ( final Exception e ) {
            LOG.warn( "bulk add-to-group: could not resolve group actor={}: {}",
                    currentLogin( request ), e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to resolve group" );
            return false;
        }
    }

    /**
     * Deletes {@code loginName}. Rejects the actor's own login as a per-id
     * failure. Returns empty on success, error message on failure.
     */
    Optional< String > tryDelete( final String loginName, final String actor, final Session session ) {
        if ( loginName.equals( actor ) ) {
            return Optional.of( "Cannot delete yourself" );
        }
        try {
            servlet.userDeletionService().delete( session, loginName );
            return Optional.empty();
        } catch ( final Exception e ) {
            LOG.warn( "bulk-delete: failed to delete user={}: {}", loginName, e.getMessage(), e );
            return Optional.of( e.getMessage() != null ? e.getMessage() : "User not found" );
        }
    }

    /**
     * Adds {@code loginName} as a member of {@code group}. Returns empty on
     * success, error message on failure. Verifies the login exists before
     * adding.
     */
    Optional< String > tryAddToGroup( final String loginName, final Group group,
            final Session session, final String actor ) {
        try {
            // Verify the user exists before adding to group
            servlet.getUserDatabase().findByLoginName( loginName );
            // Add using a login-name principal so the GroupDatabase persists it
            // in the standard way that matches how members are resolved.
            final Principal userPrincipal = new com.wikantik.auth.WikiPrincipal(
                    loginName, com.wikantik.auth.WikiPrincipal.LOGIN_NAME );
            group.add( userPrincipal );
            servlet.getSubsystems().auth().groups().setGroup( session, group );
            return Optional.empty();
        } catch ( final Exception e ) {
            LOG.warn( "bulk-add-to-group: failed to add user={} actor={}: {}",
                    loginName, actor, e.getMessage(), e );
            return Optional.of( e.getMessage() != null ? e.getMessage() : "Failed to add user to group" );
        }
    }
}
