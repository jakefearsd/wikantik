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
import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.ProfileChangeNotifier;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.UserLifecycleService;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.sso.SSOAutoProvisionService;
import com.wikantik.auth.user.DeletedLoginException;
import com.wikantik.auth.user.ProfileConflictException;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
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
import java.util.List;
import java.util.UUID;

/**
 * SCIM 2.0 Users resource servlet ({@code /scim/v2/Users} and {@code /scim/v2/Users/*}).
 *
 * <p>Implements:
 * <ul>
 *   <li>POST   /scim/v2/Users       — provision a user (SSO fail-closed)</li>
 *   <li>GET    /scim/v2/Users/{id}  — retrieve by uid</li>
 *   <li>GET    /scim/v2/Users       — list / filter (userName, externalId)</li>
 *   <li>PUT    /scim/v2/Users/{id}  — replace attributes</li>
 *   <li>PATCH  /scim/v2/Users/{id}  — partial update</li>
 *   <li>DELETE /scim/v2/Users/{id}  — soft-delete (deactivate)</li>
 * </ul>
 * All responses use {@code Content-Type: application/scim+json}.</p>
 *
 * <p>The engine is resolved once in {@link #init(ServletConfig)} via
 * {@code Wiki.engine().find(config)}; managers are obtained lazily from it.</p>
 */
