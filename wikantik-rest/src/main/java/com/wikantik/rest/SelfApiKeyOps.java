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
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.LegacyScopeUseLog;
import com.wikantik.util.BaseUrlResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Mint, rotate and revoke for {@link SelfApiKeysResource}. Invariants: every operation is scoped to the caller's own
 * login (an unknown, foreign or already-revoked key is one indistinguishable 404); a non-admin may only hold the
 * {@link SelfApiKeysResource#SELF_SERVICE_SCOPES} (rotation reissues the same scope, so it is held to the same rule
 * and a refused rotation leaves the old key untouched); the plaintext token appears once, in the 201 body; each
 * success is audited. Logs under {@link SelfApiKeysResource}'s logger name.
 */
final class SelfApiKeyOps {

    private static final Logger LOG = LogManager.getLogger( SelfApiKeysResource.class );

    private final SelfApiKeysResource servlet;

    SelfApiKeyOps( final SelfApiKeysResource servlet ) {
        this.servlet = servlet;
    }

    void rotateKey( final HttpServletRequest request, final HttpServletResponse response,
                            final ApiKeyService svc, final String login, final String idRaw ) throws IOException {
        final Integer id = parseId( idRaw );
        if ( id == null ) {
            servlet.sendNotFound( response, "Not found" );
            return;
        }
        rotate( svc, login, id, servlet.callerIsAdmin( request ), response );
    }

    void revokeKey( final HttpServletResponse response, final ApiKeyService svc, final String login,
                            final String idRaw ) throws IOException {
        final Integer id = parseId( idRaw );
        if ( id == null ) { servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, SelfApiKeysResource.KEY_ID_REQUIRED ); return; }

