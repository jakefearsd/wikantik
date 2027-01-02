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

import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.testing.LogCapture;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.ThreadContext;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The {@code api_called} event (SA-114): its fields are a contract other products query. */
class ApiCallEventTest {

    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";

    private final HttpServletRequest request = mock( HttpServletRequest.class );
    private final HttpServletResponse response = mock( HttpServletResponse.class );

    private static ApiKeyService.Record key( final String label ) {
        return new ApiKeyService.Record( 17, "the-hash", "alice", label, Scope.TOOLS, Instant.now(), "admin", null, null, null, false, null );
    }

    /** What the request correlation filter has put in the log context before any key filter runs. */
    @BeforeEach
    void aRequestInProgress() {
        ThreadContext.put( "trace.id", TRACE );
        ThreadContext.put( "url.path", "/tools/page/SecretPlans" );
        ThreadContext.put( "user_agent.original", "deploy/1.0" );
        when( request.getMethod() ).thenReturn( "POST" );
        when( response.getStatus() ).thenReturn( 200 );
    }

    @AfterEach
    void clear() {
        ThreadContext.clearAll();
    }

    private interface Action {
        void run() throws Exception;
    }

    private static List< LogEvent > events( final Action action ) throws Exception {
        try ( LogCapture log = new LogCapture( ApiCallEvent.LOGGER_NAME, Level.INFO ) ) {
            action.run();
            return log.events();
        }
    }

    private Map< String, String > called( final ApiKeyService.Record by ) throws Exception {
        final List< LogEvent > out = events( () -> ApiCallEvent.around( by, r -> "/tools/page/{name}", request, response, () -> { } ) );
        assertEquals( 1, out.size() );
        assertEquals( "api called", out.get( 0 ).getMessage().getFormattedMessage() );
        return out.get( 0 ).getContextData().toMap();
    }

    @Test
    void theEventNamesTheCallerTheRouteAndTheTrace() throws Exception {
        final Map< String, String > e = called( key( "deploy script" ) );
        assertEquals( "api_called", e.get( "event.action" ) );
        assertEquals( "success", e.get( "event.outcome" ) );
        assertTrue( Long.parseLong( e.get( "event.duration" ) ) > 0 );
        assertEquals( "POST", e.get( "http.request.method" ) );
        assertEquals( "/tools/page/{name}", e.get( "http.route" ) );
        assertEquals( "200", e.get( "http.response.status_code" ) );
        assertEquals( "agent", e.get( "caller.kind" ) );
        assertEquals( "17", e.get( "caller.id" ) );
        assertEquals( "deploy script", e.get( "caller.name" ) );
        assertEquals( "alice", e.get( "caller.owner" ) );
        assertEquals( "deploy/1.0", e.get( "user_agent.original" ) );
        assertEquals( TRACE, e.get( "trace.id" ) );
    }

    /** SA-127: who changed what is worth a line; who read what would be most of the log. */
    @ParameterizedTest
    @ValueSource( strings = { "GET", "HEAD", "OPTIONS" } )
    void aReadIsAnsweredAndNotLogged( final String method ) throws Exception {
        when( request.getMethod() ).thenReturn( method );
        final boolean[] answered = { false };
        assertEquals( List.of(), events( () -> ApiCallEvent.around( key( "k" ), r -> "/x", request, response, () -> answered[ 0 ] = true ) ) );
        assertTrue( answered[ 0 ] );
    }

    @ParameterizedTest
    @ValueSource( strings = { "POST", "PUT", "PATCH", "DELETE" } )
    void everyOtherMethodIsLogged( final String method ) throws Exception {
        when( request.getMethod() ).thenReturn( method );
        assertEquals( method, called( key( "k" ) ).get( "http.request.method" ) );
    }

    @Test
    void thePathAsSentAndTheKeysHashAreNotInIt() throws Exception {
        final Map< String, String > e = called( key( "k" ) );
        assertFalse( e.containsKey( "url.path" ), e.toString() );
        assertFalse( e.toString().contains( "SecretPlans" ) || e.toString().contains( "the-hash" ), e.toString() );
        assertEquals( "/tools/page/SecretPlans", ThreadContext.get( "url.path" ), "the rest of the request still logs its path" );
        assertEquals( Set.of( "trace.id", "url.path", "user_agent.original" ), ThreadContext.getContext().keySet() );
    }

