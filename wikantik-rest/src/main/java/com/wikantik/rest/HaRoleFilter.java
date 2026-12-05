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

import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.InFlightRequests;
import com.wikantik.jdbc.guard.WriteRefusedException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Lease mode (blue/green stage C): only the active container serves. STANDBY and PROMOTING answer
 * {@code 503} with {@code Retry-After: 5} and {@code {"error":"standby","role":"..."}}; DRAINING and EXITING refuse
 * writes and every {@code /api/collab/*} request (so parked co-editing polls are not re-parked on a departing
 * container) and still serve reads: a departing container is reachable through the proxy until its next readiness
 * check, and a 503 on a read there is a failure the proxy cannot retry (stage D, spec D3.9). Health, readiness,
 * drain, metrics and {@code /admin/ha/*} always pass.
 *
 * <p>Single mode costs one field read, then the chain. Requests that are not on the pass list are counted in
 * {@link #inFlight()}, and those that can write also in {@link InFlightRequests#writes()}, which a drain waits for.
 * HA state is reached only through {@link HaRuntime#current()}.</p>
 */
public class HaRoleFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( HaRoleFilter.class );

    /**
     * Requests currently inside the chain, excluding the pass list. An async request (for example the collab
     * long-poll, which calls {@code startAsync}) is counted only while it is inside the filter chain, not while
     * it is parked.
     */
    public static int inFlight() {
        return InFlightRequests.count();
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        final HaRuntime ha = HaRuntime.current();
        if ( !ha.leaseMode() ) {
            chain.doFilter( request, response );
            return;
        }
        final HttpServletRequest req = (HttpServletRequest) request;
        final String path = path( req );
        if ( passes( path ) ) {
            chain.doFilter( request, response );
            return;
        }
        final HaRole role = ha.role();
        if ( refuses( role, req.getMethod(), path ) ) {
            refuse( (HttpServletResponse) response, role );
            return;
        }
        final boolean writes = canWrite( req.getMethod(), path );
        InFlightRequests.enter( writes );
        try {
            chain.doFilter( request, response );
        } catch ( final IOException | ServletException | RuntimeException e ) {
            if ( !answerIfWriteRefused( (HttpServletResponse) response, e, req.getMethod() + " " + path ) ) {
                throw e;
            }
        } finally {
            InFlightRequests.leave( writes );
        }
    }

    /**
     * The same answer as a non-active container gives, for a request that passed this filter while ACTIVE and then
     * failed because the write guard refused it (the JVM was frozen past its lease deadline): {@code 503},
     * {@code Retry-After: 5}, {@code {"error":"not-active-writer","role":"..."}}, which clients and the proxy retry.
     * Returns {@code false}, answering nothing, when no {@link WriteRefusedException} is in {@code failure}'s cause
     * chain or the response is already committed. Logs at WARN.
     */
    static boolean answerIfWriteRefused( final HttpServletResponse response, final Throwable failure, final String what ) {
        if ( !causedByWriteRefusal( failure ) ) {
            return false;
        }
        if ( response.isCommitted() ) {
            LOG.warn( "{} was refused by the write guard after its response was committed; cannot answer 503", what, failure );
            return false;
        }
        final HaRole role = HaRuntime.current().role();
        LOG.warn( "{} was refused by the write guard (role {}); answering 503 not-active-writer: {}", what, role,
                failure.getMessage() );
        try {
            respond( response, "not-active-writer", role );
        } catch ( final IOException ioe ) {
            LOG.warn( "Could not write the 503 not-active-writer answer for {}: {}", what, ioe.getMessage(), ioe );
        }
        return true;
    }

    /** True when a {@link WriteRefusedException} is {@code failure} or anywhere in its cause chain. */
    static boolean causedByWriteRefusal( final Throwable failure ) {
        int depth = 0;
        for ( Throwable t = failure; t != null && depth < 32; t = t.getCause(), depth++ ) {
            if ( t instanceof WriteRefusedException ) {
                return true;
            }
        }
        return false;
    }

    /** The path the container dispatches on: decoded and normalised (no {@code ;jsessionid}, no {@code ..}). */
    private static String path( final HttpServletRequest req ) {
        final String servletPath = req.getServletPath();
        final String pathInfo = req.getPathInfo();
        return ( servletPath == null ? "" : servletPath ) + ( pathInfo == null ? "" : pathInfo );
    }

    private static boolean passes( final String path ) {
        return "/api/health".equals( path ) || "/api/health/ready".equals( path ) || "/api/health/drain".equals( path )
                || "/metrics".equals( path ) || "/admin/ha".equals( path ) || path.startsWith( "/admin/ha/" );
    }

    private static boolean refuses( final HaRole role, final String method, final String path ) {
        return switch ( role ) {
            case ACTIVE -> false;
            case STANDBY, PROMOTING -> true;
            // A departing container still accepts connections for a moment before Tomcat stops, and the proxy routes
            // to it until its next readiness check: it serves reads as a draining one does (spec D3.9).
            case DRAINING, EXITING -> canWrite( method, path );
        };
    }

    /** Requests a drain refuses and waits for: any but GET, HEAD and OPTIONS, and every co-editing request. */
    private static boolean canWrite( final String method, final String path ) {
        return path.startsWith( "/api/collab/" ) || path.equals( "/api/collab" )
                || !( "GET".equals( method ) || "HEAD".equals( method ) || "OPTIONS".equals( method ) );
    }

    private static void refuse( final HttpServletResponse response, final HaRole role ) throws IOException {
        respond( response, "standby", role );
    }

    private static void respond( final HttpServletResponse response, final String error, final HaRole role )
            throws IOException {
        response.setStatus( HttpServletResponse.SC_SERVICE_UNAVAILABLE );
        response.setHeader( "Retry-After", "5" );
        response.setContentType( "application/json" );
        response.setCharacterEncoding( StandardCharsets.UTF_8.name() );
        response.getWriter().write( "{\"error\":\"" + error + "\",\"role\":\"" + role.name().toLowerCase( Locale.ROOT ) + "\"}" );
    }
}
