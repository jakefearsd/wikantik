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
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.auth.AuthorKeys;
import com.wikantik.ha.Drain;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.LeaseRow;
import com.wikantik.ha.RoleMachine;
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
import java.sql.SQLException;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * The operator's view of lease mode, {@code /admin/ha/*}, behind {@link AdminAuthFilter}. It is on {@link HaRoleFilter}'s
 * pass list, so a standby serves it too. HA state is reached only through {@link HaRuntime#current()}.
 *
 * <ul>
 *   <li>{@code GET /admin/ha}: 200 {@code {mode:"single"}}, or in lease mode {@code {mode:"lease", role, holderId, epoch,
 *       deadlinePassed, lease:{holder, epoch, expires, renewed, released, holderVersion, lastTakeover, takeoverKind,
 *       hold}}} (ISO-8601 instants, nulls kept); 503 when the lease row cannot be read.</li>
 *   <li>{@code POST /admin/ha/step-down}: 202 {@code {state:"draining"}}, the response flushed, then the planned handover
 *       runs on thread {@code wikantik-ha-stepdown} and the process exits; 409 with the reason when the handover would
 *       be refused (single mode, not active, a hold is set, already draining).</li>
 *   <li>{@code POST|DELETE /admin/ha/hold}: sets or clears the hold on the lease row, on either container (the lease
 *       store bypasses the write guard); 200 with the {@code GET} body, 409 in single mode, 503 on a database error.</li>
 * </ul>
 *
 * <p>Audit: every step-down and hold request, refused ones too, writes one {@code /admin/audit} entry
 * ({@code ha.step_down}, {@code ha.hold_set}, {@code ha.hold_cleared}; target {@code ha}/{@code lease}) whose label is
 * the outcome ({@code draining}, {@code hold_set}, {@code hold_cleared}, or the refusal reason such as
 * {@code not_active}) and whose outcome is SUCCESS, DENIED (refused) or FAILURE (database error). The step-down is also recorded by the {@code ha.stepped_down} event (reason {@code step_down}).
 * An accepted step-down is audited when it is accepted, since the process exits at the end of the handover.</p>
 */
@RestController
@RequestMapping( { "/admin/ha", "/admin/ha/**" } )
public class AdminHaResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminHaResource.class );
    private static final String STEP_DOWN = "/step-down";
    private static final String HOLD = "/hold";
    private static final String EVENT_STEP_DOWN = "ha.step_down";
    private static final String EVENT_HOLD_SET = "ha.hold_set";
    private static final String EVENT_HOLD_CLEARED = "ha.hold_cleared";
    private static final String NOT_LEASE = "Not in lease mode";

    private final Function< HttpServletRequest, String > adminKey;
    private final AuditSink auditSink;

    /** Records one admin audit entry: event type, the administrator's login, and the outcome label. */
    @FunctionalInterface
    interface AuditSink {
        void record( String eventType, String actorLogin, String label, AuditOutcome outcome );
    }

    public AdminHaResource( final Engine engine ) {
        super( engine );
        this.adminKey = null;
        this.auditSink = ( type, actor, label, outcome ) ->
                RestAuditSupport.recordAdminAudit( getEngine(), type, actor, "ha", "lease", label, outcome );
    }

    /** For tests: the caller's login; audit entries are dropped. */
    AdminHaResource( final Function< HttpServletRequest, String > adminKey ) {
        this( adminKey, ( type, actor, label, outcome ) -> { } );
    }

    /** For tests: the caller's login and where audit entries go. */
    AdminHaResource( final Function< HttpServletRequest, String > adminKey, final AuditSink auditSink ) {
        super( null );
        this.adminKey = adminKey;
        this.auditSink = auditSink;
    }

    /** Admin endpoints are same-origin only. */
    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    private String loginOf( final HttpServletRequest request ) {
        if( adminKey != null ) {
            return adminKey.apply( request );
        }
        final Session session = Wiki.session().find( getEngine(), request );
        return AuthorKeys.authorKeyFor( session );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setHeader( "Cache-Control", "no-store" );
        if( request.getPathInfo() != null && !"/".equals( request.getPathInfo() ) ) {
            sendNotFound( response, "Unknown HA admin call" );
            return;
        }
        sendStatus( response );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setHeader( "Cache-Control", "no-store" );
        final String path = request.getPathInfo();
        if( STEP_DOWN.equals( path ) ) {
            stepDown( request, response );
        } else if( HOLD.equals( path ) ) {
            hold( request, response, true );
        } else {
            sendNotFound( response, "Unknown HA admin call" );
        }
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setHeader( "Cache-Control", "no-store" );
        if( HOLD.equals( request.getPathInfo() ) ) {
            hold( request, response, false );
        } else {
            sendNotFound( response, "Unknown HA admin call" );
        }
    }

    private void sendStatus( final HttpServletResponse response ) throws IOException {
        final HaRuntime runtime = HaRuntime.current();
        final JsonObject body = new JsonObject();
        if( !runtime.leaseMode() ) {
            body.addProperty( "mode", "single" );
            RestJson.sendJsonKeepingNulls( response, body );
            return;
        }
        final LeaseRow row;
        try {
            row = runtime.leaseStore().read();
        } catch( final SQLException e ) {
            LOG.warn( "ha admin: the lease row could not be read: {}", e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "The lease row cannot be read", "lease-unreadable" );
            return;
        }
        final RoleMachine machine = runtime.machine();
        final HaRole role = machine.role();
        body.addProperty( "mode", "lease" );
        body.addProperty( "role", role.name().toLowerCase( Locale.ROOT ) );
        body.addProperty( "holderId", machine.holder() );
        body.addProperty( "epoch", machine.epoch() );
        body.addProperty( "deadlinePassed", role == HaRole.ACTIVE && !machine.isOpen() );
        final JsonObject lease = new JsonObject();
        lease.addProperty( "holder", row.holder() );
        lease.addProperty( "epoch", row.epoch() );
        lease.addProperty( "expires", iso( row.expires() ) );
        lease.addProperty( "renewed", iso( row.renewed() ) );
        lease.addProperty( "released", row.released() );
        lease.addProperty( "holderVersion", row.holderVersion() );
        lease.addProperty( "lastTakeover", iso( row.lastTakeover() ) );
        lease.addProperty( "takeoverKind", row.takeoverKind() == null ? null : row.takeoverKind().column() );
        lease.addProperty( "hold", row.hold() );
        body.add( "lease", lease );
        RestJson.sendJsonKeepingNulls( response, body );
    }

    private static String iso( final Instant i ) {
        return i == null ? null : i.toString();
    }

    private void stepDown( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        final HaRuntime runtime = HaRuntime.current();
        final String login = loginOf( request );
        if( !runtime.leaseMode() ) {
            auditSink.record( EVENT_STEP_DOWN, login, "single_mode", AuditOutcome.DENIED );
            sendError( response, HttpServletResponse.SC_CONFLICT, NOT_LEASE, "single_mode" );
            return;
        }
        final Optional< Drain > drain = runtime.drain();
        if( drain.isEmpty() ) {
            auditSink.record( EVENT_STEP_DOWN, login, "not_ready", AuditOutcome.DENIED );
            sendError( response, HttpServletResponse.SC_CONFLICT, "The handover is not wired yet; try again", "not_ready" );
            return;
        }
        final Optional< Drain.Outcome > refused = drain.get().refusal();
        if( refused.isPresent() ) {
            final String reason = refused.get().name().toLowerCase( Locale.ROOT );
            auditSink.record( EVENT_STEP_DOWN, login, reason, AuditOutcome.DENIED );
            sendError( response, HttpServletResponse.SC_CONFLICT, refusalMessage( refused.get() ), reason );
            return;
        }
        LOG.info( "ha admin: step-down requested by {}", login );
        auditSink.record( EVENT_STEP_DOWN, login, "draining", AuditOutcome.SUCCESS );
        final JsonObject body = new JsonObject();
        body.addProperty( "state", "draining" );
        response.setStatus( HttpServletResponse.SC_ACCEPTED );
        RestJson.sendJsonKeepingNulls( response, body );
        response.flushBuffer();
        final Thread t = new Thread( () -> runStepDown( drain.get() ), "wikantik-ha-stepdown" );
        t.setDaemon( true );
        t.start();
    }

    private static void runStepDown( final Drain drain ) {
        try {
            final Drain.Outcome outcome = drain.stepDown( "step_down", true );
            if( outcome != Drain.Outcome.DRAINED ) {
                LOG.warn( "ha admin: the step-down ended without a handover: {}", outcome );
            }
        } catch( final RuntimeException e ) {
            LOG.warn( "ha admin: the step-down failed: {}", e.getMessage(), e );
        }
    }

    private static String refusalMessage( final Drain.Outcome outcome ) {
        return switch( outcome ) {
            case SINGLE_MODE -> NOT_LEASE;
            case NOT_ACTIVE -> "This container is not the active one";
            case HOLD_SET -> "A hold is set (or the lease row is unreadable); clear it with DELETE /admin/ha/hold first";
            case ALREADY_DRAINING -> "A handover is already in progress";
            case LEASE_LOST -> "The lease was lost";
            case DRAINED -> "Drained";
        };
    }

    private void hold( final HttpServletRequest request, final HttpServletResponse response, final boolean on )
            throws IOException {
        final HaRuntime runtime = HaRuntime.current();
        final String login = loginOf( request );
        final String event = on ? EVENT_HOLD_SET : EVENT_HOLD_CLEARED;
        if( !runtime.leaseMode() ) {
            auditSink.record( event, login, "single_mode", AuditOutcome.DENIED );
            sendError( response, HttpServletResponse.SC_CONFLICT, NOT_LEASE, "single_mode" );
            return;
        }
        try {
            runtime.leaseStore().setHold( on );
        } catch( final SQLException e ) {
            LOG.warn( "ha admin: the hold could not be {}: {}", on ? "set" : "cleared", e.getMessage(), e );
            auditSink.record( event, login, "lease-unreadable", AuditOutcome.FAILURE );
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "The hold could not be changed",
                "lease-unreadable" );
            return;
        }
        LOG.info( "ha admin: hold {} by {}", on ? "set" : "cleared", login );
        auditSink.record( event, login, on ? "hold_set" : "hold_cleared", AuditOutcome.SUCCESS );
        sendStatus( response );
    }
}
