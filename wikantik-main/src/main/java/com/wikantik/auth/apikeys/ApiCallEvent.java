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
package com.wikantik.auth.apikeys;

import com.wikantik.audit.RequestContextKeys;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.ThreadContext;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The {@code api_called} event (SA-114): one line for each HTTP request made with a known API key that changes
 * something, refusals included, after the answer is known. A read writes none (SA-127). An MCP endpoint writes {@code mcp_tool_called} instead. Fields ride the thread
 * context so the production JSON layout writes them as top-level keys. Never holds a token, a body, a query value or
 * the path as sent.
 */
public final class ApiCallEvent {

    /** Logger name the plane filters on. */
    public static final String LOGGER_NAME = "com.wikantik.events.api";

    private static final Logger EVENTS = LogManager.getLogger( LOGGER_NAME );
    private static final Logger LOG = LogManager.getLogger( ApiCallEvent.class );
    private static final int MAX_USER_AGENT = 256;

    private static final List< String > READS = Arrays.asList( "GET", "HEAD", "OPTIONS" );

    private ApiCallEvent() {
    }

    /** What answers the request. */
    @FunctionalInterface
    public interface Answer {
        void run() throws IOException, ServletException;
    }

    /** What follows {@code prefix} in the request's path, for telling routes apart; empty when it is not under it. */
    public static String pathAfter( final HttpServletRequest request, final String prefix ) {
        final String path = String.valueOf( request.getRequestURI() );
        final int at = path.indexOf( prefix );
        return at < 0 ? "" : path.substring( at + prefix.length() );
    }

    /**
     * Runs {@code answer} and logs the call, also when it throws; a read is not logged.
     *
     * @param caller the key the request came with
     * @param route  the request's route as a pattern, such as {@code /tools/page/{name}}
     */
    public static void around( final ApiKeyService.Record caller, final Function< HttpServletRequest, String > route,
                               final HttpServletRequest request, final HttpServletResponse response, final Answer answer )
            throws IOException, ServletException {
        if ( READS.contains( request.getMethod() ) ) {
            answer.run();
            return;
        }
        final long start = System.nanoTime();
        boolean answered = false;
        try {
            answer.run();
            answered = true;
        } finally {
            // The container writes the 500 for an exception only after the filters.
            emit( caller, route.apply( request ), request.getMethod(),
                    answered ? response.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR, System.nanoTime() - start );
        }
    }

    private static void emit( final ApiKeyService.Record caller, final String route, final String method, final int status,
                              final long nanos ) {
        final Map< String, String > fields = CallerFields.of( caller );
        fields.put( "event.action", "api_called" );
        fields.put( "event.outcome", status < HttpServletResponse.SC_BAD_REQUEST ? "success" : "failure" );
        fields.put( "event.duration", Long.toString( nanos ) );
        fields.put( RequestContextKeys.METHOD, method );
        fields.put( "http.route", route );
        fields.put( "http.response.status_code", Integer.toString( status ) );

        final Map< String, String > request = ThreadContext.getImmutableContext();
        final String userAgent = request.getOrDefault( RequestContextKeys.USER_AGENT, "" );
        if ( !userAgent.isEmpty() ) {
            fields.put( RequestContextKeys.USER_AGENT, userAgent.substring( 0, Math.min( MAX_USER_AGENT, userAgent.length() ) ) );
        }
        try {
            // The request's own fields stay, but for the path as sent, which may hold a key.
            ThreadContext.removeAll( List.of( RequestContextKeys.URI, RequestContextKeys.USER_AGENT ) );
            ThreadContext.putAll( fields );
            EVENTS.info( "api called" );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not emit api_called for {}: {}", route, e.getClass().getSimpleName(), e );
        } finally {
            ThreadContext.clearMap();
            ThreadContext.putAll( request );
        }
    }
}
