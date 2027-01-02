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
import com.wikantik.auth.UserManager;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.LegacyScopeUseLog;
import com.wikantik.auth.apikeys.ServiceRules;
import com.wikantik.auth.apikeys.ServiceTokens;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.util.BaseUrlResolver;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin REST resource for managing DB-backed API keys used by the MCP and
 * OpenAPI tool servers. All requests are pre-authorized by {@link AdminAuthFilter}.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code GET  /admin/apikeys} — list keys (hash masked)</li>
 *   <li>{@code POST /admin/apikeys} — generate a new key; response contains
 *       the plaintext once and never again. With a {@code subject} it makes no key but the record of a
 *       program that brings an access token of the identity provider (SA-125), which {@code pageType} may limit to pages
 *       of one type</li>
 *   <li>{@code DELETE /admin/apikeys/{id}} — revoke a key</li>
 * </ul>
 */
@RestController
@RequestMapping( { "/admin/apikeys/**", "/admin/apikeys" } )
public class AdminApiKeysResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminApiKeysResource.class );

    /** The fixed text of a bulk-revoke id that failed with an exception; the cause is logged, never returned. */
    static final String BULK_REVOKE_FAILED = "Could not revoke this key; see the server log.";

    public AdminApiKeysResource( final Engine engine ) {
        super( engine );
    }

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    private ApiKeyService service() {
        return ApiKeyServiceHolder.get( getSubsystems().core().properties().asProperties() );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        // Only the collection is readable; /admin/apikeys/{anything} used to answer with the whole list.
        if ( extractPathParam( request ) != null ) {
            sendNotFound( response, "No such resource" );
            return;
        }
        final ApiKeyService svc = service();
        if ( svc == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "API key service unavailable — no datasource configured" );
            return;
        }
        final List< Map< String, Object > > rows = new ArrayList<>();
        for ( final ApiKeyService.Record r : svc.list() ) {
            rows.add( ApiKeyRows.toJson( r ) );
        }
        sendJson( response, Map.of( "keys", rows ) );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final ApiKeyService svc = service();
        if ( svc == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "API key service unavailable — no datasource configured" );
            return;
        }

        // Dispatch bulk-action sub-path before parsing the body for key generation.
        final String pathInfo = request.getPathInfo();
        if ( "/bulk-action".equals( pathInfo ) ) {
            doBulkAction( request, response, svc );
            return;
        }

        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) return;

        final String principal = getJsonString( body, "principalLogin" );
        final String label = getJsonString( body, "label" );
        final String scopeWire = getJsonString( body, "scope" );

        if ( principal == null || principal.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "principalLogin is required" );
            return;
        }

        if ( !principalExists( principal ) ) {
            // Reject phantom principals at the front door so we never persist a key whose
            // bearer resolves to "nobody". A silent no-match would either authenticate as
            // guest (confusing audit trails) or accidentally match a future loose-matching
            // policy evaluator; forcing an explicit UserDatabase lookup removes both risks.
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Unknown principalLogin '" + principal + "' — no such user in the user database" );
            return;
        }

        final ApiKeyService.Scope scope;
        try {
            scope = ApiKeyService.Scope.fromWire( scopeWire );
        } catch ( final IllegalArgumentException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Invalid scope — must be one of " + ApiKeyService.Scope.validWireNames() );
            return;
        }

        if ( refusesPageType( response, body ) ) {
            return;
        }

        final String createdBy = RestAuditSupport.currentLogin( getEngine(), request );
        if ( body.has( "subject" ) ) {
            final ApiKeyService.ServiceIdentity caller = identity( getJsonString( body, "subject" ) );
            registerService( response, svc, caller, getJsonString( body, "pageType" ), label, principal, scope, createdBy );
            return;
        }
        try {
            final ApiKeyService.Generated generated = svc.generate( principal, label, scope, createdBy );
            LOG.info( "API key generated: id={}, principal={}, scope={}, by={}",
                    generated.record().id(), principal, scope.wire(), createdBy );
            if ( ApiKeyService.Scope.isLegacyWire( scopeWire ) ) {
                LegacyScopeUseLog.mintRequested( "/admin/apikeys", createdBy, request );
            }

            RestAuditSupport.recordApiKeyAudit( getEngine(), "apikey.issue", createdBy,
                generated.record().id(), generated.record().label() );

            final Map< String, Object > payload = new LinkedHashMap<>( ApiKeyRows.toJson( generated.record() ) );
            payload.put( "token", generated.plaintext() );
            BaseUrlResolver.internal( getEngine().getWikiProperties() ).ifPresent( url -> payload.put( "internalBaseUrl", url ) );
            response.setStatus( HttpServletResponse.SC_CREATED );
            sendJson( response, payload );
        } catch ( final IllegalArgumentException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() );
        } catch ( final IllegalStateException e ) {
            LOG.error( "Failed to generate API key: {}", e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Key generation failed" );
        }
    }

    /** Refused, never dropped: what was asked for as limited must not be made without the limit. True when it answered. */
    private boolean refusesPageType( final HttpServletResponse response, final JsonObject body ) throws IOException {
        if ( !body.has( "pageType" ) || body.has( "subject" ) && ServiceRules.isPageType( getJsonString( body, "pageType" ) ) ) {
            return false;
        }
        sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                "pageType limits a calling program (give its subject) to one of " + ServiceRules.pageTypeNames() );
        return true;
    }

    /** Who the program with this subject is here; null while the wiki takes no access tokens. */
    private ApiKeyService.ServiceIdentity identity( final String subject ) {
        return ServiceTokens.from( getSubsystems().core().properties().asProperties() )
                .map( tokens -> new ApiKeyService.ServiceIdentity( tokens.issuer(), StringUtils.trim( subject ) ) ).orElse( null );
    }

    /** The record of a program that brings an access token: no secret is made, so none is answered. */
    @SuppressWarnings( "PMD.ExcessiveParameterList" )
    private void registerService( final HttpServletResponse response, final ApiKeyService svc,
                                  final ApiKeyService.ServiceIdentity caller, final String pageType, final String name,
                                  final String owner, final ApiKeyService.Scope scope, final String createdBy ) throws IOException {
        if ( caller == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Programs cannot bring an access token: "
                    + ServiceTokens.PROP_ISSUER + " and " + ServiceTokens.PROP_KEYS_URI + " are not set, or the log says why they cannot be used" );
            return;
        }
        try {
            final ApiKeyService.Record made = svc.registerService( caller, StringUtils.trim( name ), owner, scope, pageType, createdBy )
                    .orElse( null );
            if ( made == null ) {
                sendError( response, HttpServletResponse.SC_CONFLICT, "This program has an active record already; revoke that one first" );
                return;
            }
            LOG.info( "Calling program registered: id={}, name={}, owner={}, scope={}, pageType={}, by={}",
                    made.id(), made.label(), owner, scope.wire(), pageType, createdBy );
            RestAuditSupport.recordApiKeyAudit( getEngine(), "apikey.issue", createdBy, made.id(), made.label() );
            response.setStatus( HttpServletResponse.SC_CREATED );
            sendJson( response, ApiKeyRows.toJson( made ) );
        } catch ( final IllegalArgumentException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() );
        } catch ( final IllegalStateException e ) {
            LOG.error( "Failed to register a calling program: {}", e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Registering the program failed" );
        }
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final ApiKeyService svc = service();
        if ( svc == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "API key service unavailable — no datasource configured" );
            return;
        }
        final String idStr = extractPathParam( request );
        if ( idStr == null || idStr.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Key id required in path" );
            return;
        }
        final int id;
        try {
            id = Integer.parseInt( idStr );
        } catch ( final NumberFormatException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Key id must be numeric" );
            return;
        }
        final String revokedBy = RestAuditSupport.currentLogin( getEngine(), request );
        final String label = labelOf( svc, id );
        final boolean revoked = svc.revoke( id, revokedBy );
        if ( !revoked ) {
            sendNotFound( response, "Key not found or already revoked: " + id );
            return;
        }
        RestAuditSupport.recordApiKeyAudit( getEngine(), "apikey.revoke", revokedBy, id, label );
        LOG.info( "API key revoked: id={}, by={}", id, revokedBy );
        sendJson( response, Map.of( "success", true, "id", id ) );
    }

    /**
     * Handles {@code POST /admin/apikeys/bulk-action}.
     *
     * <p>Request body: {@code { "action": "revoke", "ids": ["1", "2", ...] }}
     * where each id is the numeric key id as a string or integer.
     *
     * <p>Applies the per-item revoke for every id without aborting on first
     * failure. Returns a standard bulk-result envelope:
     * {@code { "succeeded": [...], "failed": [...], "status": "completed",
     * "message": "N of M keys revoked" }}.
     *
     * <p>Emits one {@code apikey.revoke} audit entry per key actually revoked (the same event the
     * single-key {@code DELETE} and the self-service surface write); keys that were not found,
     * were already revoked, or failed to revoke produce no entry.
     */
    private void doBulkAction( final HttpServletRequest request,
            final HttpServletResponse response, final ApiKeyService svc )
            throws IOException {
        final String actor = RestAuditSupport.currentLogin( getEngine(), request );
        BulkActions.handle( request, response, "apikeys", actor, List.of(
                new BulkActions.Action( "revoke", "keys revoked",
                        ( id, result ) -> revokeOneBulkId( id, svc, actor, result ),
                        "id must be a non-blank string or integer", null ) ), null );
    }

    private void revokeOneBulkId( final String idStr, final ApiKeyService svc,
                                  final String actor, final BulkActionResult result ) {
        final int id;
        try {
            id = Integer.parseInt( idStr );
        } catch ( final NumberFormatException e ) {
            result.fail( idStr, "id must be numeric; got '" + idStr + "'" );
            return;
        }
        try {
            final String label = labelOf( svc, id );
            final boolean revoked = svc.revoke( id, actor );
            if ( revoked ) {
                RestAuditSupport.recordApiKeyAudit( getEngine(), "apikey.revoke", actor, id, label );
                result.succeed( idStr );
            } else {
                result.fail( idStr, "Key not found or already revoked" );
            }
        } catch ( final Exception e ) {
            // The cause stays in the log: an exception message (SQL text above all) never goes into the response.
            LOG.warn( "bulk-revoke: error revoking key id={} actor={}: {}",
                    id, actor, e.getMessage(), e );
            result.fail( idStr, BULK_REVOKE_FAILED );
        }
    }

    /** The key's label for the audit entry (looked up before the revoke), or {@code null} if it has none. */
    private static String labelOf( final ApiKeyService svc, final int id ) {
        return svc.findById( id ).map( ApiKeyService.Record::label ).orElse( null );
    }

    /**
     * Returns {@code true} iff {@code login} resolves to a real account in the user
     * database. A missing {@link UserManager} (fresh deployment with no users table
     * wired yet) counts as "cannot validate, fail closed" so a misconfigured admin
     * panel can't silently mint keys against a non-existent identity.
     *
     * <p>Package-visible so unit tests running without a populated user database can
     * swap in a deterministic predicate, mirroring the override-for-tests pattern
     * used by {@code GetPageTool.canView}.</p>
     */
    boolean principalExists( final String login ) {
        final UserManager userManager = getSubsystems().auth().users();
        if ( userManager == null ) {
            return false;
        }
        final UserDatabase db = userManager.getUserDatabase();
        if ( db == null ) {
            return false;
        }
        try {
            return db.findByLoginName( login ) != null;
        } catch ( final NoSuchPrincipalException e ) {
            // An absent principal is the normal lookup-miss path, not an error.
            LOG.debug( "No user with login '{}': {}", login, e.getMessage() );
            return false;
        }
    }
}
