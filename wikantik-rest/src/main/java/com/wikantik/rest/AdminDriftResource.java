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

import com.wikantik.api.citation.CitationStatus;
import com.wikantik.api.core.Engine;
import com.wikantik.citation.CitationRepository;
import com.wikantik.citation.CitationRow;
import com.wikantik.drift.DriftCount;
import com.wikantik.drift.DriftSnapshotRepository;
import com.wikantik.drift.DriftSweepRecord;
import com.wikantik.drift.DriftSweepService;
import com.wikantik.drift.PageViolation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Admin drift dashboard endpoints (AdminAuthFilter gates /admin/*):
 * GET  /admin/drift/summary — latest sweep counts + deltas vs the previous sweep
 * GET  /admin/drift/trend?days=N — sweeps in the window, oldest first
 * GET  /admin/drift/pages?family=F&amp;code=C — live offender list (never persisted)
 * GET  /admin/drift/live-values — pages whose {{wiki:...}} tokens name nothing that resolves (admin only)
 * GET  /admin/drift/status — live sweep progress
 * GET  /admin/drift/citations[?page=P] — citation counts by status, plus P's outbound and non-current inbound citations
 * POST /admin/drift/sweep — manual async trigger (202 / 409)
 */
@RestController
@RequestMapping( "/admin/drift/**" )
public class AdminDriftResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminDriftResource.class );

    public AdminDriftResource( final Engine engine ) {
        super( engine );
    }

    /** Admin-only surface — no cross-origin access. */
    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final String action = extractPathParam( request );
        // live-values and citations do not need the sweep service.
        if ( "live-values".equals( action ) ) {
            handleLiveValues( response );
            return;
        }
        // citations has its own null-repo guard and does not require driftSweepService.
        if ( "citations".equals( action ) ) {
            handleCitations( request, response );
            return;
        }
        final DriftSweepService service = service();
        if ( service == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "drift sweep service not available" );
            return;
        }
        if ( "summary".equals( action ) ) {
            handleSummary( service, response );
        } else if ( "trend".equals( action ) ) {
            handleTrend( service, request, response );
        } else if ( "pages".equals( action ) ) {
            handlePages( request, response, service );
        } else if ( "status".equals( action ) ) {
            handleStatus( service, response );
        } else {
            sendNotFound( response, "Unknown drift endpoint: " + action );
        }
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final DriftSweepService service = service();
        if ( service == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "drift sweep service not available" );
            return;
        }
        if ( !"sweep".equals( extractPathParam( request ) ) ) {
            sendNotFound( response, "Unknown drift endpoint" );
            return;
        }
        try {
            service.triggerAsync( "manual" );
            LOG.info( "manual drift sweep triggered" );
            RestJson.sendJsonKeepingNulls( response, 202, Map.of( "state", "RUNNING" ) );
        } catch ( final DriftSweepService.SweepAlreadyRunningException e ) {
            LOG.warn( "manual drift sweep rejected — already running" );
            RestJson.sendJsonKeepingNulls( response, HttpServletResponse.SC_CONFLICT,
                    Map.of( "state", "RUNNING", "error", "a drift sweep is already running" ) );
        }
    }

    private void handleSummary( final DriftSweepService service, final HttpServletResponse response ) throws IOException {
        final DriftSnapshotRepository repo = repository( service );
        final Optional< DriftSweepRecord > latest = repo.latest();
        final Map< String, Object > out = new LinkedHashMap<>();
        if ( latest.isEmpty() ) {
            out.put( "sweptAt", null );
            out.put( "counts", List.of() );
            RestJson.sendJsonKeepingNulls( response, 200, out );
            return;
        }
        final DriftSweepRecord sweep = latest.get();
        final Map< String, Integer > previous = new LinkedHashMap<>();
        repo.previousBefore( sweep.id() ).ifPresent( prev ->
                prev.counts().forEach( c -> previous.put( countKey( c ), c.count() ) ) );

        final List< Map< String, Object > > counts = new ArrayList<>();
        for ( final DriftCount c : sweep.counts() ) {
            final Map< String, Object > row = new LinkedHashMap<>();
            row.put( "family", c.family() );
            row.put( "code", c.code() );
            row.put( "severity", c.severity() );
            row.put( "count", c.count() );
            final Integer prev = previous.get( countKey( c ) );
            row.put( "delta", prev == null ? null : c.count() - prev );
            counts.add( row );
        }
        out.put( "sweptAt", DateTimeFormatter.ISO_INSTANT.format( sweep.sweptAt() ) );
        out.put( "pagesScanned", sweep.pagesScanned() );
        out.put( "durationMs", sweep.durationMs() );
        out.put( "triggeredBy", sweep.triggeredBy() );
        out.put( "counts", counts );
        RestJson.sendJsonKeepingNulls( response, 200, out );
    }

    private void handleTrend( final DriftSweepService service, final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        int days = 30;
        final String daysParam = request.getParameter( "days" );
        if ( daysParam != null ) {
            try {
                days = Math.min( 365, Math.max( 1, Integer.parseInt( daysParam ) ) );
            } catch ( final NumberFormatException e ) {
                sendError( response, HttpServletResponse.SC_BAD_REQUEST, "days must be an integer (1-365)" );
                return;
            }
        }
        final DriftSnapshotRepository repo = repository( service );
        final List< Map< String, Object > > sweeps = new ArrayList<>();
        for ( final DriftSweepRecord s : repo.trend( days ) ) {
            final Map< String, Object > row = new LinkedHashMap<>();
            row.put( "sweptAt", DateTimeFormatter.ISO_INSTANT.format( s.sweptAt() ) );
            row.put( "counts", s.counts().stream().map( c -> Map.of(
                    "family", c.family(), "code", c.code(),
                    "severity", c.severity(), "count", c.count() ) ).toList() );
            sweeps.add( row );
        }
        RestJson.sendJsonKeepingNulls( response, 200, Map.of( "sweeps", sweeps ) );
    }

    private void handlePages( final HttpServletRequest request, final HttpServletResponse response,
                              final DriftSweepService service ) throws IOException {
        final String family = request.getParameter( "family" );
        final String code = request.getParameter( "code" );
        if ( family == null || family.isBlank() || code == null || code.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "family and code are required" );
            return;
        }
        final List< Map< String, Object > > pages = new ArrayList<>();
        // Corpus-wide synchronous re-validation per call: fine for one expanded row at a time,
        // but do NOT poll this endpoint per summary row (O(rows × pages)).
        for ( final PageViolation v : service.currentPageList( family, code ) ) {
            final Map< String, Object > row = new LinkedHashMap<>();
            row.put( "pageName", v.pageName() );
            row.put( "field", v.field() );
            row.put( "severity", v.severity() );
            row.put( "code", v.code() );
            row.put( "message", v.message() );
            row.put( "suggestion", v.suggestion() );
            pages.add( row );
        }
        RestJson.sendJsonKeepingNulls( response, 200, Map.of( "pages", pages ) );
    }

    private void handleLiveValues( final HttpServletResponse response ) throws IOException {
        final var rows = com.wikantik.livevalues.LiveValueDrift.scan( getSubsystems().page().pages(),
                com.wikantik.livevalues.LiveValuesLookup.of( getEngine() ) );
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "caveat", com.wikantik.livevalues.LiveValueDrift.CAVEAT );
        out.put( "pages", rows );
        RestJson.sendJsonKeepingNulls( response, 200, out );
    }

    private void handleStatus( final DriftSweepService service, final HttpServletResponse response )
            throws IOException {
        final DriftSweepService.SweepProgress p = service.progress();
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "running", p.running() );
        out.put( "phase", p.phase() );
        out.put( "pagesScanned", p.pagesScanned() );
        out.put( "totalPages", p.totalPages() );
        out.put( "lastError", service.lastError() );
        RestJson.sendJsonKeepingNulls( response, 200, out );
    }

    private void handleCitations( final HttpServletRequest request,
                                   final HttpServletResponse response ) throws IOException {
        final CitationRepository repo = getSubsystems().pageGraph().citationRepository();

        // Build counts map — always include all three keys, 0 when absent.
        final Map< String, Integer > counts = new LinkedHashMap<>();
        counts.put( CitationStatus.CURRENT.wire(), 0 );
        counts.put( CitationStatus.STALE.wire(), 0 );
        counts.put( CitationStatus.TARGET_MISSING.wire(), 0 );

        if ( repo == null ) {
            LOG.warn( "citations endpoint called but CitationRepository is null (citations disabled)" );
            final Map< String, Object > out = new LinkedHashMap<>();
            out.put( "counts", counts );
            out.put( "outbound", List.of() );
            out.put( "inbound", List.of() );
            RestJson.sendJsonKeepingNulls( response, 200, out );
            return;
        }

        repo.countsByStatus().forEach( ( status, count ) ->
                counts.put( status.wire(), count ) );

        final String page = request.getParameter( "page" );
        final List< Map< String, Object > > outbound = new ArrayList<>();
        final List< Map< String, Object > > inbound = new ArrayList<>();

        if ( page != null && !page.isBlank() ) {
            for ( final CitationRow row : repo.findBySource( page ) ) {
                outbound.add( citationRowJson( row ) );
            }
            for ( final CitationRow row : repo.findByTarget( page ) ) {
                if ( row.status() != CitationStatus.CURRENT ) {
                    inbound.add( citationRowJson( row ) );
                }
            }
        }

        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "counts", counts );
        out.put( "outbound", outbound );
        out.put( "inbound", inbound );
        RestJson.sendJsonKeepingNulls( response, 200, out );
    }

    private static Map< String, Object > citationRowJson( final CitationRow row ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        m.put( "sourceCanonicalId", row.sourceCanonicalId() );
        m.put( "targetCanonicalId", row.targetCanonicalId() );
        m.put( "targetHeadingPath", row.targetHeadingPath() );
        m.put( "spanText", row.spanText() );
        m.put( "claimText", row.claimText() );
        m.put( "status", row.status().wire() );
        m.put( "pinnedTargetVersion", row.pinnedTargetVersion() );
        return m;
    }

    private static String countKey( final DriftCount c ) {
        return c.family() + "|" + c.code() + "|" + c.severity();
    }

    private DriftSweepService service() {
        return getSubsystems().pageGraph().driftSweepService();
    }

    /** Package-visible seam so the unit test can inject a mock repository. */
    DriftSnapshotRepository repository( final DriftSweepService service ) {
        return service.repository();
    }

}
