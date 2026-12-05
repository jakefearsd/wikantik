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
package com.wikantik.observability;

import com.wikantik.ha.HaConfig;
import com.wikantik.ha.HaMode;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.RoleMachine;
import com.wikantik.observability.health.HealthCheck;
import com.wikantik.observability.health.HealthResult;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HealthServletReadinessTest {

    /** A runtime installed EXITING restores a closed guard: put back the one the test started with. */
    /** A lease-mode runtime's restore leaves writing closed for good: put the single-mode default back. */
    @org.junit.jupiter.api.AfterEach
    void reopenTheGuard() {
        HaRuntime.resetForTests();
    }

    private record Result( int status, String body ) { }

    private static AutoCloseable install( final HaRole role ) {
        return install( role, true, false );
    }

    /**
     * A runtime over a mocked machine in {@code role}; {@code open} is its write guard (false: the lease deadline has
     * passed), {@code withdrawn} a drain's readiness grace. The readiness rule itself is the machine's real one.
     */
    private static AutoCloseable install( final HaRole role, final boolean open, final boolean withdrawn ) {
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "t", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );
        final RoleMachine m = mock( RoleMachine.class );
        when( m.role() ).thenReturn( role );
        when( m.isOpen() ).thenReturn( open );
        when( m.leaving() ).thenCallRealMethod();
        doCallRealMethod().when( m ).withdrawReadiness();
        if ( withdrawn ) {
            m.withdrawReadiness();
        }
        return HaRuntime.install( HaRuntime.forMachine( cfg, m ) );
    }

    private static Result doGet( final String servletPath ) throws Exception {
        final HealthServlet servlet = spy( new HealthServlet() );
        final ServletContext ctx = mock( ServletContext.class );
        final HealthCheck up = mock( HealthCheck.class );
        when( up.name() ).thenReturn( "db" );
        when( up.check() ).thenReturn( HealthResult.up( 1 ) );
        when( ctx.getAttribute( HealthServlet.HEALTH_CHECKS_ATTR ) ).thenReturn( List.of( up ) );
        doReturn( ctx ).when( servlet ).getServletContext();
        final HttpServletRequest req = mock( HttpServletRequest.class );
        when( req.getServletPath() ).thenReturn( servletPath );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        final StringWriter sw = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( sw ) );
        servlet.doGet( req, resp );
        final var status = org.mockito.ArgumentCaptor.forClass( Integer.class );
        verify( resp, atLeastOnce() ).setStatus( status.capture() );
        return new Result( status.getValue(), sw.toString() );
    }

    @Test
    void singleModeReadyEqualsHealth() throws Exception {
        final Result health = doGet( "/api/health" );
        final Result ready = doGet( "/api/health/ready" );
        assertEquals( 200, ready.status() );
        assertEquals( health.status(), ready.status() );
        assertEquals( health.body(), ready.body() );
    }

    @Test
    void standbyIs503WithRole() throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            final Result r = doGet( "/api/health/ready" );
            assertEquals( 503, r.status() );
            assertTrue( r.body().contains( "\"role\":\"standby\"" ), r.body() );
        }
    }

    @Test
    void promotingIs503() throws Exception {
        try ( AutoCloseable ha = install( HaRole.PROMOTING ) ) {
            final Result r = doGet( "/api/health/ready" );
            assertEquals( 503, r.status() );
            assertTrue( r.body().contains( "\"role\":\"promoting\"" ), r.body() );
        }
    }

    @Test
    void activeIs200() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            final Result r = doGet( "/api/health/ready" );
            assertEquals( 200, r.status() );
            assertTrue( r.body().contains( "\"role\":\"active\"" ), r.body() );
        }
    }

    @Test
    void anActiveContainerPastItsLeaseDeadlineStaysReady() throws Exception {
        // Fenced by a database outage: the guard refuses writes, but reads go on, so the proxy keeps routing here.
        try ( AutoCloseable ha = install( HaRole.ACTIVE, false, false ) ) {
            final Result r = doGet( "/api/health/ready" );
            assertEquals( 200, r.status() );
            assertTrue( r.body().contains( "\"role\":\"active\"" ), r.body() );
        }
    }

    @Test
    void anActiveContainerInItsReadinessGraceIs503Draining() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE, true, true ) ) {
            final Result r = doGet( "/api/health/ready" );
            assertEquals( 503, r.status() );
            assertTrue( r.body().contains( "\"role\":\"draining\"" ), r.body() );
        }
    }

    @Test
    void drainingIs503Draining() throws Exception {
        for ( final HaRole role : new HaRole[] { HaRole.DRAINING, HaRole.EXITING } ) {
            try ( AutoCloseable ha = install( role ) ) {
                final Result r = doGet( "/api/health/ready" );
                assertEquals( 503, r.status() );
                assertTrue( r.body().contains( "\"role\":\"draining\"" ), r.body() );
            }
        }
    }

    @Test
    void healthEndpointIgnoresRoleInLeaseMode() throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            assertEquals( 200, doGet( "/api/health" ).status() );
        }
    }
}
