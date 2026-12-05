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

import com.wikantik.ha.HaConfig;
import com.wikantik.ha.HaMode;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.RoleMachine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HaRoleFilterTest {

    /** A runtime installed EXITING restores a closed guard: put back the one the test started with. */
    /** A lease-mode runtime's restore leaves writing closed for good: put the single-mode default back. */
    @org.junit.jupiter.api.AfterEach
    void reopenTheGuard() {
        HaRuntime.resetForTests();
    }

    private final HaRoleFilter filter = new HaRoleFilter();

    private static AutoCloseable install( final HaRole role ) {
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "t", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );
        final RoleMachine m = mock( RoleMachine.class );
        when( m.role() ).thenReturn( role );
        return HaRuntime.install( HaRuntime.forMachine( cfg, m ) );
    }

    /** A request as Tomcat presents it for a plain path: raw URI equals the dispatch path. */
    private static HttpServletRequest request( final String method, final String uri ) {
        return request( method, uri, uri );
    }

    /** {@code rawUri} is as sent; {@code dispatchPath} is the normalised servletPath (no pathInfo). */
    private static HttpServletRequest request( final String method, final String rawUri, final String dispatchPath ) {
        final HttpServletRequest r = mock( HttpServletRequest.class );
        when( r.getMethod() ).thenReturn( method );
        when( r.getContextPath() ).thenReturn( "" );
        when( r.getRequestURI() ).thenReturn( rawUri );
        when( r.getServletPath() ).thenReturn( dispatchPath );
        when( r.getPathInfo() ).thenReturn( null );
        return r;
    }

    private void assertRefusedOnStandby( final HttpServletRequest req ) throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out out = response();
            filter.doFilter( req, out.response(), chain );
            verify( out.response() ).setStatus( 503 );
            verify( chain, never() ).doFilter( any(), any() );
        }
    }

    private void assertPassesOnStandby( final HttpServletRequest req ) throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out out = response();
            filter.doFilter( req, out.response(), chain );
            verify( chain ).doFilter( req, out.response() );
        }
    }

    @Test
    void dotDotEscapeFromAdminHaIsRefused() throws Exception {
        assertRefusedOnStandby( request( "GET", "/admin/ha/../users", "/admin/users" ) );
        assertRefusedOnStandby( request( "GET", "/admin/ha/x/../../api/pages/X", "/api/pages/X" ) );
    }

    @Test
    void sessionParameterOnHealthPasses() throws Exception {
        assertPassesOnStandby( request( "GET", "/api/health;jsessionid=1", "/api/health" ) );
    }

    @Test
    void encodedPathResolvingToHealthPasses() throws Exception {
        assertPassesOnStandby( request( "GET", "/api/%68ealth", "/api/health" ) );
    }

    @Test
    void pathInfoIsPartOfThePath() throws Exception {
        final HttpServletRequest req = request( "GET", "/admin/ha/hold", "/admin/ha" );
        when( req.getPathInfo() ).thenReturn( "/hold" );
        assertPassesOnStandby( req );
    }

    @Test
    void lookalikePathsAreRefused() throws Exception {
        assertRefusedOnStandby( request( "GET", "/admin/hax" ) );
        assertRefusedOnStandby( request( "GET", "/api/healthz" ) );
    }

    private record Out( HttpServletResponse response, StringWriter body ) { }

    private static Out response() throws IOException {
        final HttpServletResponse r = mock( HttpServletResponse.class );
        final StringWriter sw = new StringWriter();
        when( r.getWriter() ).thenReturn( new PrintWriter( sw ) );
        return new Out( r, sw );
    }

    @Test
    void singleModePassesEverything() throws Exception {
        final FilterChain chain = mock( FilterChain.class );
        final Out out = response();
        final HttpServletRequest req = request( "POST", "/wiki/Main" );
        filter.doFilter( req, out.response(), chain );
        verify( chain ).doFilter( req, out.response() );
        verify( out.response(), never() ).setStatus( anyInt() );
    }

    @Test
    void standbyAnswers503WithRetryAfter() throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out out = response();
            filter.doFilter( request( "GET", "/wiki/Main" ), out.response(), chain );
            verify( out.response() ).setStatus( 503 );
            verify( out.response() ).setHeader( "Retry-After", "5" );
            verify( chain, never() ).doFilter( any(), any() );
            assertTrue( out.body().toString().contains( "\"error\":\"standby\"" ) );
            assertTrue( out.body().toString().contains( "\"role\":\"standby\"" ) );
        }
    }

    @Test
    void promotingAlsoRefusesReads() throws Exception {
        try ( AutoCloseable ha = install( HaRole.PROMOTING ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out out = response();
            filter.doFilter( request( "GET", "/wiki/Main" ), out.response(), chain );
            verify( out.response() ).setStatus( 503 );
            verify( chain, never() ).doFilter( any(), any() );
            assertTrue( out.body().toString().contains( "\"role\":\"promoting\"" ) );
        }
    }

    /**
     * A departing container (drained on SIGTERM, or a lost lease about to exit) still accepts connections for a
     * moment before Tomcat stops, and the proxy routes to it until its next readiness check: its reads are served,
     * as a draining container's are, so a reader never sees a 503 the proxy cannot retry (spec D3.9).
     */
    @Test
    void exitingRefusesCollabAndWrites() throws Exception {
        try ( AutoCloseable ha = install( HaRole.EXITING ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out post = response();
            filter.doFilter( request( "POST", "/api/pages/X" ), post.response(), chain );
            verify( post.response() ).setStatus( 503 );
            verify( post.response() ).setHeader( "Retry-After", "5" );
            assertTrue( post.body().toString().contains( "\"role\":\"exiting\"" ) );

            final Out collab = response();
            filter.doFilter( request( "GET", "/api/collab/s/pull" ), collab.response(), chain );
            verify( collab.response() ).setStatus( 503 );
            verify( chain, never() ).doFilter( any(), any() );

            for ( final String method : new String[] { "GET", "HEAD", "OPTIONS" } ) {
                final Out read = response();
                final HttpServletRequest req = request( method, "/api/pages/X" );
                filter.doFilter( req, read.response(), chain );
                verify( chain, description( method ) ).doFilter( req, read.response() );
                verify( read.response(), never() ).setStatus( anyInt() );
            }
        }
    }

    /** Reads on a departing container are counted in flight like a draining container's, never as writes. */
    @Test
    void exitingReadsAreCountedAsReads() throws Exception {
        try ( AutoCloseable ha = install( HaRole.EXITING ) ) {
            final int[] seen = { -1, -1 };
            filter.doFilter( request( "GET", "/api/pages/Main" ), response().response(), ( q, s ) -> {
                seen[ 0 ] = HaRoleFilter.inFlight();
                seen[ 1 ] = com.wikantik.ha.InFlightRequests.writes();
            } );
            assertEquals( 1, seen[ 0 ] );
            assertEquals( 0, seen[ 1 ] );
            assertEquals( 0, HaRoleFilter.inFlight() );
        }
    }

    @Test
    void standbyPassesHealthReadyDrainMetricsAndAdminHa() throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            for ( final String uri : new String[] { "/api/health", "/api/health/ready", "/api/health/drain", "/metrics",
                    "/admin/ha", "/admin/ha/hold" } ) {
                final FilterChain chain = mock( FilterChain.class );
                final Out out = response();
                final HttpServletRequest req = request( "GET", uri );
                filter.doFilter( req, out.response(), chain );
                verify( chain, description( uri ) ).doFilter( req, out.response() );
            }
        }
    }

    @Test
    void standbyRefusesOtherAdmin() throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out out = response();
            filter.doFilter( request( "GET", "/admin/users" ), out.response(), chain );
            verify( out.response() ).setStatus( 503 );
            verify( chain, never() ).doFilter( any(), any() );
        }
    }

    @Test
    void drainingRefusesCollabAndWrites() throws Exception {
        try ( AutoCloseable ha = install( HaRole.DRAINING ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final Out post = response();
            filter.doFilter( request( "POST", "/api/pages/X" ), post.response(), chain );
            verify( post.response() ).setStatus( 503 );
            verify( post.response() ).setHeader( "Retry-After", "5" );
            assertTrue( post.body().toString().contains( "\"role\":\"draining\"" ) );

            final Out collab = response();
            filter.doFilter( request( "GET", "/api/collab/s/pull" ), collab.response(), chain );
            verify( collab.response() ).setStatus( 503 );
            verify( chain, never() ).doFilter( any(), any() );

            final Out read = response();
            final HttpServletRequest get = request( "GET", "/api/pages/X" );
            filter.doFilter( get, read.response(), chain );
            verify( chain ).doFilter( get, read.response() );
        }
    }

    @Test
    void inFlightIsCountedAndReleasedOnException() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            assertEquals( 0, HaRoleFilter.inFlight() );
            final int[] seen = { -1 };
            final FilterChain chain = ( q, s ) -> {
                seen[ 0 ] = HaRoleFilter.inFlight();
                throw new ServletException( "boom" );
            };
            assertThrows( ServletException.class,
                    () -> filter.doFilter( request( "GET", "/wiki/Main" ), response().response(), chain ) );
            assertEquals( 1, seen[ 0 ] );
            assertEquals( 0, HaRoleFilter.inFlight() );

            final int[] passSeen = { -1 };
            filter.doFilter( request( "GET", "/api/health" ), response().response(),
                    ( q, s ) -> passSeen[ 0 ] = HaRoleFilter.inFlight() );
            assertEquals( 0, passSeen[ 0 ], "the pass list is not counted" );
        }
    }

    @Test
    void anActiveContainerInItsReadinessGraceStillServesWrites() throws Exception {
        // Stage E item 7: readiness is 503 (the proxy stops routing here) while writes still in flight to it, or
        // routed before the proxy noticed, are served: the container still holds the lease and the open guard.
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            HaRuntime.current().machine().withdrawReadiness();
            final boolean[] served = { false };
            filter.doFilter( request( "POST", "/api/pages/Main" ), response().response(), ( q, s ) -> served[ 0 ] = true );
            assertTrue( served[ 0 ], "a write during the grace reaches the servlet" );
        }
    }

    @Test
    void theHandoverTriggersAreNotCounted() throws Exception {
        // a drain started by /api/health/drain or /admin/ha/step-down must not wait for its own request
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            for ( final String path : new String[] { "/api/health/drain", "/admin/ha/step-down" } ) {
                final int[] seen = { -1 };
                filter.doFilter( request( "POST", path ), response().response(),
                        ( q, s ) -> seen[ 0 ] = HaRoleFilter.inFlight() );
                assertEquals( 0, seen[ 0 ], path );
            }
        }
    }

    @Test
    void onlyRequestsThatCanWriteAreCountedAsWrites() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            final String[][] cases = { { "GET", "/wiki/Main", "0" }, { "HEAD", "/api/pages/Main", "0" },
                    { "OPTIONS", "/api/pages", "0" }, { "POST", "/api/pages/Main", "1" }, { "PUT", "/api/x", "1" },
                    { "DELETE", "/api/x", "1" }, { "GET", "/api/collab/abc/pull", "1" } };
            for ( final String[] c : cases ) {
                final int[] seen = { -1, -1 };
                filter.doFilter( request( c[ 0 ], c[ 1 ] ), response().response(), ( q, s ) -> {
                    seen[ 0 ] = HaRoleFilter.inFlight();
                    seen[ 1 ] = com.wikantik.ha.InFlightRequests.writes();
                } );
                assertEquals( 1, seen[ 0 ], c[ 0 ] + " " + c[ 1 ] );
                assertEquals( Integer.parseInt( c[ 2 ] ), seen[ 1 ], c[ 0 ] + " " + c[ 1 ] );
            }
            assertEquals( 0, com.wikantik.ha.InFlightRequests.writes() );
            assertEquals( 0, HaRoleFilter.inFlight() );
        }
    }

    @Test
    void isTheFirstFilterMapping() throws IOException {
        final Path webXml = Path.of( "..", "wikantik-war", "src", "main", "webapp", "WEB-INF", "web.xml" );
        final String xml = Files.readString( webXml, java.nio.charset.StandardCharsets.ISO_8859_1 );
        final int mapping = xml.indexOf( "<filter-mapping>" );
        assertTrue( mapping > 0 );
        final String first = xml.substring( mapping, xml.indexOf( "</filter-mapping>", mapping ) );
        assertTrue( first.contains( "<filter-name>HaRoleFilter</filter-name>" ), first );
        assertTrue( first.contains( "<url-pattern>/*</url-pattern>" ), first );
    }

    @Test
    void anExceptionFromTheChainCausedByAWriteRefusalAnswers503() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            final FilterChain chain = mock( FilterChain.class );
            doThrow( new ServletException( new RuntimeException(
                    new com.wikantik.jdbc.guard.WriteRefusedException( "page text", "closed" ) ) ) )
                    .when( chain ).doFilter( any(), any() );
            final Out out = response();
            filter.doFilter( request( "PUT", "/api/pages/X" ), out.response(), chain );
            verify( out.response() ).setStatus( 503 );
            verify( out.response() ).setHeader( "Retry-After", "5" );
            out.response().getWriter().flush();
            assertTrue( out.body().toString().contains( "\"error\":\"not-active-writer\"" ), out.body().toString() );
        }
    }

    @Test
    void aCommittedResponseIsLeftAloneAndTheExceptionPropagates() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            final FilterChain chain = mock( FilterChain.class );
            final ServletException boom = new ServletException( new com.wikantik.jdbc.guard.WriteRefusedException( "x", "closed" ) );
            doThrow( boom ).when( chain ).doFilter( any(), any() );
            final Out out = response();
            when( out.response().isCommitted() ).thenReturn( true );
            assertSame( boom, assertThrows( ServletException.class,
                    () -> filter.doFilter( request( "PUT", "/api/pages/X" ), out.response(), chain ) ) );
            verify( out.response(), never() ).setStatus( 503 );
        }
    }

    @Test
    void anUnrelatedExceptionFromTheChainPropagates() throws Exception {
        try ( AutoCloseable ha = install( HaRole.ACTIVE ) ) {
            final FilterChain chain = mock( FilterChain.class );
            doThrow( new ServletException( "other" ) ).when( chain ).doFilter( any(), any() );
            final Out out = response();
            assertThrows( ServletException.class,
                    () -> filter.doFilter( request( "PUT", "/api/pages/X" ), out.response(), chain ) );
            verify( out.response(), never() ).setStatus( 503 );
        }
    }
}