    @Test
    void aBlankLabelAndAMissingUserAgentAreLeftOut() throws Exception {
        ThreadContext.put( "user_agent.original", "" );
        final Map< String, String > e = called( key( " " ) );
        assertFalse( e.containsKey( "caller.name" ) || e.containsKey( "user_agent.original" ), e.toString() );
    }

    @Test
    void aLongUserAgentIsCutTo256Characters() throws Exception {
        ThreadContext.put( "user_agent.original", "u".repeat( 300 ) );
        assertEquals( 256, called( key( "k" ) ).get( "user_agent.original" ).length() );
        assertEquals( 300, ThreadContext.get( "user_agent.original" ).length() );
    }

    @Test
    void statusFourHundredAndAboveIsAFailure() throws Exception {
        when( response.getStatus() ).thenReturn( 399 );
        assertEquals( "success", called( key( "k" ) ).get( "event.outcome" ) );
        when( response.getStatus() ).thenReturn( 400 );
        assertEquals( "failure", called( key( "k" ) ).get( "event.outcome" ) );
    }

    /** The container turns an exception into a 500 after the filters, so the response still says 200 here. */
    @Test
    void anExceptionIsLoggedAsA500AndRethrown() throws Exception {
        final List< LogEvent > out = events( () -> assertThrows( ServletException.class,
                () -> ApiCallEvent.around( key( "k" ), r -> "/x", request, response, () -> {
                    throw new ServletException( "boom" );
                } ) ) );
        assertEquals( "500", out.get( 0 ).getContextData().getValue( "http.response.status_code" ) );
        assertEquals( "failure", out.get( 0 ).getContextData().getValue( "event.outcome" ) );
    }

    // --- which requests of a guarded surface write it

    private static final class Guard extends AbstractApiAccessFilter {
        private final boolean logsCalls;

        Guard( final ApiKeyService keys, final String cidrs, final boolean logsCalls, final boolean admits ) {
            super( new Surface( "Test", "test.access", Scope.TOOLS, Outcome.Denied.of( 503, "{}" ), "{}" ), cidrs, false,
                    client -> admits, keys );
            this.logsCalls = logsCalls;
        }

        @Override
        protected String route( final HttpServletRequest request ) {
            return logsCalls ? "/test" : null;
        }
    }

    private List< LogEvent > through( final boolean logsCalls, final boolean admits, final String cidrs, final Scope scope )
            throws Exception {
        final ApiKeyService keys = mock( ApiKeyService.class );
        when( keys.verify( "wkk_x" ) ).thenReturn( java.util.Optional.ofNullable( scope == null ? null
                : new ApiKeyService.Record( 17, "h", "alice", "k", scope, Instant.now(), "admin", null, null, null, false, null ) ) );
        when( request.getHeader( "Authorization" ) ).thenReturn( "Bearer wkk_x" );
        when( request.getRemoteAddr() ).thenReturn( "10.0.0.1" );
        when( response.getWriter() ).thenReturn( new java.io.PrintWriter( new java.io.StringWriter() ) );
        org.mockito.Mockito.doAnswer( i -> {
            when( response.getStatus() ).thenReturn( i.< Integer >getArgument( 0 ) );
            return null;
        } ).when( response ).setStatus( org.mockito.ArgumentMatchers.anyInt() );
        return events( () -> new Guard( keys, cidrs, logsCalls, admits ).doFilter( request, response, mock( FilterChain.class ) ) );
    }

    private static String status( final List< LogEvent > out ) {
        assertEquals( 1, out.size(), out.toString() );
        return out.get( 0 ).getContextData().getValue( "http.response.status_code" );
    }

    @Test
    void aKeyThatIsKnownIsLoggedAlsoWhenItIsRefused() throws Exception {
        assertEquals( "200", status( through( true, true, "", Scope.TOOLS ) ) );
        assertEquals( "403", status( through( true, true, "", Scope.MCP_READ ) ) );
        assertEquals( "429", status( through( true, false, "", Scope.TOOLS ) ) );
    }

    @Test
    void aSurfaceThatWritesItsOwnEventAndACallWithoutAKnownKeyWriteNone() throws Exception {
        assertEquals( List.of(), through( false, true, "", Scope.TOOLS ), "MCP writes mcp_tool_called" );
        assertEquals( List.of(), through( true, true, "", null ), "nobody to name" );
        assertEquals( List.of(), through( true, true, "10.0.0.0/8", null ), "let in by its address" );
    }
}
