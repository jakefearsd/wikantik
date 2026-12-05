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
import com.google.gson.JsonParser;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.ha.Drain;
import com.wikantik.ha.HaConfig;
import com.wikantik.ha.HaMode;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.LeaseRow;
import com.wikantik.ha.LeaseStore;
import com.wikantik.ha.RoleMachine;
import com.wikantik.ha.TakeoverKind;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code /admin/ha}: status, step-down and hold over a stubbed role machine and lease store. */
class AdminHaResourceTest {

    private static final Instant T = Instant.parse( "2026-12-03T10:00:00Z" );
    private static final LeaseRow ROW = new LeaseRow( "blue", 7, T.plusSeconds( 30 ), T, false, "2.8.17", T.minusSeconds( 90 ),
            TakeoverKind.PLANNED, false, false, null, false );

    private final java.util.List< String > audits = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AdminHaResource resource = new AdminHaResource( request -> "root",
            ( type, actor, label, outcome ) -> audits.add( type + "|" + actor + "|" + label + "|" + outcome ) );
    private final LeaseStore store = mock( LeaseStore.class );
    private AutoCloseable installed;

    @AfterEach
    void restore() throws Exception {
        if ( installed != null ) {
            installed.close();
        }
        HaRuntime.resetForTests();   // a lease-mode runtime's restore leaves writing closed for good
    }

