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
package com.wikantik.scim;

import com.google.gson.JsonObject;
import com.wikantik.WikiEngine;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.UserManager;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.user.UserDatabase;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * SCIM 2.0 Groups resource servlet ({@code /scim/v2/Groups} and {@code /scim/v2/Groups/*}).
 *
 * <p>Implements:
 * <ul>
 *   <li>POST   /scim/v2/Groups        — create a group</li>
 *   <li>GET    /scim/v2/Groups/{name} — retrieve by name</li>
 *   <li>GET    /scim/v2/Groups        — list / filter (displayName eq)</li>
 *   <li>PUT    /scim/v2/Groups/{name} — replace membership</li>
 *   <li>PATCH  /scim/v2/Groups/{name} — partial membership update</li>
 *   <li>DELETE /scim/v2/Groups/{name} — hard delete</li>
 * </ul>
 * All responses use {@code Content-Type: application/scim+json}.
 *
 * <p><strong>Admin-role invariant:</strong> this resource only calls {@link GroupManager} and
 * {@link UserDatabase}. It never writes the {@code roles} table or invokes any role-management API.
 * But administrator access <em>is</em> membership of the wiki group named {@code Admin} (the default
 * policy grants that group {@code AllPermission}), so writing that group over SCIM would let an IdP
 * (or anyone holding the SCIM token) replace the administrators or delete the group. SCIM therefore
 * never writes it: {@code POST} with displayName {@code Admin}, and {@code PUT}, {@code PATCH} and
 * {@code DELETE} on {@code /Groups/Admin}, are refused with {@code 403} before any
 * {@link GroupManager} call, the name matched case-insensitively. The refusal is logged at WARN and
 * audited as {@link AuditOutcome#DENIED} under the usual {@code scim.group.*} event type. Reads
 * ({@code GET} and list/filter) are unaffected. The Admin group is changed in the wiki's admin UI.</p>
 */
public class ScimGroupResource extends AbstractScimServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LogManager.getLogger( ScimGroupResource.class );
    private static final String SCIM_ACTOR = "scim";
    /** The wiki group whose membership carries AllPermission; never written over SCIM. */
    private static final String ADMIN_GROUP = "Admin";
    private static final String EVENT_CREATE = "scim.group.create";
    private static final String EVENT_UPDATE = "scim.group.update";
    private static final String EVENT_DELETE = "scim.group.delete";
    // CONTENT_TYPE, GSON, and the parse/send helpers are inherited from AbstractScimServlet.

    private transient Engine engine;

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config );
        LOG.info( "ScimGroupResource initialized (engine={})", engine != null );
    }

    // -------------------------------------------------------------------------
    // Identity hooks
    // -------------------------------------------------------------------------

    @Override
    protected String identifierLabel() {
        return "group name";
    }

    @Override
    protected String extractIdentifier( final HttpServletRequest req ) {
        return ScimIo.extractPathSegment( req );
    }

    // -------------------------------------------------------------------------
    // Handlers
    // -------------------------------------------------------------------------

    @Override
    protected void handleCreate( final HttpServletRequest req, final HttpServletResponse resp )
            throws IOException {
        final JsonObject body = parseBody( req, resp );
        if ( body == null ) return;

        final String displayName = ScimGroupMapper.readDisplayName( body );
        if ( displayName == null || displayName.isBlank() ) {
            sendError( resp, 400, "invalidValue", "displayName is required" );
            return;
        }
        if ( refuseAdminGroupWrite( "POST", EVENT_CREATE, displayName, resp ) ) return;

        final Backends be = requireBackends( resp );
        if ( be == null ) return;
        final GroupManager gm = be.gm();
        final UserDatabase db = be.db();

        // 409 if group already exists
        try {
            gm.getGroup( displayName );
            sendError( resp, 409, "uniqueness", "Group '" + displayName + "' already exists." );
            return;
        } catch ( final NoSuchPrincipalException ignored ) {
            LOG.debug( "No group named '{}'; proceeding to create it: {}", displayName, ignored.getMessage() );
            // Expected — group does not exist; proceed to create
        }

        // RFC 7644 §3.3: a name already used by an account is a uniqueness conflict.
        if ( ProfileNameRules.usedByAnotherAccount( db, null, displayName ) ) {
            sendError( resp, 409, "uniqueness",
                    "Group name '" + displayName + "' is already used by a user account." );
            return;
        }

        final List<String> memberUids = readMemberUidsOrReject( body, resp );
        if ( memberUids == null ) return;

        try {
            saveGroupWithMembers( displayName, memberUids, gm, db );
            auditRecord( EVENT_CREATE, displayName );

            final Group saved = gm.getGroup( displayName );
            final String usersBase = usersBaseUrl( req );
            final String groupsBase = groupsBaseUrl( req );
            resp.setStatus( 201 );
            resp.setHeader( "Location", groupsBase + "/" + displayName );
            sendScim( resp, ScimGroupMapper.toScim( saved, usersBase, groupsBase, login -> loginToUid( login, db ) ) );
        } catch ( final InvalidMemberException e ) {
            sendError( resp, 400, "invalidValue", e.getMessage() );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found after create: " + displayName );
        } catch ( final WikiException e ) {
            LOG.warn( "SCIM create group={} failed: {}", displayName, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to create group: " + e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM create group={} unexpected error: {}", displayName, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error creating group" );
        }
    }

    @Override
    protected void handleGet( final String name, final HttpServletRequest req,
                              final HttpServletResponse resp ) throws IOException {
        final Backends be = requireBackends( resp );
        if ( be == null ) return;
        final GroupManager gm = be.gm();
        final UserDatabase db = be.db();

        try {
            final Group group = gm.getGroup( name );
            sendScim( resp, ScimGroupMapper.toScim( group, usersBaseUrl( req ), groupsBaseUrl( req ),
                    login -> loginToUid( login, db ) ) );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found: " + name );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM GET group name={} error: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error retrieving group" );
        }
    }

    @Override
    protected void handleList( final HttpServletRequest req, final HttpServletResponse resp )
            throws IOException {
        final Backends be = requireBackends( resp );
        if ( be == null ) return;
        final GroupManager gm = be.gm();
        final UserDatabase db = be.db();

        final String filter = req.getParameter( "filter" );
        final int startIndex = parseIntParam( req, "startIndex", 1 );
        final int count = parseIntParam( req, "count", 100 );
        final String usersBase = usersBaseUrl( req );
        final String groupsBase = groupsBaseUrl( req );

        try {
            final List<Group> matched = matchGroups( filter, gm );

            final JsonObject listResp = ScimIo.buildListResponse( matched, startIndex, count,
                    g -> ScimGroupMapper.toScim( g, usersBase, groupsBase, login -> loginToUid( login, db ) ) );
            sendScim( resp, listResp );

        } catch ( final ScimFilterParser.UnsupportedFilterException e ) {
            sendError( resp, 400, "invalidFilter", e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM list groups error: {}", e.getMessage(), e );
            sendError( resp, 500, null, "Internal error listing groups" );
        }
    }

    @Override
    protected void handleReplace( final String name, final HttpServletRequest req,
                                  final HttpServletResponse resp ) throws IOException {
        if ( refuseAdminGroupWrite( "PUT", EVENT_UPDATE, name, resp ) ) return;
        final Backends be = requireBackends( resp );
        if ( be == null ) return;
        final GroupManager gm = be.gm();
        final UserDatabase db = be.db();

        // RFC 7644 section 3.5.1: PUT replaces an existing resource; it never creates one.
        try {
            gm.getGroup( name );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found: " + name );
            return;
        }

        final JsonObject body = parseBody( req, resp );
        if ( body == null ) return;

        final List<String> memberUids = readMemberUidsOrReject( body, resp );
        if ( memberUids == null ) return;

        try {
            saveGroupWithMembers( name, memberUids, gm, db );
            auditRecord( EVENT_UPDATE, name );

            final Group saved = gm.getGroup( name );
            sendScim( resp, ScimGroupMapper.toScim( saved, usersBaseUrl( req ), groupsBaseUrl( req ),
                    login -> loginToUid( login, db ) ) );
        } catch ( final InvalidMemberException e ) {
            sendError( resp, 400, "invalidValue", e.getMessage() );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found: " + name );
        } catch ( final WikiException e ) {
            LOG.warn( "SCIM PUT group={} failed: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to update group: " + e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM PUT group={} unexpected error: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error updating group" );
        }
    }

    @Override
    protected void handlePatch( final String name, final HttpServletRequest req,
                                final HttpServletResponse resp ) throws IOException {
        if ( refuseAdminGroupWrite( "PATCH", EVENT_UPDATE, name, resp ) ) return;
        final Backends be = requireBackends( resp );
        if ( be == null ) return;
        final GroupManager gm = be.gm();
        final UserDatabase db = be.db();

        // Load current members as uids
        final Group current;
        try {
            current = gm.getGroup( name );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found: " + name );
            return;
        }

        final LinkedHashSet<String> currentUids = new LinkedHashSet<>();
        for ( final Principal p : current.members() ) {
            final String uid = loginToUid( p.getName(), db );
            if ( uid != null ) currentUids.add( uid );
        }

        final JsonObject body = parseBody( req, resp );
        if ( body == null ) return;

        try {
            final LinkedHashSet<String> newUids = ScimGroupPatchApplier.apply( currentUids, body );
            saveGroupWithMembers( name, new ArrayList<>( newUids ), gm, db );
            auditRecord( EVENT_UPDATE, name );

            final Group saved = gm.getGroup( name );
            sendScim( resp, ScimGroupMapper.toScim( saved, usersBaseUrl( req ), groupsBaseUrl( req ),
                    login -> loginToUid( login, db ) ) );
        } catch ( final ScimGroupPatchApplier.UnsupportedGroupPatchException e ) {
            sendError( resp, 400, "invalidPath", e.getMessage() );
        } catch ( final InvalidMemberException e ) {
            sendError( resp, 400, "invalidValue", e.getMessage() );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found after patch: " + name );
        } catch ( final WikiException e ) {
            LOG.warn( "SCIM PATCH group={} failed: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to patch group: " + e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM PATCH group={} unexpected error: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error patching group" );
        }
    }

    @Override
    protected void handleDelete( final String name, final HttpServletResponse resp )
            throws IOException {
        if ( refuseAdminGroupWrite( "DELETE", EVENT_DELETE, name, resp ) ) return;
        final GroupManager gm = getGroupManager();
        if ( gm == null ) { sendError( resp, 503, null, "group manager unavailable" ); return; }

        try {
            gm.removeGroup( name );
            auditRecord( EVENT_DELETE, name );
            resp.setStatus( 204 );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "Group not found: " + name );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "SCIM DELETE group={} security error: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to delete group: " + e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM DELETE group={} unexpected error: {}", name, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error deleting group" );
        }
    }

    // -------------------------------------------------------------------------
    // Core helper: save group with resolved members (uid → loginName)
    // -------------------------------------------------------------------------

    /**
     * Maps each uid to a loginName, builds a newline-separated member line,
     * then calls {@code parseGroup} + {@code setGroup}. Any unresolved uid
     * causes a 400-mapped {@link InvalidMemberException} — no partial apply.
     */
    private void saveGroupWithMembers( final String name, final List<String> memberUids,
                                        final GroupManager gm, final UserDatabase db )
            throws InvalidMemberException, WikiException {
        final List<String> loginNames = new ArrayList<>( memberUids.size() );
        for ( final String uid : memberUids ) {
            try {
                loginNames.add( db.findByUid( uid ).getLoginName() );
            } catch ( final NoSuchPrincipalException e ) {
                throw new InvalidMemberException( "No user found for member uid '" + uid + "'" );
            }
        }

        final String memberLine = String.join( "\n", loginNames );
        final Session sysSession = WikiSession.getWikiSession( engine, null );
        final Group group = gm.parseGroup( name, memberLine, true );
        gm.setGroup( sysSession, group );
    }

    /** Signals that a member uid could not be resolved — maps to HTTP 400 invalidValue. */
    private static final class InvalidMemberException extends Exception {
        private static final long serialVersionUID = 1L;

        InvalidMemberException( final String m ) { super( m ); }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** The managers every group operation needs; resolved together so a missing one is one 503. */
    private record Backends( GroupManager gm, UserDatabase db ) {}

    /**
     * Resolves the group manager and user database, answering 503 for the first one that is
     * unavailable (group manager is checked first).
     *
     * @return the pair, or {@code null} if a 503 has been written and the caller must return
     */
    private Backends requireBackends( final HttpServletResponse resp ) throws IOException {
        final GroupManager gm = getGroupManager();
        if ( gm == null ) { sendError( resp, 503, null, "group manager unavailable" ); return null; }
        final UserDatabase db = getUserDatabase();
        if ( db == null ) { sendError( resp, 503, null, "user database unavailable" ); return null; }
        return new Backends( gm, db );
    }

    /**
     * Reads the {@code members} uids, answering 400 {@code invalidValue} for nested groups.
     *
     * @return the uids, or {@code null} if a 400 has been written and the caller must return
     */
    private List<String> readMemberUidsOrReject( final JsonObject body, final HttpServletResponse resp )
            throws IOException {
        try {
            return ScimGroupMapper.readMemberUids( body );
        } catch ( final ScimGroupMapper.NestedGroupUnsupportedException e ) {
            sendError( resp, 400, "invalidValue", e.getMessage() );
            return null;
        }
    }

    /**
     * Resolves a list request's {@code filter}: absent, blank or unparseable-as-eq-empty means every
     * group; {@code displayName eq} means at most one.
     *
     * @throws ScimFilterParser.UnsupportedFilterException for any other attribute; the caller maps it
     *         to 400 {@code invalidFilter}
     */
    private static List<Group> matchGroups( final String filter, final GroupManager gm ) {
        if ( filter == null || filter.isBlank() ) {
            return listAllGroups( gm );
        }
        final var eq = ScimFilterParser.parse( filter );
        if ( eq.isEmpty() ) {
            return listAllGroups( gm );
        }
        final ScimFilterParser.Eq eq0 = eq.get();
        if ( !"displayName".equals( eq0.attribute() ) ) {
            throw new ScimFilterParser.UnsupportedFilterException(
                    "Filtering on '" + eq0.attribute() + "' is not supported for Groups" );
        }
        final List<Group> byName = new ArrayList<>();
        try {
            byName.add( gm.getGroup( eq0.value() ) );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.debug( "No group named '{}'; filter matches nothing: {}", eq0.value(), e.getMessage() );
            // no match -- empty result
        }
        return byName;
    }

    /** Resolves a loginName to its uid; returns {@code null} if not found (mapper skips nulls). */
    private static String loginToUid( final String login, final UserDatabase db ) {
        try {
            return db.findByLoginName( login ).getUid();
        } catch ( final NoSuchPrincipalException e ) {
            // The mapper skips nulls by contract.
            LOG.debug( "No user with login '{}'; no uid: {}", login, e.getMessage() );
            return null;
        }
    }

    /** Lists all groups via {@code getRoles()} — exactly as {@code AdminGroupResource.handleListGroups} does. */
    private static List<Group> listAllGroups( final GroupManager gm ) {
        final Principal[] principals = gm.getRoles();
        final List<Group> groups = new ArrayList<>( principals.length );
        for ( final Principal p : principals ) {
            try {
                groups.add( gm.getGroup( p.getName() ) );
            } catch ( final NoSuchPrincipalException e ) {
                LOG.warn( "ScimGroupResource: could not load group '{}': {}", p.getName(), e.getMessage() );
            }
        }
        return groups;
    }

    /** Derives the Users base URL, e.g. {@code https://host/scim/v2/Users}. */
    private static String usersBaseUrl( final HttpServletRequest req ) {
        final String url = req.getRequestURL().toString();
        final int idx = url.indexOf( "/Groups" );
        if ( idx >= 0 ) {
            return url.substring( 0, idx ) + "/Users";
        }
        return url.replaceAll( "/Groups.*$", "/Users" );
    }

    /** Derives the Groups base URL, e.g. {@code https://host/scim/v2/Groups}. */
    private static String groupsBaseUrl( final HttpServletRequest req ) {
        final String url = req.getRequestURL().toString();
        final int idx = url.indexOf( "/Groups" );
        return idx >= 0 ? url.substring( 0, idx + "/Groups".length() ) : url;
    }

    private GroupManager getGroupManager() {
        if ( engine == null ) return null;
        try {
            if ( engine instanceof WikiEngine we ) {
                return we.getManager( GroupManager.class );
            }
            LOG.warn( "ScimGroupResource: engine is not a WikiEngine; cannot obtain GroupManager" );
            return null;
        } catch ( final Exception e ) {
            LOG.warn( "ScimGroupResource: could not obtain GroupManager: {}", e.getMessage(), e );
            return null;
        }
    }

    private UserDatabase getUserDatabase() {
        if ( engine == null ) return null;
        try {
            if ( engine instanceof WikiEngine we ) {
                return we.getManager( UserManager.class ).getUserDatabase();
            }
            LOG.warn( "ScimGroupResource: engine is not a WikiEngine; cannot obtain UserDatabase" );
            return null;
        } catch ( final Exception e ) {
            LOG.warn( "ScimGroupResource: could not obtain UserDatabase: {}", e.getMessage(), e );
            return null;
        }
    }

    private AuditService getAuditService() {
        return ( engine instanceof WikiEngine we ) ? we.getAuditService() : null;
    }

    /**
     * Refuses a SCIM write to the {@code Admin} group. Membership of that group is administrator
     * access (AllPermission), so it is changed only in the wiki's admin UI, never by an IdP.
     *
     * @return {@code true} if the request targeted the Admin group and a 403 has been written (the
     *         caller must return without touching any group); {@code false} for any other group
     */
    private boolean refuseAdminGroupWrite( final String method, final String eventType, final String name,
                                           final HttpServletResponse resp ) throws IOException {
        if ( name == null || !ADMIN_GROUP.equalsIgnoreCase( name.strip() ) ) return false;
        LOG.warn( "SCIM {} refused: group '{}' is the Admin group and is not managed over SCIM", method, name );
        auditRecord( eventType, name, AuditOutcome.DENIED );
        sendError( resp, 403, null, "The Admin group is not managed over SCIM; "
                + "change its membership in the wiki's admin UI." );
        return true;
    }

    private void auditRecord( final String eventType, final String name ) {
        auditRecord( eventType, name, AuditOutcome.SUCCESS );
    }

    private void auditRecord( final String eventType, final String name, final AuditOutcome outcome ) {
        final AuditService audit = getAuditService();
        if ( audit == null ) return;
        try {
            audit.record( AuditEntry.builder()
                    .eventTime( Instant.now() )
                    .category( AuditCategory.ADMIN )
                    .eventType( eventType )
                    .outcome( outcome )
                    .actorPrincipal( SCIM_ACTOR )
                    .actorType( "system" )
                    .targetType( "group" )
                    .targetId( name )
                    .targetLabel( name )
                    .build() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM audit record failed for event={} group={}: {}", eventType, name, e.getMessage(), e );
        }
    }

}
