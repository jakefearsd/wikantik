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
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.attestation.AttestationAdmin;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.AttestationWiring;
import com.wikantik.attestation.AttestationWrites;
import com.wikantik.attestation.PageAttestation;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.rest.PinsRequests.Refused;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.security.Principal;
import java.util.List;

/**
 * The administrators' view of the design approval records (wiki page {@code SimpleAgilityDesignApprovalApi},
 * DPA-40 to DPA-43). All requests are pre-authorized by {@link AdminAuthFilter}.
 *
 * <ul>
 *   <li>{@code GET /admin/attestations?page=&kind=&product=&orphaned=&textStatus=&limit=&offset=} — every record</li>
 *   <li>{@code POST /admin/attestations/release} — withdraw every live record of a page</li>
 *   <li>{@code DELETE /admin/attestations?canonicalId=&note=} — delete the records of a page that is gone</li>
 * </ul>
 */
@RestController
@RequestMapping( { "/admin/attestations/**", "/admin/attestations" } )
public class AdminAttestationsResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminAttestationsResource.class );

    private static final String RELEASE_PATH = "/release";

    public AdminAttestationsResource( final Engine engine ) {
        super( engine );
    }

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    /** One call's work, which writes the answer. */
    @FunctionalInterface
    private interface Call {
        void answer( AttestationStore store ) throws Refused, IOException;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        serve( req, resp, null, store -> list( req, resp, store ) );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        serve( req, resp, RELEASE_PATH, store -> release( req, resp, store ) );
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        serve( req, resp, null, store -> delete( req, resp, store ) );
    }

    /** Runs {@code call} when the feature is on and the request's path is {@code path} (null: the collection). */
    private void serve( final HttpServletRequest req, final HttpServletResponse resp, final String path,
                        final Call call ) throws IOException {
        if ( !AttestationWiring.isOn( getEngine().getWikiProperties(), getSubsystems().page().pages() ) ) {
            sendNotFound( resp, "Attestations are switched off" );
            return;
        }
        final String asked = req.getPathInfo() == null || "/".equals( req.getPathInfo() ) ? null : req.getPathInfo();
        if ( path == null ? asked != null : !path.equals( asked ) ) {
            sendNotFound( resp, "No such resource" );
            return;
        }
        final AttestationStore store = getEngine() instanceof WikiEngine we ? we.getManager( AttestationStore.class ) : null;
        if ( store == null ) {
            sendError( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Attestations are not available" );
            return;
        }
        resp.setHeader( "Cache-Control", "private, no-store" );
        try {
            call.answer( store );
        } catch ( final Refused refused ) {
            sendError( resp, refused.status, refused.getMessage(), refused.reason );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Attestation administration {} failed: {}", req.getMethod(), e.getMessage(), e );
            sendError( resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "The call failed" );
        }
    }

    private AttestationAdmin admin( final AttestationStore store ) {
        return new AttestationAdmin( store, getSubsystems().page().pages(), getSubsystems().page().pageLifecycle() );
    }

    // ---- list (DPA-40)

    private void list( final HttpServletRequest req, final HttpServletResponse resp, final AttestationStore store )
            throws Refused, IOException {
        final AttestationAdmin.Query query = AdminAttestationRequests.query( req );
        RestJson.sendJsonKeepingNulls( resp, AdminAttestationJson.list( admin( store ).list( query ), query ) );
    }

    // ---- release (DPA-41)

    private void release( final HttpServletRequest req, final HttpServletResponse resp, final AttestationStore store )
            throws Refused, IOException {
        final JsonObject body = PinsRequests.body( req );
        final String canonicalId = AdminAttestationRequests.canonicalId( RestJson.isMalformedString( body, "canonicalId" )
                ? null : RestJson.getJsonString( body, "canonicalId" ) );
        final String note = AdminAttestationRequests.releaseNote( body );
        final String login = login( req );
        final List< PageAttestation > written = new AttestationWrites( store, getSubsystems().page().pages(),
                getSubsystems().page().pageLifecycle() ).release( canonicalId,
                getSubsystems().auth().publicIdentity().displayName( login ), login, note );
        written.forEach( AttestationEvents::recorded );
        final String name = written.isEmpty() ? null : written.get( 0 ).content().slug();
        final JsonObject detail = new JsonObject();
        detail.addProperty( "note", note );
        detail.addProperty( "released", written.size() );
        audit( "attestation.release", login, canonicalId, name, detail );
        final JsonObject json = new JsonObject();
        json.addProperty( "canonicalId", canonicalId );
        json.addProperty( "released", written.size() );
        RestJson.sendJsonKeepingNulls( resp, json );
    }

    // ---- delete (DPA-42)

    private void delete( final HttpServletRequest req, final HttpServletResponse resp, final AttestationStore store )
            throws Refused, IOException {
        final String canonicalId = AdminAttestationRequests.canonicalId( req.getParameter( "canonicalId" ) );
        final String note = AdminAttestationRequests.deleteNote( req.getParameter( "note" ) );
        final String login = login( req );
        final AttestationAdmin.Deletion deletion = admin( store ).deleteRecordsOfGonePage( canonicalId );
        if ( deletion.pageExists() ) {
            throw new Refused( HttpServletResponse.SC_CONFLICT, "page_exists",
                    "The page exists: release it, its records are kept" );
        }
        final JsonObject detail = new JsonObject();
        detail.addProperty( "note", note );
        detail.addProperty( "deleted", deletion.deleted() );
        audit( "attestation.delete", login, canonicalId, deletion.pageName(), detail );
        final JsonObject json = new JsonObject();
        json.addProperty( "canonicalId", canonicalId );
        json.addProperty( "deleted", deletion.deleted() );
        RestJson.sendJsonKeepingNulls( resp, json );
    }

    /** The administrator's login; a record and an audit entry both need one. */
    private String login( final HttpServletRequest req ) throws Refused {
        // The wiki session's login, not the container's: a person signed in through the wiki has no container
        // principal on an admin request, so request.getUserPrincipal() is null for exactly the caller meant here.
        final Session session = Wiki.session().find( getEngine(), req );
        final Principal principal = session.isAuthenticated() ? session.getLoginPrincipal() : null;
        final String login = principal == null ? null : principal.getName();
        if ( login == null || login.isBlank() ) {
            throw new Refused( HttpServletResponse.SC_FORBIDDEN, null, "Sign in as an administrator" );
        }
        return login;
    }

    private void audit( final String eventType, final String login, final String canonicalId, final String name,
                        final JsonObject detail ) {
        RestAuditSupport.recordAdminAudit( getEngine(), eventType, login, "page", canonicalId, name,
                AuditOutcome.SUCCESS, detail.toString() );
    }
}
