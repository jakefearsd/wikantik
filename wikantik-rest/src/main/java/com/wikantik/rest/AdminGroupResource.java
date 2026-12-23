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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST controller for admin group management.
 * <p>
 * Mapped to {@code /admin/groups/*}. All requests are pre-authorized by
 * {@link AdminAuthFilter}. Handles:
 * <ul>
 *   <li>{@code GET /admin/groups} — list all groups with members</li>
 *   <li>{@code GET /admin/groups/{name}} — get single group</li>
 *   <li>{@code PUT /admin/groups/{name}} — create or update group</li>
 *   <li>{@code DELETE /admin/groups/{name}} — delete group</li>
 * </ul>
 */
@RestController
@RequestMapping( { "/admin/groups/**", "/admin/groups" } )
public class AdminGroupResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminGroupResource.class );

    public AdminGroupResource( final Engine engine ) {
        super( engine );
    }

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    /** True if {@code name} is the login name of an existing account. */
    private boolean isLoginName( final String name ) {
        if ( name.isEmpty() ) {
            return false;
        }
        try {
            getSubsystems().auth().users().getUserDatabase().findByLoginName( name );
            return true;
        } catch ( final NoSuchPrincipalException e ) {
            // Expected for an entry that is not a login name; the caller reports it.
            LOG.debug( "Group member '{}' is not a login name: {}", name, e.getMessage() );
            return false;
        }
    }

    GroupManager getGroupManager() {
        return getSubsystems().auth().groups();
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String pathParam = extractPathParam( request );

        if ( pathParam == null ) {
            handleListGroups( response );
        } else {
            handleGetGroup( response, pathParam );
        }
    }

    @PutMapping
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String groupName = extractPathParam( request );
        if ( groupName == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Group name required in path" );
            return;
        }
        handleCreateOrUpdateGroup( request, response, groupName );
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String groupName = extractPathParam( request );
        if ( groupName == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Group name required in path" );
            return;
        }
        handleDeleteGroup( response, groupName );
    }

    private void handleListGroups( final HttpServletResponse response ) throws IOException {
        try {
            final GroupManager gm = getGroupManager();
            final Principal[] groupPrincipals = gm.getRoles();
            final List< Map< String, Object > > groups = new ArrayList<>();

            for ( final Principal gp : groupPrincipals ) {
                try {
                    final Group group = gm.getGroup( gp.getName() );
                    groups.add( groupToMap( group ) );
                } catch ( final Exception e ) {
                    LOG.warn( "Could not load group {}: {}", gp.getName(), e.getMessage() );
                }
            }

            sendJson( response, Map.of( "groups", groups ) );
        } catch ( final Exception e ) {
            LOG.error( "Failed to list groups", e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to list groups" );
        }
    }

    private void handleGetGroup( final HttpServletResponse response, final String groupName ) throws IOException {
        try {
            final Group group = getGroupManager().getGroup( groupName );
            sendJson( response, groupToMap( group ) );
        } catch ( final NoSuchPrincipalException e ) {
            sendNotFound( response, "Group not found: " + groupName );
        } catch ( final Exception e ) {
            LOG.error( "Failed to load group {}: {}", groupName, e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to load group: " + groupName );
        }
    }

    private void handleCreateOrUpdateGroup( final HttpServletRequest request, final HttpServletResponse response,
                                             final String groupName ) throws IOException {
        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) return;

        try {
            final GroupManager gm = getGroupManager();

            final boolean membersGiven = body.has( "members" ) && body.get( "members" ).isJsonArray();
            final List< String > members = membersGiven ? memberNames( body.getAsJsonArray( "members" ) ) : List.of();
            final List< String > notLogins = members.stream().filter( member -> !isLoginName( member ) ).toList();
            // Group membership is resolved by login name only, so any other entry would never match.
            if ( !notLogins.isEmpty() ) {
                sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                        "Group members must be existing login names; not a login name: " + String.join( ", ", notLogins ) );
                return;
            }

            final boolean emptied = membersGiven && members.isEmpty();
            // Refused here and not only by the group database: setGroup swaps the group in memory before it saves
            if ( emptied && "Admin".equals( groupName ) ) {
                sendError( response, HttpServletResponse.SC_BAD_REQUEST, "The Admin group must have at least one member." );
                return;
            }

            // Parse (one member per line) and create/update the group
            final Group group = gm.parseGroup( groupName, String.join( "\n", members ), true );
            if ( emptied ) {
                group.clear();   // parseGroup keeps the members for an empty line; here an empty list means nobody
            }

            // Get the session for setGroup
            final Session session = Wiki.session().find( getEngine(), request );
            gm.setGroup( session, group );

            LOG.info( "Created/updated group: {}", groupName );
            response.setStatus( HttpServletResponse.SC_OK );
            sendJson( response, groupToMap( gm.getGroup( groupName ) ) );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "Failed to create/update group {}: {}", groupName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Failed to create/update group: " + e.getMessage() );
        } catch ( final Exception e ) {
            LOG.error( "Failed to create/update group {}", groupName, e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to create/update group" );
        }
    }

    private static List< String > memberNames( final JsonArray members ) {
        final List< String > names = new ArrayList<>();
        members.forEach( member -> names.add( member.getAsString().trim() ) );
        return names;
    }

    private void handleDeleteGroup( final HttpServletResponse response, final String groupName ) throws IOException {
        try {
            getGroupManager().removeGroup( groupName );
            LOG.info( "Deleted group: {}", groupName );
            sendJson( response, Map.of( "success", true ) );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.warn( "Cannot delete group {}: {}", groupName, e.getMessage() );
            sendNotFound( response, "Group not found: " + groupName );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "Cannot delete group {}: {}", groupName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() );
        } catch ( final Exception e ) {
            LOG.error( "Failed to delete group {}: {}", groupName, e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to delete group: " + groupName );
        }
    }

    private Map< String, Object > groupToMap( final Group group ) {
        final Map< String, Object > map = new LinkedHashMap<>();
        map.put( "name", group.getName() );

        final List< String > memberNames = new ArrayList<>();
        for ( final Principal member : group.members() ) {
            memberNames.add( member.getName() );
        }
        map.put( "members", memberNames );
        map.put( "creator", group.getCreator() );
        map.put( "created", group.getCreated() );
        map.put( "modifier", group.getModifier() );
        map.put( "lastModified", group.getLastModified() );
        return map;
    }

}
