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

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.wikantik.api.observability.LatencyBuckets;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Servlet filter that records HTTP request duration using a Micrometer Timer.
 * Produces the {@code http.server.requests} metric with tags for method, URI pattern, and status.
 *
 * <p>URI paths are normalized to replace dynamic segments with placeholders to avoid
 * high-cardinality metrics (e.g., {@code /api/pages/MainPage} becomes {@code /api/pages/{page}}).</p>
 */
public class RequestMetricsFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( RequestMetricsFilter.class );

    private static final Pattern WIKI_PAGE = Pattern.compile( "^/wiki/.+" );
    private static final Pattern API_RESOURCE = Pattern.compile( "^/api/[^/]+/.+" );
    private static final Pattern ADMIN_RESOURCE = Pattern.compile( "^/admin/[^/]+/.+" );

    /** Most distinct untemplated URI tag values admitted before the rest collapse to {@code OTHER}. */
    static final int MAX_UNTEMPLATED_URIS = 100;
    static final String URI_NOT_FOUND = "NOT_FOUND";
    static final String URI_OTHER = "OTHER";

    /** Untemplated URI values admitted so far; bounds series cardinality against scanners. */
    private final Set< String > admittedUris = ConcurrentHashMap.newKeySet();

    @Override
    public void init( final FilterConfig filterConfig ) throws ServletException {
        // no initialization needed — registry comes from ServletContext at request time
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        final MeterRegistry registry =
                (MeterRegistry) request.getServletContext().getAttribute( MetricsServlet.REGISTRY_ATTR );

        if ( registry == null ) {
            // Metrics not yet initialized; pass through without timing
            chain.doFilter( request, response );
            return;
        }

        final HttpServletRequest httpRequest = (HttpServletRequest) request;
        final HttpServletResponse httpResponse = (HttpServletResponse) response;
        final long startNanos = System.nanoTime();

        boolean asyncRegistered = false;
        try {
            chain.doFilter( request, response );
            if ( request.isAsyncStarted() ) {
                asyncRegistered = recordOnAsyncCompletion( request, registry, httpRequest, httpResponse, startNanos );
            }
        } finally {
            if ( !asyncRegistered ) {
                record( registry, httpRequest, httpResponse, startNanos );
            }
        }
    }

    /**
     * Registers a listener that records the latency when the async request completes.
     * Returns {@code false} — the caller then records synchronously — when the container
     * refuses the listener (IllegalStateException: the async cycle already completed).
     */
    private boolean recordOnAsyncCompletion( final ServletRequest request, final MeterRegistry registry,
                                                    final HttpServletRequest httpRequest,
                                                    final HttpServletResponse httpResponse, final long startNanos ) {
        try {
            // The request outlives this call (long-poll): record when it actually completes.
            request.getAsyncContext().addListener( new AsyncListener() {
                @Override public void onComplete( final AsyncEvent event ) {
                    record( registry, httpRequest, httpResponse, startNanos );
                }
                @Override public void onTimeout( final AsyncEvent event ) {
                    // the container follows a timeout with onComplete; recorded there
                }
                @Override public void onError( final AsyncEvent event ) {
                    // the container follows an error with onComplete; recorded there
                }
                @Override public void onStartAsync( final AsyncEvent event ) {
                    event.getAsyncContext().addListener( this );
                }
            } );
            return true;
        } catch ( final IllegalStateException e ) {
            LOG.warn( "Could not register the async metrics listener for {} {} — recording the latency now: {}",
                    httpRequest.getMethod(), httpRequest.getRequestURI(), e.getMessage() );
            return false;
        }
    }

    private void record( final MeterRegistry registry, final HttpServletRequest httpRequest,
                                final HttpServletResponse httpResponse, final long startNanos ) {
        final long durationNanos = System.nanoTime() - startNanos;
        final String raw = httpRequest.getRequestURI();
        final String normalized = normalizeUri( raw );
        final String uri = boundUri( raw, normalized, httpResponse.getStatus() );
        Timer.builder( "http.server.requests" )
                .tag( "method", httpRequest.getMethod() )
                .tag( "uri", uri )
                .tag( "status", String.valueOf( httpResponse.getStatus() ) )
                .serviceLevelObjectives( LatencyBuckets.slo() )
                .register( registry )
                .record( durationNanos, TimeUnit.NANOSECONDS );
    }

    /**
     * Bounds the {@code uri} tag: a templated value passes through; an untemplated one becomes
     * {@code NOT_FOUND} on a 404, and otherwise is admitted only while fewer than
     * {@link #MAX_UNTEMPLATED_URIS} distinct values exist, then {@code OTHER}.
     */
    private String boundUri( final String raw, final String normalized, final int status ) {
        if ( raw == null || !normalized.equals( raw ) ) {
            return normalized;
        }
        if ( status == HttpServletResponse.SC_NOT_FOUND ) {
            return URI_NOT_FOUND;
        }
        if ( admittedUris.contains( normalized ) ) {
            return normalized;
        }
        synchronized ( admittedUris ) {
            if ( admittedUris.contains( normalized ) || admittedUris.size() < MAX_UNTEMPLATED_URIS ) {
                admittedUris.add( normalized );
                return normalized;
            }
        }
        return URI_OTHER;
    }

    @Override
    public void destroy() {
        // no cleanup needed
    }

    /**
     * Normalizes a URI by replacing dynamic path segments with placeholders.
     * This prevents high-cardinality metrics from page names and resource IDs.
     *
     * <p>Examples:</p>
     * <ul>
     *   <li>{@code /wiki/MainPage} → {@code /wiki/{page}}</li>
     *   <li>{@code /api/pages/TestPage} → {@code /api/pages/{id}}</li>
     *   <li>{@code /api/search} → {@code /api/search} (unchanged)</li>
     * </ul>
     */
    static String normalizeUri( final String uri ) {
        if ( uri == null ) {
            return "unknown";
        }
        if ( WIKI_PAGE.matcher( uri ).matches() ) {
            return "/wiki/{page}";
        }
        if ( API_RESOURCE.matcher( uri ).matches() ) {
            // /api/pages/Something → /api/pages/{id}
            final int secondSlash = uri.indexOf( '/', 5 ); // after "/api/"
            if ( secondSlash > 0 ) {
                final String base = uri.substring( 0, secondSlash );
                return base + "/{id}";
            }
        }
        if ( ADMIN_RESOURCE.matcher( uri ).matches() ) {
            final int secondSlash = uri.indexOf( '/', 8 ); // after "/admin/"
            if ( secondSlash > 0 ) {
                final String base = uri.substring( 0, secondSlash );
                return base + "/{id}";
            }
        }
        return uri;
    }

}
