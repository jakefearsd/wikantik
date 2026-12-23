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
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.RoleMachine;
import com.wikantik.http.mvc.HttpController;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;

/**
 * {@code POST /api/health/drain}: the Tomcat stop listener's request (on SIGTERM, before Tomcat stops the connector)
 * to hand the lease over before the process goes. It needs header {@value #TOKEN_HEADER} equal to the JVM system
 * property {@value #TOKEN_PROPERTY}, which the listener sets at start; without the property the endpoint is disabled
 * and every request gets {@code 403}. The token is compared in constant time.
 *
 * <p>On the active container it runs the drain synchronously and answers {@code 200 {"drained":true}} when it is
 * done: the process is already stopping, so nothing exits here. Single mode, a standby or a container already leaving
 * answers {@code 200 {"drained":false,"reason":"<outcome>"}} at once. Every accepted request first stops this container
 * taking the lease ({@link HaRuntime#beginStopping()}), whatever its role, and waits (at most
 * {@link #ALREADY_DRAINING_WAIT}) for an acquire already in flight to settle and a promotion step in progress to end. A
 * container that was taking the lease when it began stopping (promoting, or an acquire that committed meanwhile) hands
 * it back with the row's previous {@code holder_version} (or, if a step outlasts the wait, leaves it to expire), never
 * becomes active, and answers {@code 200 {"drained":false,"reason":"handed_back"}}. The path is on the role filter's pass list (so
 * the drain never waits for its own request) and behind {@code InternalNetworkFilter}. HA state is reached only
 * through {@link HaRuntime#current()}.</p>
 */
@RestController
@RequestMapping( "/api/health/drain" )
public class HaDrainServlet extends HttpController {

    private static final Logger LOG = LogManager.getLogger( HaDrainServlet.class );

    /** The request header carrying the drain token. */
    public static final String TOKEN_HEADER = "X-Wikantik-Drain-Token";
    /** The JVM system property holding the expected token; unset or blank disables the endpoint. */
    public static final String TOKEN_PROPERTY = "wikantik.ha.drainToken";
    /** The longest a request that finds a drain already running waits for it (the stop listener allows 25 s). */
    static final Duration ALREADY_DRAINING_WAIT = Duration.ofSeconds( 20 );

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setContentType( "application/json" );
        response.setCharacterEncoding( StandardCharsets.UTF_8.name() );
        if ( !tokenMatches( System.getProperty( TOKEN_PROPERTY ), request.getHeader( TOKEN_HEADER ) ) ) {
            LOG.warn( "Refused a drain request: the {} header is missing or wrong, or {} is not set", TOKEN_HEADER,
                    TOKEN_PROPERTY );
            response.setStatus( HttpServletResponse.SC_FORBIDDEN );
            response.getWriter().write( "{\"error\":\"forbidden\"}" );
            return;
        }
        final HaRuntime ha = HaRuntime.current();
        // The process is stopping, whatever the role: a standby must not take the lease the active is about to release
        // (on a host reboot both get SIGTERM; the dying standby would hold the lease through the reboot). A promotion in
        // progress, or an acquire that commits while we wait, is handed back with the row's previous version.
        ha.beginStopping();
        if ( handedBack( ha.machine() ) ) {
            LOG.info( "Drain request: this container was taking the lease when it began stopping and handed it back" );
            response.setStatus( HttpServletResponse.SC_OK );
            response.getWriter().write( "{\"drained\":false,\"reason\":\"handed_back\"}" );
            return;
        }
        Drain.Outcome outcome = ha.drain().map( d -> d.stepDown( "sigterm", false ) )
                .orElse( ha.leaseMode() ? Drain.Outcome.NOT_ACTIVE : Drain.Outcome.SINGLE_MODE );
        String reason = outcome.name().toLowerCase( Locale.ROOT );
        if ( outcome == Drain.Outcome.ALREADY_DRAINING ) {
            // A drain started elsewhere (the admin step-down): answering now would let Tomcat stop mid-drain.
            final String waited = awaitDrain( ha.drain().orElseThrow() );
            if ( waited == null ) {
                outcome = Drain.Outcome.DRAINED;
            } else {
                reason = waited;
            }
        }
        response.setStatus( HttpServletResponse.SC_OK );
        response.getWriter().write( outcome == Drain.Outcome.DRAINED ? "{\"drained\":true}"
                : "{\"drained\":false,\"reason\":\"" + reason + "\"}" );
    }

    /**
     * Waits (bounded) for an acquire in flight when stopping began to settle (one that commits is handed back on the
     * {@code wikantik-ha} thread) and for a promotion step in progress to end (an abandoned promotion hands its lease
     * back only then, never under an open step). True when this container handed back a lease it took, or was promoting with, after
     * it began stopping; false in single mode.
     */
    private static boolean handedBack( final RoleMachine machine ) {
        if ( machine == null ) {
            return false;
        }
        if ( !machine.awaitAcquireSettled( ALREADY_DRAINING_WAIT ) ) {
            LOG.warn( "A lease acquire or a promotion step was still running {} s after the container began stopping;"
                    + " a lease it holds is left to expire", ALREADY_DRAINING_WAIT.toSeconds() );
        }
        return machine.handedBack();
    }

    /** @return null when the drain finished, else {@code timeout} or {@code interrupted} */
    private static String awaitDrain( final Drain drain ) {
        try {
            final boolean finished = drain.awaitFinished( ALREADY_DRAINING_WAIT );
            if ( !finished ) {
                LOG.warn( "The drain in progress did not finish within {} s; answering anyway", ALREADY_DRAINING_WAIT.toSeconds() );
            }
            return finished ? null : "timeout";
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while waiting for the drain in progress to finish", e );
            return "interrupted";
        }
    }

    /** Constant time over the bytes; an unset or blank expected token never matches. */
    static boolean tokenMatches( final String expected, final String given ) {
        if ( expected == null || expected.isBlank() || given == null ) {
            return false;
        }
        return MessageDigest.isEqual( expected.getBytes( StandardCharsets.UTF_8 ), given.getBytes( StandardCharsets.UTF_8 ) );
    }
}
