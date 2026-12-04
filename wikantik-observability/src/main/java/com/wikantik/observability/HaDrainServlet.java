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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * {@code POST /api/health/drain}: the Tomcat stop listener's request (on SIGTERM, before Tomcat stops the connector)
 * to hand the lease over before the process goes. It needs header {@value #TOKEN_HEADER} equal to the JVM system
 * property {@value #TOKEN_PROPERTY}, which the listener sets at start; without the property the endpoint is disabled
 * and every request gets {@code 403}. The token is compared in constant time.
 *
 * <p>On the active container it runs the drain synchronously and answers {@code 200 {"drained":true}} when it is
 * done: the process is already stopping, so nothing exits here. Single mode, a standby or a container already leaving
 * answers {@code 200 {"drained":false,"reason":"<outcome>"}} at once. The path is on the role filter's pass list (so
 * the drain never waits for its own request) and behind {@code InternalNetworkFilter}. HA state is reached only
 * through {@link HaRuntime#current()}.</p>
 */
public class HaDrainServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LogManager.getLogger( HaDrainServlet.class );

    /** The request header carrying the drain token. */
    public static final String TOKEN_HEADER = "X-Wikantik-Drain-Token";
    /** The JVM system property holding the expected token; unset or blank disables the endpoint. */
    public static final String TOKEN_PROPERTY = "wikantik.ha.drainToken";

    @Override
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
        final Drain.Outcome outcome = ha.drain().map( d -> d.stepDown( "sigterm", false ) )
                .orElse( ha.leaseMode() ? Drain.Outcome.NOT_ACTIVE : Drain.Outcome.SINGLE_MODE );
        response.setStatus( HttpServletResponse.SC_OK );
        response.getWriter().write( outcome == Drain.Outcome.DRAINED ? "{\"drained\":true}"
                : "{\"drained\":false,\"reason\":\"" + outcome.name().toLowerCase( Locale.ROOT ) + "\"}" );
    }

    /** Constant time over the bytes; an unset or blank expected token never matches. */
    static boolean tokenMatches( final String expected, final String given ) {
        if ( expected == null || expected.isBlank() || given == null ) {
            return false;
        }
        return MessageDigest.isEqual( expected.getBytes( StandardCharsets.UTF_8 ), given.getBytes( StandardCharsets.UTF_8 ) );
    }
}
