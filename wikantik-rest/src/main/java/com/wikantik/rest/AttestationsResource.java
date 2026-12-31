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
import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.AttestationWiring;
import com.wikantik.attestation.AttestationWrites;
import com.wikantik.attestation.PageAttestation;
import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.rest.PinsRequests.Refused;
import com.wikantik.util.BaseUrlResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * The write and list calls of the design approval API (wiki page {@code SimpleAgilityDesignApprovalApi}):
 *
 * <ul>
 *   <li>{@code POST /api/attestations} — record {@code approved}, {@code built} or {@code withdrawn} (DPA-14)</li>
 *   <li>{@code GET /api/attestations?canonicalId=&limit=} — a page's records, newest first (DPA-15)</li>
 * </ul>
 *
 * <p>{@link PinsApiKeyFilter} admits only keys holding {@code attest}; a request that did not pass it is refused here
 * too. No answer holds page body text, and no error message holds anything the request or a page said (DPA-05).</p>
 */
@RestController
@RequestMapping( "/api/attestations" )
public class AttestationsResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AttestationsResource.class );

    private static final int DEFAULT_LIMIT = 50;

    public AttestationsResource( final Engine engine ) {
        super( engine );
    }

    /** One call's work, which writes the answer. */
    @FunctionalInterface
    private interface Call {
        void answer( ApiKeyService.Record key, AttestationStore store, AttestationWrites writes )
                throws Refused, IOException;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        serve( req, resp, ( key, store, writes ) -> list( req, resp, store, writes ) );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        serve( req, resp, ( key, store, writes ) -> record( req, resp, key, writes ) );
    }

    private void serve( final HttpServletRequest req, final HttpServletResponse resp, final Call call )
            throws IOException {
        if ( !( req.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) instanceof ApiKeyService.Record key
                && key.scope().matches( ApiKeyService.Scope.ATTEST ) ) ) {
            sendError( resp, HttpServletResponse.SC_UNAUTHORIZED, "Invalid API key" );
            return;
        }
        final AttestationStore store = getEngine() instanceof WikiEngine we ? we.getManager( AttestationStore.class ) : null;
        if ( store == null ) {
            sendError( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Attestations are not available" );
            return;
        }
        resp.setHeader( "Cache-Control", "private, no-store" );
        try {
            call.answer( key, store, new AttestationWrites( store, getSubsystems().page().pages(),
                    getSubsystems().page().pageLifecycle() ) );
        } catch ( final Refused refused ) {
            sendError( resp, refused.status, refused.getMessage(), refused.reason );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Attestation call {} failed: {}", req.getMethod(), e.getMessage(), e );
            sendError( resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "The call failed" );
        }
    }

    // ---- list (DPA-15)

    private void list( final HttpServletRequest req, final HttpServletResponse resp, final AttestationStore store,
                       final AttestationWrites writes ) throws Refused, IOException {
        final String canonicalId = req.getParameter( "canonicalId" );
        if ( canonicalId == null || !PinsRequests.usableId( canonicalId ) ) {
            throw Refused.invalid( "canonicalId" );
        }
        final int limit = PinsRequests.limit( req.getParameter( "limit" ), DEFAULT_LIMIT );
        if ( store.bodies().find( canonicalId ).filter( row -> !row.deleted() ).isEmpty() ) {
            throw Refused.pageMissing();
        }
        final List< PageAttestation > records = store.attestations().listForPage( canonicalId, limit );
        RestJson.sendJsonKeepingNulls( resp, AttestationJson.list( records, writes.stateOf( canonicalId ) ) );
    }

    // ---- record (DPA-14)

    private void record( final HttpServletRequest req, final HttpServletResponse resp, final ApiKeyService.Record key,
                         final AttestationWrites writes ) throws Refused, IOException {
        final AttestationWrites.Request request = AttestationRequests.read( PinsRequests.body( req ),
                getEngine().getWikiProperties().getProperty( AttestationWiring.PROP_SOURCE_URL_PREFIXES, "" ),
                Instant.now() );
        switch ( writes.record( request, key.principalLogin() ) ) {
            case AttestationWrites.Recorded recorded -> {
                audit( key, recorded.attestation() );
                AttestationEvents.recorded( recorded.attestation() );
                RestJson.sendJsonKeepingNulls( resp, HttpServletResponse.SC_CREATED,
                        AttestationJson.record( recorded.attestation(), recorded.state() ) );
            }
            case AttestationWrites.Repeated repeated -> RestJson.sendJsonKeepingNulls( resp,
                    AttestationJson.record( repeated.attestation(), repeated.state() ) );
            case AttestationWrites.Changed changed -> changed( req, resp, changed );
            case AttestationWrites.Conflict conflict -> {
                final JsonObject body = error( HttpServletResponse.SC_CONFLICT, "idempotency_conflict",
                        "The idempotency key was used before with different content" );
                body.addProperty( "id", conflict.earlierId() );
                RestJson.sendJsonKeepingNulls( resp, HttpServletResponse.SC_CONFLICT, body );
            }
            case AttestationWrites.PageMissing missing -> throw Refused.pageMissing();
            case AttestationWrites.NotApproved notApproved -> throw new Refused( HttpServletResponse.SC_CONFLICT,
                    "not_approved", "The page has no approval" );
            case AttestationWrites.NotYours notYours -> throw new Refused( HttpServletResponse.SC_FORBIDDEN,
                    "not_yours", "Another caller wrote that attestation" );
            case AttestationWrites.NothingToWithdraw nothing -> throw Refused.invalid( "withdraws" );
        }
    }

    private void changed( final HttpServletRequest req, final HttpServletResponse resp,
                          final AttestationWrites.Changed changed ) throws IOException {
        final JsonObject body = error( HttpServletResponse.SC_CONFLICT, "changed",
                "The page's body is not the one the hash names" );
        body.addProperty( "currentVersion", changed.currentVersion() );
        body.addProperty( "currentHash", changed.currentHash() );
        if ( changed.approvedVersion() != null ) {
            final String base = BaseUrlResolver.resolve( getEngine(), req,
                    getEngine().getWikiProperties().getProperty( "wikantik.baseURL", "" ) );
            body.addProperty( "diffUrl",
                    PinsJson.diffUrl( base, changed.slug(), changed.approvedVersion(), changed.currentVersion() ) );
        }
        RestJson.sendJsonKeepingNulls( resp, HttpServletResponse.SC_CONFLICT, body );
    }

    /** The wiki's error envelope, for a refusal that carries more than its reason. */
    private static JsonObject error( final int status, final String reason, final String message ) {
        final JsonObject body = new JsonObject();
        body.addProperty( "error", true );
        body.addProperty( "status", status );
        body.addProperty( "message", message );
        body.addProperty( "reason", reason );
        return body;
    }

    /** The write has happened: an audit backend that fails is logged and does not fail the call. */
    private void audit( final ApiKeyService.Record key, final PageAttestation record ) {
        try {
            final AuditService audit = getEngine() instanceof WikiEngine we ? we.getAuditService() : null;
            if ( audit != null ) {
                audit.record( AuditEntry.builder()
                        .eventTime( Instant.now() )
                        .category( AuditCategory.CONTENT )
                        .eventType( "attestation." + record.content().kind().wire() )
                        .outcome( AuditOutcome.SUCCESS )
                        .actorId( Integer.toString( key.id() ) )
                        .actorPrincipal( key.principalLogin() )
                        .actorType( "apikey" )
                        .targetType( "page" )
                        .targetId( record.content().canonicalId().strip() )
                        .targetLabel( record.content().slug() )
                        .build() );
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Failed to record the audit entry of attestation {}: {}", record.id(), e.getMessage(), e );
        }
    }
}