    private HaRuntime install( final HaRole role, final Drain drain ) throws Exception {
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "blue", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );
        final RoleMachine m = mock( RoleMachine.class );
        when( m.role() ).thenReturn( role );
        when( m.holder() ).thenReturn( "blue" );
        when( m.epoch() ).thenReturn( 7L );
        when( m.isOpen() ).thenReturn( role == HaRole.ACTIVE );
        final HaRuntime runtime = HaRuntime.forMachine( cfg, m, store );
        if ( drain != null ) {
            runtime.setDrain( drain );
        }
        installed = HaRuntime.install( runtime );
        when( store.read() ).thenReturn( ROW );
        return runtime;
    }

    private static final class Resp {
        final HttpServletResponse mock = mock( HttpServletResponse.class );
        final StringWriter out = new StringWriter();
        int status = 200;

        Resp() throws Exception {
            when( mock.getWriter() ).thenReturn( new PrintWriter( out, true ) );
            doAnswer( i -> {
                status = i.getArgument( 0 );
                return null;
            } ).when( mock ).setStatus( anyInt() );
        }

        JsonObject body() {
            return JsonParser.parseString( out.toString() ).getAsJsonObject();
        }
    }

    private Resp call( final String method, final String pathInfo ) throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        when( req.getMethod() ).thenReturn( method );
        when( req.getProtocol() ).thenReturn( "HTTP/1.1" );
        when( req.getPathInfo() ).thenReturn( pathInfo );
        when( req.getRequestURI() ).thenReturn( "/admin/ha" + ( pathInfo == null ? "" : pathInfo ) );
        final Resp r = new Resp();
        resource.service( req, r.mock );
        return r;
    }

    @Test
    void singleModeGetIsModeOnly() throws Exception {
        final Resp r = call( "GET", null );
        assertEquals( 200, r.status );
        assertEquals( JsonParser.parseString( "{\"mode\":\"single\"}" ), JsonParser.parseString( r.out.toString() ) );
    }

    @Test
    void leaseGetShowsTheRow() throws Exception {
        install( HaRole.ACTIVE, null );
        final Resp r = call( "GET", null );
        assertEquals( 200, r.status, () -> r.out.toString() );
        final JsonObject b = r.body();
        assertEquals( "lease", b.get( "mode" ).getAsString() );
        assertEquals( "active", b.get( "role" ).getAsString() );
        assertEquals( "blue", b.get( "holderId" ).getAsString() );
        assertEquals( 7, b.get( "epoch" ).getAsLong() );
        assertFalse( b.get( "deadlinePassed" ).getAsBoolean() );
        final JsonObject lease = b.getAsJsonObject( "lease" );
        assertEquals( "blue", lease.get( "holder" ).getAsString() );
        assertEquals( 7, lease.get( "epoch" ).getAsLong() );
        assertEquals( "2026-12-03T10:00:30Z", lease.get( "expires" ).getAsString() );
        assertEquals( "2026-12-03T10:00:00Z", lease.get( "renewed" ).getAsString() );
        assertFalse( lease.get( "released" ).getAsBoolean() );
        assertEquals( "2.8.17", lease.get( "holderVersion" ).getAsString() );
        assertEquals( "2026-12-03T09:58:30Z", lease.get( "lastTakeover" ).getAsString() );
        assertEquals( "planned", lease.get( "takeoverKind" ).getAsString() );
        assertFalse( lease.get( "hold" ).getAsBoolean() );
    }

    @Test
    void nullsInTheRowAreKept() throws Exception {
        final HaRuntime ignored = install( HaRole.STANDBY, null );
        when( store.read() ).thenReturn( new LeaseRow( null, 0, T, T, true, null, null, null, false, true, null, false ) );
        final JsonObject lease = call( "GET", null ).body().getAsJsonObject( "lease" );
        assertTrue( lease.has( "holder" ) && lease.get( "holder" ).isJsonNull() );
        assertTrue( lease.has( "takeoverKind" ) && lease.get( "takeoverKind" ).isJsonNull() );
        assertTrue( ignored.leaseMode() );
    }

    @Test
    void unreadableLeaseIs503() throws Exception {
        install( HaRole.ACTIVE, null );
        when( store.read() ).thenThrow( new SQLException( "db down" ) );
        final Resp r = call( "GET", null );
        assertEquals( 503, r.status );
        assertTrue( r.body().get( "error" ).getAsBoolean() );
    }

    @Test
    void stepDownOnActiveIs202ThenDrainsOnItsOwnThread() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.refusal() ).thenReturn( Optional.empty() );
        when( drain.stepDown( "step_down", true ) ).thenReturn( Drain.Outcome.DRAINED );
        install( HaRole.ACTIVE, drain );
        final Resp r = call( "POST", "/step-down" );
        assertEquals( 202, r.status );
        assertEquals( "draining", r.body().get( "state" ).getAsString() );
        verify( r.mock ).flushBuffer();
        verify( drain, timeout( 3000 ) ).stepDown( "step_down", true );
    }

    @Test
    void stepDownRefusedWhileHoldIsSet() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.refusal() ).thenReturn( Optional.of( Drain.Outcome.HOLD_SET ) );
        install( HaRole.ACTIVE, drain );
        final Resp r = call( "POST", "/step-down" );
        assertEquals( 409, r.status );
        assertTrue( r.body().get( "message" ).getAsString().contains( "hold" ), () -> r.out.toString() );
        verify( drain, never() ).stepDown( org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyBoolean() );
    }

    @Test
    void stepDownOnStandbyIs409() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.refusal() ).thenReturn( Optional.of( Drain.Outcome.NOT_ACTIVE ) );
        install( HaRole.STANDBY, drain );
        assertEquals( 409, call( "POST", "/step-down" ).status );
        verify( drain, never() ).stepDown( org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyBoolean() );
    }

    @Test
    void stepDownAlreadyDrainingIs409() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.refusal() ).thenReturn( Optional.of( Drain.Outcome.ALREADY_DRAINING ) );
        install( HaRole.DRAINING, drain );
        assertEquals( 409, call( "POST", "/step-down" ).status );
    }

    @Test
    void stepDownBeforeTheDrainIsWiredIs409() throws Exception {
        install( HaRole.ACTIVE, null );
        assertEquals( 409, call( "POST", "/step-down" ).status );
    }

    @Test
    void singleModeStepDownIs409() throws Exception {
        final Resp r = call( "POST", "/step-down" );
        assertEquals( 409, r.status );
        assertTrue( r.body().get( "message" ).getAsString().contains( "Not in lease mode" ) );
    }

    @Test
    void holdPostAndDeleteToggle() throws Exception {
        install( HaRole.STANDBY, null );
        final Resp set = call( "POST", "/hold" );
        assertEquals( 200, set.status, () -> set.out.toString() );
        verify( store ).setHold( true );
        assertEquals( "lease", set.body().get( "mode" ).getAsString() );
        final Resp cleared = call( "DELETE", "/hold" );
        assertEquals( 200, cleared.status );
        verify( store ).setHold( false );
    }

    @Test
    void singleModeHoldIs409() throws Exception {
        assertEquals( 409, call( "POST", "/hold" ).status );
        assertEquals( 409, call( "DELETE", "/hold" ).status );
    }

    @Test
    void holdWithAnUnreachableDatabaseIs503() throws Exception {
        install( HaRole.ACTIVE, null );
        org.mockito.Mockito.doThrow( new SQLException( "db down" ) ).when( store ).setHold( true );
        assertEquals( 503, call( "POST", "/hold" ).status );
    }

    @Test
    void anAcceptedStepDownIsAuditedOnce() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.refusal() ).thenReturn( Optional.empty() );
        when( drain.stepDown( "step_down", true ) ).thenReturn( Drain.Outcome.DRAINED );
        install( HaRole.ACTIVE, drain );
        call( "POST", "/step-down" );
        assertEquals( java.util.List.of( "ha.step_down|root|draining|SUCCESS" ), audits );
    }

    @Test
    void refusedStepDownsAreAuditedWithTheirReason() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.refusal() ).thenReturn( Optional.of( Drain.Outcome.HOLD_SET ) );
        install( HaRole.ACTIVE, drain );
        call( "POST", "/step-down" );
        assertEquals( java.util.List.of( "ha.step_down|root|hold_set|DENIED" ), audits );
    }

    @Test
    void aStepDownBeforeTheDrainIsWiredIsAudited() throws Exception {
        install( HaRole.ACTIVE, null );
        call( "POST", "/step-down" );
        assertEquals( java.util.List.of( "ha.step_down|root|not_ready|DENIED" ), audits );
    }

    @Test
    void singleModeActionsAreAudited() throws Exception {
        call( "POST", "/step-down" );
        call( "POST", "/hold" );
        call( "DELETE", "/hold" );
        assertEquals( java.util.List.of( "ha.step_down|root|single_mode|DENIED", "ha.hold_set|root|single_mode|DENIED",
                "ha.hold_cleared|root|single_mode|DENIED" ), audits );
    }

    @Test
    void holdChangesAreAuditedOnce() throws Exception {
        install( HaRole.STANDBY, null );
        call( "POST", "/hold" );
        call( "DELETE", "/hold" );
        assertEquals( java.util.List.of( "ha.hold_set|root|hold_set|SUCCESS", "ha.hold_cleared|root|hold_cleared|SUCCESS" ), audits );
    }

    @Test
    void aFailedHoldChangeIsAuditedWithItsOutcome() throws Exception {
        install( HaRole.ACTIVE, null );
        org.mockito.Mockito.doThrow( new SQLException( "db down" ) ).when( store ).setHold( true );
        call( "POST", "/hold" );
        assertEquals( java.util.List.of( "ha.hold_set|root|lease-unreadable|FAILURE" ), audits );
    }

    @Test
    void unknownPathIs404() throws Exception {
        install( HaRole.ACTIVE, null );
        assertEquals( 404, call( "POST", "/nope" ).status );
        assertEquals( 404, call( "GET", "/hold" ).status );
    }
}
