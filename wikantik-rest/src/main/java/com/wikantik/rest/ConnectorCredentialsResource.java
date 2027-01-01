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

import com.wikantik.api.connectors.CredentialStore;
import com.wikantik.api.core.Engine;
import com.wikantik.derived.ConnectorConfigService;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Admin endpoint for injecting, listing, and deleting connector secrets held by the
 * encrypted-at-rest {@link CredentialStore} (the {@code wikantik-connectors} credential
 * layer, P2 of the connector-credential-encryption design).
 *
 * <ul>
 *   <li>{@code GET    /admin/connector-credentials/{id}} — lists the secret <em>names</em>
 *       stored for connector {@code id}. Never returns secret values.</li>
 *   <li>{@code POST   /admin/connector-credentials/{id}/{name}} — stores a secret. The raw
 *       request body is the secret value; the response echoes only {@code connectorId} and
 *       {@code name} — never the secret itself.</li>
 *   <li>{@code DELETE /admin/connector-credentials/{id}/{name}} — deletes a stored secret.</li>
 * </ul>
 *
 * <p>All endpoints are protected by {@code AdminAuthFilter} (the {@code /admin/*} filter
 * mapping). When the {@link CredentialStore} manager is not registered, or is registered but
 * disabled (no master key configured), every endpoint responds {@code 503 Service Unavailable}.
 * A malformed or unmatched path responds {@code 404}.
 *
 * <p><strong>Secret hygiene:</strong> secret values are never written to a response body, never
 * logged, and never included in an exception message constructed here.
 */
@RestController
@RequestMapping( "/admin/connector-credentials/**" )
public class ConnectorCredentialsResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( ConnectorCredentialsResource.class );

    /** Maximum accepted secret length, in characters. */
    private static final int MAX_SECRET_LENGTH = 8192;

    public ConnectorCredentialsResource( final Engine engine ) {
        super( engine );
    }

    // -------------------------------------------------------------------------
    // GET  /admin/connector-credentials/{id}
    // -------------------------------------------------------------------------

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final CredentialStore store = resolveStore();
        if ( store == null || !store.enabled() ) {
            sendServiceUnavailable( response );
            return;
        }

        final String path = extractPathParam( request );
        if ( path == null || path.isEmpty() ) {
            sendNotFound( response, "Connector id is required" );
            return;
        }

        final String[] segments = path.split( "/" );
        if ( segments.length != 1 ) {
            sendNotFound( response, "Unknown connector-credentials endpoint: " + path );
            return;
        }

        final List< String > names = store.list( segments[ 0 ] );
        response.setStatus( HttpServletResponse.SC_OK );
        sendJson( response, names );
    }

    // -------------------------------------------------------------------------
    // POST /admin/connector-credentials/{id}/{name}
    // -------------------------------------------------------------------------

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final CredentialTarget target = resolveCredentialTarget( request, response );
        if ( target == null ) {
            return;
        }
        final CredentialStore store = target.store();
        final String connectorId = target.connectorId();
        final String name = target.name();

        final String rawSecret = readSecret( request );
        if ( rawSecret == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                "Secret exceeds maximum length of " + MAX_SECRET_LENGTH + " characters" );
            return;
        }
        // Strip surrounding whitespace (e.g. a trailing newline from a heredoc or editor) before
        // the blank check and storage — API keys/PATs/OAuth tokens never legitimately contain
        // leading/trailing whitespace, so a stray newline would otherwise be silently persisted
        // as part of the secret and break a future connector's auth.
        final String secret = rawSecret.strip();
        if ( secret.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Secret must not be blank" );
            return;
        }

        store.put( connectorId, name, secret );
        LOG.info( "ConnectorCredentialsResource: secret '{}' stored for connector '{}'", name, connectorId );
        recordAudit( "connector.credential.set", currentLogin( request ), connectorId, name );
        rebuildBestEffort();
        response.setStatus( HttpServletResponse.SC_CREATED );
        sendJson( response, Map.of( "connectorId", connectorId, "name", name ) );
    }

    // -------------------------------------------------------------------------
    // DELETE /admin/connector-credentials/{id}/{name}
    // -------------------------------------------------------------------------

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final CredentialTarget target = resolveCredentialTarget( request, response );
        if ( target == null ) {
            return;
        }
        final CredentialStore store = target.store();
        final String connectorId = target.connectorId();
        final String name = target.name();

        store.delete( connectorId, name );
        LOG.info( "ConnectorCredentialsResource: secret '{}' deleted for connector '{}'", name, connectorId );
        recordAudit( "connector.credential.delete", currentLogin( request ), connectorId, name );
        rebuildBestEffort();
        response.setStatus( HttpServletResponse.SC_NO_CONTENT );
    }

    // -------------------------------------------------------------------------
    // Shared POST/DELETE path resolution
    // -------------------------------------------------------------------------

    /** Bundles the resolved {@link CredentialStore} together with the {@code {id}/{name}}
     *  path segments shared by {@link #doPost} and {@link #doDelete}. */
    private record CredentialTarget( CredentialStore store, String connectorId, String name ) {}

    /**
     * Resolves the {@link CredentialStore} and validates the two-segment
     * {@code {connectorId}/{name}} path shared by {@link #doPost} and {@link #doDelete}.
     * Writes the appropriate error response itself (503 when the store is unavailable, 404
     * for a malformed path) and returns {@code null} on either failure; callers must return
     * immediately in that case.
     */
    private CredentialTarget resolveCredentialTarget( final HttpServletRequest request,
                                                        final HttpServletResponse response ) throws IOException {
        final CredentialStore store = resolveStore();
        if ( store == null || !store.enabled() ) {
            sendServiceUnavailable( response );
            return null;
        }

        final String path = extractPathParam( request );
        final String[] segments = path == null || path.isEmpty() ? new String[ 0 ] : path.split( "/" );
        if ( segments.length != 2 ) {
            sendNotFound( response, "Unknown connector-credentials endpoint: " + path );
            return null;
        }

        return new CredentialTarget( store, segments[ 0 ], segments[ 1 ] );
    }

    // -------------------------------------------------------------------------
    // Body reading
    // -------------------------------------------------------------------------

    /**
     * Reads the raw request body (the secret value) up to {@link #MAX_SECRET_LENGTH} + 1
     * characters. Returns {@code null} when the body exceeds {@link #MAX_SECRET_LENGTH},
     * signalling the caller to reject with a 400 — the partial content is never surfaced
     * in a log line or exception message.
     */
    private String readSecret( final HttpServletRequest request ) throws IOException {
        final StringBuilder sb = new StringBuilder();
        try ( BufferedReader reader = request.getReader() ) {
            final char[] buf = new char[ 1024 ];
            int n;
            while ( ( n = reader.read( buf ) ) != -1 ) {
                sb.append( buf, 0, n );
                if ( sb.length() > MAX_SECRET_LENGTH ) {
                    return null;
                }
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Store resolution — overridable for tests
    // -------------------------------------------------------------------------

    /**
     * Resolves the {@link CredentialStore} manager from the live engine. {@code getManager} is
     * declared on {@link com.wikantik.WikiEngine}, not the {@code Engine} interface returned by
     * {@link #getEngine()}, so this mirrors the resolution pattern used by
     * {@code ConnectorAdminResource.resolveRuntime}. Returns {@code null} when the engine is not
     * a {@code WikiEngine} or the manager is not registered. Protected so tests can inject a stub
     * without engine infrastructure.
     */
    protected CredentialStore resolveStore() {
        return getEngine() instanceof com.wikantik.WikiEngine we ? we.getManager( CredentialStore.class ) : null;
    }

    /**
     * Resolves the {@link ConnectorConfigService} manager. {@code null} when the engine is not a
     * {@code WikiEngine} or the manager is not registered — the post-mutation rebuild is then a
     * no-op. Protected so tests can inject a stub.
     */
    protected ConnectorConfigService resolveConfigService() {
        return getEngine() instanceof com.wikantik.WikiEngine we ? we.getManager( ConnectorConfigService.class ) : null;
    }

    /** Best-effort hot-rebuild of the live connector registry after a credential change (e.g. a
     *  rotated gdrive client_secret or github token) so the new secret reaches the running
     *  connector immediately. Never fails the mutation response — a broken rebuild is logged and
     *  swallowed here. */
    private void rebuildBestEffort() {
        try {
            final ConnectorConfigService configService = resolveConfigService();
            if ( configService != null ) {
                configService.rebuild();
            }
        } catch ( final Exception e ) {
            LOG.warn( "ConnectorCredentialsResource: post-mutation connector rebuild failed: {}", e.getMessage(), e );
        }
    }

    private void sendServiceUnavailable( final HttpServletResponse response ) throws IOException {
        sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
            "Credential store is not available (no master key configured or not yet wired)" );
    }

    /** Records a {@code category=ADMIN} audit entry through {@link RestAuditSupport}, which never lets
     *  a broken audit backend fail the request (the mutation has already succeeded by now).
     *  {@code targetLabel} is the credential NAME — never its value. */
    private void recordAudit( final String eventType, final String actorLogin, final String connectorId,
                               final String targetLabel ) {
        RestAuditSupport.recordConnectorAudit( getEngine(), eventType, actorLogin, connectorId, targetLabel );
    }

    private String currentLogin( final HttpServletRequest request ) {
        return RestAuditSupport.currentLogin( getEngine(), request );
    }
}
