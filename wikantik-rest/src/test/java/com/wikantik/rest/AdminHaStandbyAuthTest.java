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

import com.google.gson.JsonParser;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.auth.Users;
import com.wikantik.ha.HaConfig;
import com.wikantik.ha.HaMode;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.LeaseRow;
import com.wikantik.ha.LeaseStore;
import com.wikantik.ha.MonotonicClock;
import com.wikantik.ha.RoleMachine;
import com.wikantik.jdbc.guard.WriteGuards;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Ruling 3: an administrator reaches {@code /admin/ha} on a standby with HTTP Basic (as {@code curl -u user:pw}),
 * through the real {@link BasicAuthFilter} and {@link AdminAuthFilter}, with the standby's write guard closed. The
 * sign-in must not attempt a shared write, and hold works on the standby (the lease store bypasses the guard).
 */
class AdminHaStandbyAuthTest {

    private TestEngine engine;
    private AutoCloseable installed;
    private BasicAuthFilter basic;
    private AdminAuthFilter adminAuth;
    private final AdminHaResource resource = new AdminHaResource( r -> "admin" );
    private final LeaseStore store = mock( LeaseStore.class );

    @BeforeEach
    void setUp() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );
        final FilterConfig fc = mock( FilterConfig.class );
        when( fc.getServletContext() ).thenReturn( engine.getServletContext() );
        basic = new BasicAuthFilter();
        basic.init( fc );
        adminAuth = new AdminAuthFilter();
        adminAuth.init( fc );

        final HaConfig cfg = new HaConfig( HaMode.LEASE, "green", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:1/api/health" ), Duration.ZERO );
        final RoleMachine standby = new RoleMachine( cfg, store, () -> true, MonotonicClock.SYSTEM, null, "test" );
        assertEquals( HaRole.STANDBY, standby.role() );
        installed = HaRuntime.install( HaRuntime.forMachine( cfg, standby, store ) );
        final Instant t = Instant.parse( "2026-12-03T10:00:00Z" );
        when( store.read() ).thenReturn( new LeaseRow( "blue", 3, t, t, false, "2.8.17", null, null, false, false, null, false ) );
    }

    @AfterEach
    void tearDown() throws Exception {
        installed.close();
        HaRuntime.resetForTests();   // a lease-mode runtime's restore leaves writing closed for good
        engine.stop();
    }

    private String call( final String method, final String path, final String authorization ) throws Exception {
        final HttpServletRequest req = HttpMockFactory.createIsolatedHttpRequest( path );
        Mockito.doReturn( method ).when( req ).getMethod();
        Mockito.doReturn( "HTTP/1.1" ).when( req ).getProtocol();
        Mockito.doReturn( authorization ).when( req ).getHeader( "Authorization" );
        Mockito.doReturn( path.length() > "/admin/ha".length() ? path.substring( "/admin/ha".length() ) : null )
                .when( req ).getPathInfo();
        final HttpServletResponse resp = HttpMockFactory.createHttpResponse();
        final StringWriter out = new StringWriter();
        Mockito.doReturn( new PrintWriter( out, true ) ).when( resp ).getWriter();
        final int[] status = { 200 };
        Mockito.doAnswer( i -> {
            status[ 0 ] = i.getArgument( 0 );
            return null;
        } ).when( resp ).setStatus( Mockito.anyInt() );
        final FilterChain toServlet = ( rq, rs ) -> RestTestSupport.service( resource, ( HttpServletRequest ) rq, ( HttpServletResponse ) rs );
        final FilterChain toAdminAuth = ( rq, rs ) -> adminAuth.doFilter( rq, rs, toServlet );
        basic.doFilter( req, resp, toAdminAuth );
        return status[ 0 ] + " " + out;
    }

    private static String basic( final String user, final String password ) {
        return "Basic " + Base64.getEncoder().encodeToString( ( user + ":" + password ).getBytes( StandardCharsets.UTF_8 ) );
    }

    @Test
    void adminWithBasicAuthReachesStatusAndHoldOnAStandby() throws Exception {
        assertFalse( WriteGuards.current().isOpen(), "the standby's write guard must be closed" );
        final long refusals = WriteGuards.refusals();
        final String auth = basic( Users.ADMIN, Users.ADMIN_PASS );

        final String status = call( "GET", "/admin/ha", auth );
        assertTrue( status.startsWith( "200 " ), status );
        assertEquals( "standby", JsonParser.parseString( status.substring( 4 ) ).getAsJsonObject().get( "role" ).getAsString() );

        assertTrue( call( "POST", "/admin/ha/hold", auth ).startsWith( "200 " ) );
        verify( store ).setHold( true );
        assertTrue( call( "DELETE", "/admin/ha/hold", auth ).startsWith( "200 " ) );
        verify( store ).setHold( false );

        assertEquals( 0, WriteGuards.refusals() - refusals, "signing in or acting on the standby attempted a shared write" );
    }

    @Test
    void wrongPasswordOrNoCredentialsNeverReachTheResource() throws Exception {
        assertTrue( call( "GET", "/admin/ha", basic( Users.ADMIN, "wrong" ) ).startsWith( "401 " ) );
        assertTrue( call( "POST", "/admin/ha/hold", null ).startsWith( "403 " ) );
        Mockito.verifyNoInteractions( store );
    }
}
