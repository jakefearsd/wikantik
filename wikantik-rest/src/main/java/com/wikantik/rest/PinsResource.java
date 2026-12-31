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
import com.wikantik.WikiSession;
import com.wikantik.api.core.Engine;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.PinReads;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.permissions.PermissionFilter;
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
import java.util.List;

/**
 * The read calls of the design approval API (wiki page {@code SimpleAgilityDesignApprovalApi}):
 *
 * <ul>
 *   <li>{@code GET /api/pins/pages/{canonicalId}} and {@code GET /api/pins/pages?slug=} — describe a page</li>
 *   <li>{@code POST /api/pins/check} — check up to 500 pins</li>
 *   <li>{@code GET /api/pins/changes?since=&limit=} — the pages changed after a cursor</li>
 * </ul>
 *
 * <p>{@link PinsApiKeyFilter} admits only keys holding {@code attest}; a request that did not pass it is refused here
 * too. No answer holds page body text, and no error message holds anything the request or a page said (DPA-05).</p>
 */
@RestController
@RequestMapping( "/api/pins/**" )
public class PinsResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( PinsResource.class );

    public PinsResource( final Engine engine ) {
        super( engine );
    }

    /** One call's work, giving the JSON to send. */
    @FunctionalInterface
    private interface Call {
        JsonObject answer( PinReads reads ) throws Refused, IOException;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final String path = req.getPathInfo() == null ? "" : req.getPathInfo();
        if ( "/changes".equals( path ) ) {
            serve( req, resp, reads -> changes( req, reads ) );
        } else if ( "/pages".equals( path ) ) {
            serve( req, resp, reads -> bySlug( req, reads ) );
        } else if ( path.startsWith( "/pages/" ) && path.indexOf( '/', "/pages/".length() ) < 0 ) {
            serve( req, resp, reads -> byId( req, reads, path.substring( "/pages/".length() ) ) );
        } else {
            sendNotFound( resp, "Not found" );
        }
    }

    @PostMapping
    protected void doPost( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        if ( "/check".equals( req.getPathInfo() ) ) {
            serve( req, resp, reads -> check( req, reads ) );
        } else {
            sendNotFound( resp, "Not found" );
        }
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
        // The answer may describe a private page: no shared cache may keep it.
        resp.setHeader( "Cache-Control", "private, no-store" );
        try {
            RestJson.sendJsonKeepingNulls( resp,
                    call.answer( new PinReads( store, getSubsystems().page().pages() ) ) );
        } catch ( final Refused refused ) {
            if ( refused.reason == null ) {
                sendError( resp, refused.status, refused.getMessage() );
            } else {
                sendError( resp, refused.status, refused.getMessage(), refused.reason );
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Pin call {} failed: {}", req.getPathInfo(), e.getMessage(), e );
            sendError( resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "The call failed" );
        }
    }

    // ---- describe (DPA-10, DPA-11)

    private JsonObject byId( final HttpServletRequest req, final PinReads reads, final String canonicalId )
            throws Refused {
        return describe( req, reads.describe( PinsRequests.usableId( canonicalId ) ? canonicalId : "" )
                .orElseThrow( Refused::pageMissing ) );
    }

    private JsonObject bySlug( final HttpServletRequest req, final PinReads reads ) throws Refused {
        final String slug = req.getParameter( "slug" );
        if ( slug == null || slug.isBlank() || slug.indexOf( '\0' ) >= 0 ) {
            throw Refused.invalid( "slug" );
        }
        return describe( req, reads.describeSlug( slug ).orElseThrow( Refused::pageMissing ) );
    }

    private JsonObject describe( final HttpServletRequest req, final PinReads.Description page ) {
        final String base = BaseUrlResolver.resolve( getEngine(), req,
                getEngine().getWikiProperties().getProperty( "wikantik.baseURL", "" ) );
        return PinsJson.page( page, base, restricted( page.slug() ) );
    }

    /** Whether a reader who is not signed in cannot view the page: its own rule or a private cluster (DPA-05). */
    private boolean restricted( final String slug ) {
        return !new PermissionFilter( getEngine() )
                .canAccessQuietly( WikiSession.guestSession( getEngine() ), slug, "view" );
    }

    // ---- check (DPA-12)

    private JsonObject check( final HttpServletRequest req, final PinReads reads ) throws Refused, IOException {
        return PinsJson.results( reads.check( PinsRequests.pins( PinsRequests.body( req ) ) ) );
    }

    // ---- changes (DPA-13)

    private JsonObject changes( final HttpServletRequest req, final PinReads reads )
            throws Refused {
        final String since = req.getParameter( "since" );
        final int limit = PinsRequests.limit( req.getParameter( "limit" ) );
        final PinReads.Changes changes;
        if ( since == null ) {
            changes = new PinReads.Changes( List.of(), reads.latest(), false );
        } else {
            final long position = PinsRequests.cursor( since );
            // A position past the newest row is one this wiki never gave out.
            if ( position > reads.latest() ) {
                throw Refused.invalid( "since" );
            }
            changes = reads.changes( position, limit );
        }
        return PinsJson.changes( changes, Long.toString( changes.next() ) );
    }
}
