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

import com.wikantik.ha.Drain;
import com.wikantik.ha.HaConfig;
import com.wikantik.ha.HaMode;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.RoleMachine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HaDrainServletTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private record Result( int status, String body ) { }

    private String savedToken;

    @BeforeEach
    void setToken() {
        savedToken = System.getProperty( HaDrainServlet.TOKEN_PROPERTY );
        System.setProperty( HaDrainServlet.TOKEN_PROPERTY, TOKEN );
    }

    @AfterEach
    void restoreToken() {
        HaRuntime.resetForTests();   // a lease-mode runtime's restore leaves writing closed for good
        if ( savedToken == null ) {
            System.clearProperty( HaDrainServlet.TOKEN_PROPERTY );
        } else {
            System.setProperty( HaDrainServlet.TOKEN_PROPERTY, savedToken );
        }
    }

    @Test
    void missingTokenIs403() throws Exception {
        assertEquals( 403, post( null ).status() );
    }

    @Test
    void wrongTokenIs403() throws Exception {
        assertEquals( 403, post( "0123456789abcdef0123456789abcdeX" ).status() );
        assertEquals( 403, post( TOKEN + "0" ).status() );
        assertEquals( 403, post( "" ).status() );
    }

    @Test
    void anUnsetOrBlankPropertyDisablesTheEndpoint() throws Exception {
        System.clearProperty( HaDrainServlet.TOKEN_PROPERTY );
        assertEquals( 403, post( "" ).status() );
        assertEquals( 403, post( "anything" ).status() );
        System.setProperty( HaDrainServlet.TOKEN_PROPERTY, "  " );
        assertEquals( 403, post( "  " ).status() );
    }

    @Test
    void wrongTokenNeverDrains() throws Exception {
        final Drain drain = mock( Drain.class );
        try ( AutoCloseable ha = install( HaRole.ACTIVE, drain ) ) {
            assertEquals( 403, post( "nope" ).status() );
        }
        verify( drain, never() ).stepDown( org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyBoolean() );
    }

    @Test
    void singleModeAnswersAtOnce() throws Exception {
        final Result r = post( TOKEN );
        assertEquals( 200, r.status() );
        assertEquals( "{\"drained\":false,\"reason\":\"single_mode\"}", r.body() );
    }

    @Test
    void standbyAnswersAtOnceWithTheOutcome() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.NOT_ACTIVE );
        try ( AutoCloseable ha = install( HaRole.STANDBY, drain ) ) {
            final Result r = post( TOKEN );
            assertEquals( 200, r.status() );
            assertEquals( "{\"drained\":false,\"reason\":\"not_active\"}", r.body() );
        }
    }

    @Test
    void aSigtermDrainRequestStopsEveryRoleFromAcquiringBeforeTheDrain() throws Exception {
        for ( final HaRole role : new HaRole[] { HaRole.STANDBY, HaRole.ACTIVE } ) {
            final Drain drain = mock( Drain.class );
            when( drain.stepDown( "sigterm", false ) ).thenReturn(
                    role == HaRole.ACTIVE ? Drain.Outcome.DRAINED : Drain.Outcome.NOT_ACTIVE );
            try ( AutoCloseable ha = install( role, drain ) ) {
                final RoleMachine m = HaRuntime.current().machine();
                post( TOKEN );
                final org.mockito.InOrder order = org.mockito.Mockito.inOrder( m, drain );
                order.verify( m ).stopAcquiring();
                order.verify( drain ).stepDown( "sigterm", false );
            }
        }
    }

    @Test
    void aRefusedDrainRequestNeverStopsAcquiring() throws Exception {
        final Drain drain = mock( Drain.class );
        try ( AutoCloseable ha = install( HaRole.STANDBY, drain ) ) {
            final RoleMachine m = HaRuntime.current().machine();
            post( "wrong" );
            verify( m, never() ).stopAcquiring();
        }
    }

    @Test
    void leaseModeBeforeTheEngineWiredTheDrainIsNotActive() throws Exception {
        try ( AutoCloseable ha = install( HaRole.STANDBY, null ) ) {
            assertEquals( "{\"drained\":false,\"reason\":\"not_active\"}", post( TOKEN ).body() );
        }
    }

    @Test
    void activeDrainsThenAnswers() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.DRAINED );
        try ( AutoCloseable ha = install( HaRole.ACTIVE, drain ) ) {
            final Result r = post( TOKEN );
            assertEquals( 200, r.status() );
            assertEquals( "{\"drained\":true}", r.body() );
        }
        verify( drain ).stepDown( "sigterm", false );
    }

    @Test
    void anAlreadyDrainingAnswerWaitsForTheDrainToFinish() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.ALREADY_DRAINING );
        when( drain.awaitFinished( org.mockito.ArgumentMatchers.any() ) ).thenReturn( true );
        try ( AutoCloseable ha = install( HaRole.ACTIVE, drain ) ) {
            final Result r = post( TOKEN );
            assertEquals( 200, r.status() );
            assertEquals( "{\"drained\":true}", r.body() );
        }
        verify( drain ).awaitFinished( Duration.ofSeconds( 20 ) );
    }

    @Test
    void anAlreadyDrainingAnswerGivesUpAtTheBound() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.ALREADY_DRAINING );
        when( drain.awaitFinished( org.mockito.ArgumentMatchers.any() ) ).thenReturn( false );
        try ( AutoCloseable ha = install( HaRole.ACTIVE, drain ) ) {
            assertEquals( "{\"drained\":false,\"reason\":\"timeout\"}", post( TOKEN ).body() );
        }
    }

    @Test
    void anInterruptWhileWaitingAnswersInterruptedAndKeepsTheFlag() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.ALREADY_DRAINING );
        when( drain.awaitFinished( org.mockito.ArgumentMatchers.any() ) ).thenThrow( new InterruptedException( "x" ) );
        try ( AutoCloseable ha = install( HaRole.ACTIVE, drain ) ) {
            assertEquals( "{\"drained\":false,\"reason\":\"interrupted\"}", post( TOKEN ).body() );
            org.junit.jupiter.api.Assertions.assertTrue( Thread.interrupted(), "the interrupt flag is restored" );
        }
    }

    @Test
    void aPromotionHandedBackBecauseTheStopBeganAnswersHandedBackWithoutADrain() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.NOT_ACTIVE );
        try ( AutoCloseable ha = install( HaRole.EXITING, drain ) ) {
            final RoleMachine m = HaRuntime.current().machine();
            when( m.handedBack() ).thenReturn( true );
            final Result r = post( TOKEN );
            assertEquals( 200, r.status() );
            assertEquals( "{\"drained\":false,\"reason\":\"handed_back\"}", r.body() );
            verify( drain, never() ).stepDown( org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyBoolean() );
        }
    }

    @Test
    void anAcquireInFlightIsWaitedForWithinTheBoundBeforeTheDrain() throws Exception {
        final Drain drain = mock( Drain.class );
        when( drain.stepDown( "sigterm", false ) ).thenReturn( Drain.Outcome.NOT_ACTIVE );
        try ( AutoCloseable ha = install( HaRole.STANDBY, drain ) ) {
            final RoleMachine m = HaRuntime.current().machine();
            assertEquals( "{\"drained\":false,\"reason\":\"not_active\"}", post( TOKEN ).body() );
            final org.mockito.InOrder order = org.mockito.Mockito.inOrder( m, drain );
            order.verify( m ).stopAcquiring();
            order.verify( m ).awaitAcquireSettled( Duration.ofSeconds( 20 ) );
            order.verify( drain ).stepDown( "sigterm", false );
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private static AutoCloseable install( final HaRole role, final Drain drain ) {
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "t", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );
        final RoleMachine m = mock( RoleMachine.class );
        when( m.role() ).thenReturn( role );
        when( m.awaitAcquireSettled( org.mockito.ArgumentMatchers.any() ) ).thenReturn( true );
        final HaRuntime runtime = HaRuntime.forMachine( cfg, m );
        if ( drain != null ) {
            runtime.setDrain( drain );
        }
        return HaRuntime.install( runtime );
    }

    private static Result post( final String token ) throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        when( req.getHeader( HaDrainServlet.TOKEN_HEADER ) ).thenReturn( token );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        final StringWriter sw = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( sw ) );
        new HaDrainServlet().doPost( req, resp );
        final var status = org.mockito.ArgumentCaptor.forClass( Integer.class );
        verify( resp, atLeastOnce() ).setStatus( status.capture() );
        return new Result( status.getValue(), sw.toString() );
    }
}