public class ScimUserResource extends AbstractScimServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LogManager.getLogger( ScimUserResource.class );
    private static final String SCIM_ACTOR = "scim";
    // CONTENT_TYPE, GSON, and the parse/send helpers are inherited from AbstractScimServlet.

    private transient Engine engine;

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config );
        LOG.info( "ScimUserResource initialized (engine={})", engine != null );
    }

    // -------------------------------------------------------------------------
    // Identity hooks
    // -------------------------------------------------------------------------

    @Override
    protected String identifierLabel() {
        return "user id";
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

        final ScimUserMapper.CreateFields requested = ScimUserMapper.readCreate( body );
        if ( requested.userName() == null || requested.userName().isBlank() ) {
            sendError( resp, 400, "invalidValue", "userName is required" );
            return;
        }

        final UserDatabase db = getUserDatabase();
        if ( db == null ) {
            sendError( resp, 503, null, "user database unavailable" );
            return;
        }

        if ( rejectIfAccountExists( db, requested.userName(), resp ) ) return;

        // An absent/blank name gets the "Member N" placeholder; a supplied one is validated below.
        final ScimUserMapper.CreateFields f = ScimUserFields.withProvisionedName( engine, db, requested.userName(), requested );
        final java.util.Optional< ProfileNameRules.NameViolation > createNameViolation =
                ScimUserFields.createNameViolation( engine, db, f.userName(), null, f );
        if ( createNameViolation.isPresent() ) {
            ScimUserFields.sendNameViolation( resp, createNameViolation.get() );
            return;
        }

        createAccount( req, resp, db, f );
    }

    /**
     * SSO fail-closed duplicate check for create: any existing account with this login is a 409
     * {@code uniqueness}. The message differs so the IdP can tell a local, non-SSO-linked account
     * (which SCIM must never claim) from an already-provisioned SSO user (caller should PUT/PATCH).
     *
     * @return true if a response was sent and the create must stop
     */
    private boolean rejectIfAccountExists( final UserDatabase db, final String userName,
                                           final HttpServletResponse resp ) throws IOException {
        try {
            final UserProfile existing = db.findByLoginName( userName );
            final Object linked = existing.getAttributes() == null ? null
                    : existing.getAttributes().get( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
            if ( linked == null ) {
                sendError( resp, 409, "uniqueness",
                        "A local account with userName '" + userName
                                + "' already exists and is not SSO-linked; SCIM cannot claim it." );
            } else {
                sendError( resp, 409, "uniqueness", "User '" + userName + "' already exists." );
            }
            return true;
        } catch ( final NoSuchPrincipalException ignored ) {
            LOG.debug( "No existing account for '{}'; proceeding to create it: {}", userName, ignored.getMessage() );
            // Expected -- no existing account; proceed to create
            return false;
        }
    }

    /**
     * Persists the new profile and answers 201, mapping store failures to the SCIM errors the IdP
     * expects. The store's own messages can carry SQL detail, so they are logged, never echoed.
     */
    private void createAccount( final HttpServletRequest req, final HttpServletResponse resp,
                                final UserDatabase db, final ScimUserMapper.CreateFields f )
            throws IOException {
        try {
            final UserProfile p = db.newProfile();
            p.setLoginName( f.userName() );
            // Stamp sso.subject BEFORE save so the identity link is atomic with creation
            ScimUserFields.applyCommonCreateFields( p, f );
            ScimUserFields.keepWikiNameUnique( engine, db, f.userName(), p, null,
                    ScimUserFields.proposedWiki( f.fullName(), f.displayName() ) );
            // If no password supplied, generate a random one so the account exists but
            // authenticates only via SSO (the random token is never revealed)
            final String password = ( f.password() != null && !f.password().isBlank() )
                    ? f.password() : UUID.randomUUID().toString();
            p.setPassword( password );
            db.save( p );
            ProfileChangeNotifier.profileSaved( engine, f.userName() );

            // Reload to get server-assigned uid
            final UserProfile saved = db.findByLoginName( f.userName() );

            // If active==false, immediately deactivate
            if ( Boolean.FALSE.equals( f.active() ) ) {
                try {
                    lifecycle( db ).deactivate( f.userName(), SCIM_ACTOR, SCIM_ACTOR );
                } catch ( final WikiSecurityException e ) {
                    LOG.warn( "SCIM create: failed to deactivate newly-created user={}: {}",
                            f.userName(), e.getMessage(), e );
                }
            }

            auditRecord( "scim.user.create", f.userName() );

            final String usersBaseUrl = usersBaseUrl( req );
            resp.setStatus( 201 );
            resp.setHeader( "Location", usersBaseUrl + "/" + saved.getUid() );
            sendScim( resp, ScimUserMapper.toScim( saved, usersBaseUrl ) );

        } catch ( final ProfileConflictException e ) {
            LOG.warn( "SCIM create user={} conflicts with an existing account", f.userName(), e );
            sendError( resp, 409, "uniqueness", ProfileConflictException.MESSAGE );
        } catch ( final DeletedLoginException e ) {
            LOG.warn( "SCIM create user={} refused: the login belonged to a deleted account", f.userName() );
            sendError( resp, 409, "uniqueness", DeletedLoginException.MESSAGE );
        } catch ( final WikiSecurityException e ) {
            // The store's message can carry SQL detail; log it, never echo it.
            LOG.warn( "SCIM create user={} failed: {}", f.userName(), e.getMessage(), e );
            sendError( resp, 409, "uniqueness", "Failed to create user" );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM create user={} unexpected error: {}", f.userName(), e.getMessage(), e );
            sendError( resp, 500, null, "Internal error creating user" );
        }
    }

    @Override
    protected void handleGet( final String id, final HttpServletRequest req,
                              final HttpServletResponse resp ) throws IOException {
        final UserDatabase db = getUserDatabase();
        if ( db == null ) { sendError( resp, 503, null, "user database unavailable" ); return; }
        try {
            final UserProfile p = db.findByUid( id );
            sendScim( resp, ScimUserMapper.toScim( p, usersBaseUrl( req ) ) );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "User not found: " + id );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM GET user uid={} error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error retrieving user" );
        }
    }

    @Override
    protected void handleList( final HttpServletRequest req, final HttpServletResponse resp )
            throws IOException {
        final UserDatabase db = getUserDatabase();
        if ( db == null ) { sendError( resp, 503, null, "user database unavailable" ); return; }

        final String filter = req.getParameter( "filter" );
        final int startIndex = parseIntParam( req, "startIndex", 1 );
        final int count = parseIntParam( req, "count", 100 );
        final String usersBaseUrl = usersBaseUrl( req );

        try {
            final List<UserProfile> matched;
            if ( filter != null && !filter.isBlank() ) {
                // May throw UnsupportedFilterException → 400
                final var eq = ScimFilterParser.parse( filter );
                if ( eq.isEmpty() ) {
                    // blank filter — list all
                    matched = listAll( db );
                } else {
                    final ScimFilterParser.Eq eq0 = eq.get();
                    if ( "userName".equals( eq0.attribute() ) ) {
                        List<UserProfile> byName;
                        try {
                            byName = List.of( db.findByLoginName( eq0.value() ) );
                        } catch ( final NoSuchPrincipalException e ) {
                            byName = List.of();
                        }
                        matched = byName;
                    } else if ( "externalId".equals( eq0.attribute() ) ) {
                        matched = findByExternalId( db, eq0.value() );
                    } else {
                        sendError( resp, 400, "invalidFilter",
                                "Filtering on '" + eq0.attribute() + "' is not supported" );
                        return;
                    }
                }
            } else {
                matched = listAll( db );
            }

            final JsonObject listResp = ScimIo.buildListResponse( matched, startIndex, count,
                    p -> ScimUserMapper.toScim( p, usersBaseUrl ) );
            sendScim( resp, listResp );

        } catch ( final ScimFilterParser.UnsupportedFilterException e ) {
            sendError( resp, 400, "invalidFilter", e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM list users error: {}", e.getMessage(), e );
            sendError( resp, 500, null, "Internal error listing users" );
        }
    }

    @Override
    protected void handleReplace( final String id, final HttpServletRequest req,
                                  final HttpServletResponse resp ) throws IOException {
        final ReplacePatchContext ctx = loadReplacePatchContext( id, req, resp );
        if ( ctx == null ) return;
        final UserDatabase db = ctx.db();
        UserProfile p = ctx.profile();

        final ScimUserMapper.CreateFields f = ScimUserMapper.readCreate( ctx.body() );
        final java.util.Optional< ProfileNameRules.NameViolation > replaceNameViolation =
                ScimUserFields.createNameViolation( engine, db, p.getLoginName(), p, f );
        if ( replaceNameViolation.isPresent() ) {
            ScimUserFields.sendNameViolation( resp, replaceNameViolation.get() );
            return;
        }
        try {
            final boolean wasActive = !p.isLocked();
            final String previousWiki = p.getWikiName();
            ScimUserFields.applyCommonCreateFields( p, f );
            ScimUserFields.keepWikiNameUnique( engine, db, p.getLoginName(), p, previousWiki,
                    ScimUserFields.proposedWiki( f.fullName(), f.displayName() ) );
            if ( f.password() != null && !f.password().isBlank() ) {
                p.setPassword( f.password() );
            }

            // Handle active transition via lifecycle service
            if ( f.active() != null ) {
                final boolean nowActive = f.active();
                if ( wasActive && !nowActive ) {
                    lifecycle( db ).deactivate( p.getLoginName(), SCIM_ACTOR, SCIM_ACTOR );
                } else if ( !wasActive && nowActive ) {
                    lifecycle( db ).reactivate( p.getLoginName(), SCIM_ACTOR, SCIM_ACTOR );
                } else {
                    db.save( p );
                }
            } else {
                db.save( p );
            }
            ProfileChangeNotifier.profileSaved( engine, p.getLoginName() );

            // Reload after potential lifecycle ops
            p = db.findByUid( id );
            auditRecord( "scim.user.update", p.getLoginName() );
            sendScim( resp, ScimUserMapper.toScim( p, usersBaseUrl( req ) ) );

        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "User not found after update: " + id );
        } catch ( final ProfileConflictException e ) {
            LOG.warn( "SCIM PUT user uid={} conflicts with an existing account", id, e );
            sendError( resp, 409, "uniqueness", ProfileConflictException.MESSAGE );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "SCIM PUT user uid={} security error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to update user" );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM PUT user uid={} error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error updating user" );
        }
    }

    @Override
    protected void handlePatch( final String id, final HttpServletRequest req,
                                final HttpServletResponse resp ) throws IOException {
        final ReplacePatchContext ctx = loadReplacePatchContext( id, req, resp );
        if ( ctx == null ) return;
        final UserDatabase db = ctx.db();
        UserProfile p = ctx.profile();

        try {
            final ScimPatchApplier.Result patch = ScimPatchApplier.apply( ctx.body() );

            // Validate names before any change, so a refused PATCH leaves the account untouched
            // (including its active state).
            final java.util.Optional< ProfileNameRules.NameViolation > patchNameViolation =
                    ScimUserFields.patchNameViolation( engine, db, p, patch.attributes() );
            if ( patchNameViolation.isPresent() ) {
                ScimUserFields.sendNameViolation( resp, patchNameViolation.get() );
                return;
            }

            // Apply active change via lifecycle
            if ( patch.activeChange() != null ) {
                if ( patch.activeChange() ) {
                    lifecycle( db ).reactivate( p.getLoginName(), SCIM_ACTOR, SCIM_ACTOR );
                } else {
                    lifecycle( db ).deactivate( p.getLoginName(), SCIM_ACTOR, SCIM_ACTOR );
                }
                // Reload profile after lifecycle op
                p = db.findByUid( id );
            }

            // Apply other simple attributes
            final String previousWiki = p.getWikiName();
            final boolean dirty = ScimUserFields.applyPatchAttributes( p, patch.attributes() );
            ScimUserFields.keepWikiNameUnique( engine, db, p.getLoginName(), p, previousWiki,
                    ScimUserFields.proposedWiki( patch.attributes() ) );
            if ( dirty ) {
                db.save( p );
                ProfileChangeNotifier.profileSaved( engine, p.getLoginName() );
                p = db.findByUid( id );
            }

            auditRecord( "scim.user.update", p.getLoginName() );
            sendScim( resp, ScimUserMapper.toScim( p, usersBaseUrl( req ) ) );

        } catch ( final ScimPatchApplier.UnsupportedPatchException e ) {
            sendError( resp, 400, e.scimType(), e.getMessage() );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "User not found after patch: " + id );
        } catch ( final ProfileConflictException e ) {
            LOG.warn( "SCIM PATCH user uid={} conflicts with an existing account", id, e );
            sendError( resp, 409, "uniqueness", ProfileConflictException.MESSAGE );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "SCIM PATCH user uid={} security error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to patch user" );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM PATCH user uid={} error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error patching user" );
        }
    }

    @Override
    protected void handleDelete( final String id, final HttpServletResponse resp )
            throws IOException {
        final UserDatabase db = getUserDatabase();
        if ( db == null ) { sendError( resp, 503, null, "user database unavailable" ); return; }

        final UserProfile p;
        try {
            p = db.findByUid( id );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "User not found: " + id );
            return;
        }

        try {
            lifecycle( db ).deactivate( p.getLoginName(), SCIM_ACTOR, "scim/delete" );
            resp.setStatus( 204 );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "User not found: " + id );
        } catch ( final WikiSecurityException e ) {
            LOG.warn( "SCIM DELETE user uid={} security error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Failed to deactivate user: " + e.getMessage() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM DELETE user uid={} error: {}", id, e.getMessage(), e );
            sendError( resp, 500, null, "Internal error deactivating user" );
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Loads the {@link UserDatabase}, resolves {@code id} to its {@link UserProfile}, and parses the
     * request body — the common PUT/PATCH preamble. Returns {@code null} once it has already written
     * the appropriate error response (503 database unavailable, 404 unresolved id, or a
     * {@code parseBody}-written 400 on malformed JSON); callers must check for {@code null} and return.
     */
    private ReplacePatchContext loadReplacePatchContext( final String id, final HttpServletRequest req,
                                                          final HttpServletResponse resp ) throws IOException {
        final UserDatabase db = getUserDatabase();
        if ( db == null ) { sendError( resp, 503, null, "user database unavailable" ); return null; }

        final UserProfile p;
        try {
            p = db.findByUid( id );
        } catch ( final NoSuchPrincipalException e ) {
            sendError( resp, 404, null, "User not found: " + id );
            return null;
        }

        final JsonObject body = parseBody( req, resp );
        if ( body == null ) return null;

        return new ReplacePatchContext( db, p, body );
    }

    private record ReplacePatchContext( UserDatabase db, UserProfile profile, JsonObject body ) {}

    /** Derives the Users collection URL, e.g. {@code https://host/scim/v2/Users}. */
    private static String usersBaseUrl( final HttpServletRequest req ) {
        final String url = req.getRequestURL().toString();
        final int idx = url.indexOf( "/Users" );
        return idx >= 0 ? url.substring( 0, idx + "/Users".length() ) : url;
    }

    private UserDatabase getUserDatabase() {
        if ( engine == null ) return null;
        try {
            if ( engine instanceof WikiEngine we ) {
                return we.getManager( UserManager.class ).getUserDatabase();
            }
            LOG.warn( "ScimUserResource: engine is not a WikiEngine; cannot obtain UserDatabase" );
            return null;
        } catch ( final Exception e ) {
            LOG.warn( "ScimUserResource: could not obtain UserDatabase: {}", e.getMessage(), e );
            return null;
        }
    }

    private AuditService getAuditService() {
        return ( engine instanceof WikiEngine we ) ? we.getAuditService() : null;
    }

    private UserLifecycleService lifecycle( final UserDatabase db ) {
        // UserLifecycleService guards audit calls in try/catch with LOG.warn — safe to pass null
        return new UserLifecycleService( db, getAuditService() );
    }

    private void auditRecord( final String eventType, final String login ) {
        final AuditService audit = getAuditService();
        if ( audit == null ) return;
        try {
            audit.record( AuditEntry.builder()
                    .eventTime( Instant.now() )
                    .category( AuditCategory.ADMIN )
                    .eventType( eventType )
                    .outcome( AuditOutcome.SUCCESS )
                    .actorPrincipal( SCIM_ACTOR )
                    .actorType( "system" )
                    .targetType( "user" )
                    .targetId( login )
                    .targetLabel( login )
                    .build() );
        } catch ( final Exception e ) {
            LOG.warn( "SCIM audit record failed for event={} user={}: {}", eventType, login, e.getMessage(), e );
        }
    }

    private List<UserProfile> listAll( final UserDatabase db ) throws WikiSecurityException {
        final Principal[] wikiNames = db.getWikiNames();
        final List<UserProfile> profiles = new ArrayList<>( wikiNames.length );
        for ( final Principal p : wikiNames ) {
            try {
                profiles.add( db.findByWikiName( p.getName() ) );
            } catch ( final NoSuchPrincipalException e ) {
                LOG.warn( "ScimUserResource: could not load profile for wikiName={}: {}",
                        p.getName(), e.getMessage() );
            }
        }
        return profiles;
    }

    private List<UserProfile> findByExternalId( final UserDatabase db, final String externalId )
            throws WikiSecurityException {
        final List<UserProfile> all = listAll( db );
        final List<UserProfile> matched = new ArrayList<>();
        for ( final UserProfile p : all ) {
            final Object linked = p.getAttributes() == null ? null
                    : p.getAttributes().get( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
            if ( externalId.equals( linked ) ) {
                matched.add( p );
            }
        }
        return matched;
    }

}