        // Ownership gate: unknown OR not-owned OR already-revoked all collapse to 404 (no oracle).
        final Optional< ApiKeyService.Record > rec = svc.findById( id );
        if ( rec.filter( r -> isOwnKey( r, login ) ).isEmpty() ) {
            servlet.sendNotFound( response, "Key not found: " + id );
            return;
        }
        if ( !svc.revoke( id, login ) ) {
            servlet.sendNotFound( response, "Key not found or already revoked: " + id );
            return;
        }
        audit( "apikey.revoke", id, rec.get().label(), login );
        LOG.info( "Self API key revoked: id={}, by={}", id, login );
        servlet.sendJson( response, Map.of( "success", true, "id", id ) );
    }

    void generate( final HttpServletRequest request, final ApiKeyService svc,
            final String login, final HttpServletResponse response ) throws IOException {
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;                    // parseJsonBody already sent 400
        final String label = servlet.getJsonString( body, "label" );
        final boolean admin = servlet.callerIsAdmin( request );
        final String scopeWire = servlet.getJsonString( body, "scope" );
        final ApiKeyService.Scope scope;
        try {
            // An omitted scope defaults to the broadest scope this caller may mint.
            scope = ( scopeWire == null || scopeWire.isBlank() )
                    ? ( admin ? ApiKeyService.Scope.ALL : ApiKeyService.Scope.MCP_READ )
                    : ApiKeyService.Scope.fromWire( scopeWire );
        } catch ( final IllegalArgumentException e ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid scope — must be one of " + ApiKeyService.Scope.validWireNames() );
            return;
        }
        if ( !mayMint( admin, scope ) ) {
            refuseScope( response, login, scope );
            return;
        }
        try {
            final ApiKeyService.Generated g = svc.generate( login, label, scope, login );
            if ( ApiKeyService.Scope.isLegacyWire( scopeWire ) ) {
                LegacyScopeUseLog.mintRequested( "/api/self/apikeys", login, request );
            }
            audit( "apikey.issue", g.record().id(), g.record().label(), login );
            LOG.info( "Self API key generated: id={}, by={}, scope={}", g.record().id(), login, scope.wire() );
            respondWithToken( response, g );
        } catch ( final IllegalArgumentException e ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() );
        } catch ( final IllegalStateException e ) {
            LOG.error( "Self API key generation failed for {}: {}", login, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Key generation failed" );
        }
    }

    private void rotate( final ApiKeyService svc, final String login, final int id, final boolean admin,
            final HttpServletResponse response ) throws IOException {
        final Optional< ApiKeyService.Record > rec = svc.findById( id );
        if ( rec.filter( r -> isOwnKey( r, login ) ).isEmpty() ) {
            servlet.sendNotFound( response, "Key not found: " + id );
            return;
        }
        final ApiKeyService.Record old = rec.get();
        // Rotation reissues the same scope, so it is held to the same minting rule as generate;
        // the existing key is left untouched when refused.
        if ( !mayMint( admin, old.scope() ) ) {
            refuseScope( response, login, old.scope() );
            return;
        }
        if ( !svc.revoke( id, login ) ) {
            servlet.sendNotFound( response, "Key not found or already revoked: " + id );
            return;
        }
        try {
            final ApiKeyService.Generated g = svc.generate( login, old.label(), old.scope(), login );
            audit( "apikey.rotate", g.record().id(), g.record().label(), login );
            LOG.info( "Self API key rotated: old={}, new={}, by={}", id, g.record().id(), login );
            respondWithToken( response, g );
        } catch ( final IllegalStateException e ) {
            LOG.error( "Self API key rotate (reissue) failed for {}: {}", login, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Key rotation failed" );
        }
    }

    /**
     * True for a key of this login that still works. Not for the record of a calling program this login answers for
     * (SA-125): that is an administrator's, and rotating it would turn it into a key.
     */
    private static boolean isOwnKey( final ApiKeyService.Record key, final String login ) {
        return login.equals( key.principalLogin() ) && key.isActive() && !key.isService();
    }

    /** True if a caller with the given admin standing may hold a self-minted key of {@code scope}. */
    private static boolean mayMint( final boolean admin, final ApiKeyService.Scope scope ) {
        // A key whose stored scope this build does not know cannot be reissued: it has no scope to reissue.
        // An attest key is issued on the admin screen only, so not even an administrator mints one here.
        return scope != ApiKeyService.Scope.UNKNOWN && scope != ApiKeyService.Scope.ATTEST
                && ( admin || SelfApiKeysResource.SELF_SERVICE_SCOPES.contains( scope ) );
    }

    private void refuseScope( final HttpServletResponse response, final String login,
            final ApiKeyService.Scope scope ) throws IOException {
        LOG.info( "Self API key scope '{}' refused for {}", scope.wire(), login );
        final String why = scope == ApiKeyService.Scope.ATTEST
                ? "' is issued only by an administrator, on /admin/apikeys"
                : "' requires administrator rights — you may create keys with scope "
                        + SelfApiKeysResource.SELF_SERVICE_SCOPE_NAMES;
        servlet.sendError( response, HttpServletResponse.SC_FORBIDDEN, "Scope '" + scope.wire() + why );
    }

    private void respondWithToken( final HttpServletResponse response, final ApiKeyService.Generated g )
            throws IOException {
        final Map< String, Object > payload = new LinkedHashMap<>( selfRow( g.record() ) );
        payload.put( "token", g.plaintext() );
        BaseUrlResolver.internal( servlet.getEngine().getWikiProperties() ).ifPresent( url -> payload.put( "internalBaseUrl", url ) );
        response.setStatus( HttpServletResponse.SC_CREATED );
        servlet.sendJson( response, payload );
    }

    /** Metadata-only row: never the hash, never the plaintext, never the principal (always self). */
    static Map< String, Object > selfRow( final ApiKeyService.Record r ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        m.put( "id", r.id() );
        m.put( "label", r.label() );
        m.put( "scope", r.scope().wire() );
        m.put( "legacyScope", r.legacyScope() );
        m.put( "createdAt", toIso( r.createdAt() ) );
        m.put( "lastUsedAt", toIso( r.lastUsedAt() ) );
        return m;
    }

    private void audit( final String eventType, final int keyId, final String label, final String actor ) {
        RestAuditSupport.recordApiKeyAudit( servlet.getEngine(), eventType, actor, keyId, label );
    }

    /** The whole-number key id in a path segment, or null when it is not one. */
    private static Integer parseId( final String segment ) {
        try {
            return Integer.valueOf( segment );
        } catch ( final NumberFormatException e ) {
            // Client-supplied path; no id means the route does not match.
            LOG.debug( "Path segment '{}' is not an integer id: {}", segment, e.getMessage() );
            return null;
        }
    }

    private static String toIso( final Instant i ) {
        return i != null ? i.toString() : null;
    }
}
