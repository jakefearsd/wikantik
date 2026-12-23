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

import java.util.Optional;

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Map;

/**
 * REST controller for admin user management.
 * <p>
 * Mapped to {@code /admin/users/*}. All requests are pre-authorized by
 * {@link AdminAuthFilter}. Handles:
 * <ul>
 *   <li>{@code GET /admin/users} — list all users</li>
 *   <li>{@code GET /admin/users/{loginName}} — get user profile</li>
 *   <li>{@code POST /admin/users} — create user</li>
 *   <li>{@code PUT /admin/users/{loginName}} — update user</li>
 *   <li>{@code DELETE /admin/users/{loginName}} — delete user</li>
 *   <li>{@code POST /admin/users/{loginName}/lock} — lock user account</li>
 *   <li>{@code POST /admin/users/{loginName}/unlock} — unlock user account</li>
 * </ul>
 */
@RestController
@RequestMapping( { "/admin/users/**", "/admin/users" } )
public class AdminUserResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminUserResource.class );

    /**
     * Sentinel "lock indefinitely" expiry. Must stay within the range every supported
     * UserDatabase backend can persist: the JDBC backend writes this to a PostgreSQL
     * {@code TIMESTAMP} column whose maximum is year 294276, so {@code new Date(Long.MAX_VALUE)}
     * (year ~292278994) overflows and the lock save fails. Year 9999 is unambiguously
     * "indefinite" for account-locking purposes and persists cleanly everywhere.
     */
    static final Date INDEFINITE_LOCK_EXPIRY =
            new GregorianCalendar( 9999, Calendar.DECEMBER, 31, 23, 59, 59 ).getTime();

    public AdminUserResource( final Engine engine ) {
        super( engine );
    }

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    protected UserDatabase getUserDatabase() {
        return getSubsystems().auth().users().getUserDatabase();
    }

    protected com.wikantik.comments.PageOwnerService pageOwners() {
        final var persistence = getSubsystems().persistence();
        return persistence == null ? null : persistence.pageOwners();
    }

    /** Built from this class's overridable accessors so tests can substitute any collaborator. */
    @Override
    protected com.wikantik.auth.UserDeletionService userDeletionService() {
        final var persistence = getSubsystems().persistence();
        return new com.wikantik.auth.UserDeletionService(
                getEngine(), getUserDatabase(), getGroupManager(),
                com.wikantik.auth.apikeys.ApiKeyServiceHolder.get( getEngine().getWikiProperties() ),
                pageOwners(), persistence == null ? null : persistence.trustedAuthors() );
    }

    /**
     * What a route runs, against the controller that dispatched it (passed in rather than captured, so a table
     * copied along with a spied controller still reaches the spy): the request, the response, and the path
     * parameter (the path info without its leading slash).
     */
    @FunctionalInterface
    private interface Route {
        void run( AdminUserResource self, HttpServletRequest request, HttpServletResponse response,
                  String pathParam ) throws IOException;
    }

    /**
     * One table per HTTP method, built at the first request. The key is the raw path parameter, with {@code ""} standing for
     * "no path"; matching the raw string rather than segments keeps a trailing slash or an embedded slash exactly
     * as hand-routed before. {@code POST bulk-action} is registered ahead of the {@code {login}/lock} suffix routes.
     */
    private volatile Map< String, PathRouteTable< Route > > routes;

    private Map< String, PathRouteTable< Route > > routes() {
        Map< String, PathRouteTable< Route > > r = routes;
        if ( r == null ) {
            final Route loginRequired = ( self, req, resp, pathParam ) ->
                    self.sendError( resp, HttpServletResponse.SC_BAD_REQUEST, "Login name required in path" );
            r = Map.of(
                "GET", PathRouteTable.< Route >builder()
                        .exact( NO_PATH, ( self, req, resp, p ) -> self.handleListUsers( resp ) )
                        .when( p -> true, ( self, req, resp, p ) -> self.handleGetUser( resp, p ) )
                        .build(),
                "POST", PathRouteTable.< Route >builder()
                        .exact( "bulk-action", ( self, req, resp, p ) -> self.doBulkAction( req, resp ) )
                        .exact( NO_PATH, ( self, req, resp, p ) -> new AdminUserWrites( self ).create( req, resp ) )
                        .when( p -> p.endsWith( LOCK ),
                                ( self, req, resp, p ) -> new AdminUserLocks( self ).handleLock( req, resp, withoutSuffix( p, LOCK ) ) )
                        .when( p -> p.endsWith( UNLOCK ),
                                ( self, req, resp, p ) -> new AdminUserLocks( self ).handleUnlock( req, resp, withoutSuffix( p, UNLOCK ) ) )
                        .build(),
                "PUT", PathRouteTable.< Route >builder()
                        .exact( NO_PATH, loginRequired )
                        .when( p -> true, ( self, req, resp, p ) -> new AdminUserWrites( self ).update( req, resp, p ) )
                        .build(),
                "DELETE", PathRouteTable.< Route >builder()
                        .exact( NO_PATH, loginRequired )
                        .when( p -> true, ( self, req, resp, p ) -> self.handleDeleteUser( req, resp, p ) )
                        .build() );
            routes = r;
        }
        return r;
    }

    private static final String NO_PATH = "";
    private static final String LOCK = "/lock";
    private static final String UNLOCK = "/unlock";

    private static String withoutSuffix( final String pathParam, final String suffix ) {
        return pathParam.substring( 0, pathParam.length() - suffix.length() );
    }

    private void dispatch( final String method, final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final String pathParam = extractPathParam( request );
        final String key = pathParam == null ? NO_PATH : pathParam;
        final Optional< Route > route = routes().get( method ).match( key );
        if ( route.isPresent() ) {
            route.get().run( this, request, response, key );
        } else {
            sendError( response, HttpServletResponse.SC_NOT_FOUND, "Unknown endpoint" );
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

    private void doBulkAction( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        new AdminUserBulk( this ).handle( request, response );
    }

    // ---- per-id operations, shared by the single-item and bulk paths ----

    /** Locks {@code loginName} indefinitely; empty on success, an error message on failure. */
    Optional< String > tryLockUser( final String loginName, final String actor ) {
        return new AdminUserLocks( this ).tryLock( loginName, actor );
    }

    /** Unlocks {@code loginName}; empty on success, an error message on failure. */
    Optional< String > tryUnlockUser( final String loginName, final String actor ) {
        return new AdminUserLocks( this ).tryUnlock( loginName, actor );
    }

    /** Deletes {@code loginName}, refusing the actor's own login; empty on success, an error message on failure. */
    Optional< String > tryDeleteUser( final String loginName, final String actor, final Session session ) {
        return new AdminUserBulk( this ).tryDelete( loginName, actor, session );
    }

    /** Adds {@code loginName} to {@code group}; empty on success, an error message on failure. */
    Optional< String > tryAddToGroup( final String loginName, final Group group,
            final Session session, final String actor ) {
        return new AdminUserBulk( this ).tryAddToGroup( loginName, group, session, actor );
    }

    private void handleListUsers( final HttpServletResponse response ) throws IOException {
        try {
            final UserDatabase db = getUserDatabase();
            final List< Map< String, Object > > users = new ArrayList<>();
            for ( final UserProfile profile : db.findAllProfiles() ) {
                try {
                    users.add( profileToMap( profile ) );
                } catch ( final Exception e ) {
                    String loginInfo = "unknown";
                    try {
                        loginInfo = profile != null ? profile.getLoginName() : "unknown";
                    } catch ( final Exception ex ) {
                        LOG.warn( "Could not resolve login name of unmappable profile: {}", ex.getMessage() );
                    }
                    LOG.warn( "Failed to map profile for login={}: {}", loginInfo, e.getMessage(), e );
                    // Continue with next profile; skip this one
                }
            }
            users.sort( Comparator.comparing( m -> String.valueOf( m.get( "loginName" ) ) ) );
            sendJson( response, Map.of( "users", users ) );
        } catch ( final WikiSecurityException e ) {
            LOG.error( "Failed to list users", e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to list users" );
        }
    }

    private void handleGetUser( final HttpServletResponse response, final String loginName ) throws IOException {
        try {
            final UserProfile profile = getUserDatabase().findByLoginName( loginName );
            sendJson( response, profileToMap( profile ) );
        } catch ( final com.wikantik.auth.NoSuchPrincipalException e ) {
            sendNotFound( response, "User not found: " + loginName );
        } catch ( final Exception e ) {
            LOG.error( "Failed to load user {}: {}", loginName, e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to load user: " + loginName );
        }
    }

    private void handleDeleteUser( final HttpServletRequest request, final HttpServletResponse response,
                                   final String loginName ) throws IOException {
        try {
            userDeletionService().delete( Wiki.session().find( getEngine(), request ), loginName );
            LOG.info( "Deleted user: {}", loginName );
            sendJson( response, Map.of( "success", true ) );
        } catch ( final com.wikantik.auth.NoSuchPrincipalException e ) {
            LOG.error( "Failed to delete user {}: {}", loginName, e.getMessage() );
            sendNotFound( response, "User not found: " + loginName );
        } catch ( final Exception e ) {
            // A fail-closed cleanup step (API keys / groups / trusted author) refused; the account is still there.
            LOG.error( "Failed to delete user {}: {}", loginName, e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Could not delete user " + loginName + "; the account was left in place — retry" );
        }
    }

    private GroupManager getGroupManager() {
        return getSubsystems().auth().groups();
    }

    Map< String, Object > profileToMap( final UserProfile profile ) {
        final Map< String, Object > map = UserProfileMapping.coreFields( profile, this::formatDate );
        map.put( "lastLogin", formatDate( profile.getLastLogin() ) );

        final Date lockExpiry = profile.getLockExpiry();
        final boolean locked = lockExpiry != null && lockExpiry.after( new Date() );
        map.put( "locked", locked );
        if ( locked ) {
            map.put( "lockExpiry", formatDate( lockExpiry ) );
        }
        map.put( "passwordMustChange", profile.isPasswordMustChange() );
        return map;
    }

}
