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
package com.wikantik.mcp;

import com.google.gson.JsonObject;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.mcp.tools.McpTool;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.ReadListener;
import jakarta.servlet.Servlet;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who called and in which trace, on the event of a tool call that came in over HTTP (SA-114). The SDK runs the tool on
 * another thread than the request's, so this drives the real transport: on the request's own thread it would pass
 * without anything being carried over.
 */
class McpCallContextTest {

    private static final String SESSION_ID = "Mcp-Session-Id";
    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final ApiKeyService.Record KEY = new ApiKeyService.Record( 17, "the-hash", "alice", "laptop agent",
            ApiKeyService.Scope.MCP_READ, Instant.now(), "admin", null, null, null, false, null );

    private final AtomicReference< String > session = new AtomicReference<>();
    private final AtomicReference< Thread > toolThread = new AtomicReference<>();
    private final AtomicReference< String > traceInTool = new AtomicReference<>();
    private HttpServletStreamableServerTransportProvider transport;
    private McpSyncServer server;

    @BeforeEach
    void aServerWithOneTool() {
        final ServletContext context = mock( ServletContext.class );
        when( context.addServlet( anyString(), any( Servlet.class ) ) ).thenReturn( mock( ServletRegistration.Dynamic.class ) );
        transport = McpEndpointBootstrapper.builder().logTag( "Test" ).endpointPath( "/test-mcp" ).filterName( "f" )
                .servletName( "s" ).engine( mock( Engine.class ) ).build().registerTransport( context );
        final McpTool tool = mock( McpTool.class );
        when( tool.name() ).thenReturn( "echo" );
        server = McpServer.sync( transport ).serverInfo( new McpSchema.Implementation( "t", "T", "1" ) )
                .capabilities( McpSchema.ServerCapabilities.builder().tools( true ).build() )
                .toolCall( McpSchema.Tool.builder( "echo", Map.of( "type", "object" ) ).description( "d" ).build(),
                        ( exchange, request ) -> AuditedToolCall.run( "Test", "knowledge", tool, exchange, null, () -> {
                            toolThread.set( Thread.currentThread() );
                            traceInTool.set( ThreadContext.get( "trace.id" ) );
                            return McpSchema.CallToolResult.builder().addTextContent( "x" ).build();
                        } ) )
                .build();
    }

    @AfterEach
    void stop() {
        server.close();
        SdkSessionSweepers.disposeAll();
        ThreadContext.clearAll();
    }

    private void post( final ApiKeyService.Record key, final String body ) throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        when( req.getRequestURI() ).thenReturn( "/test-mcp" );
        when( req.getMethod() ).thenReturn( "POST" );
        when( req.getContentType() ).thenReturn( "application/json" );
        when( req.getHeader( argThat( "Accept"::equalsIgnoreCase ) ) ).thenReturn( "application/json, text/event-stream" );
        when( req.getHeader( argThat( SESSION_ID::equalsIgnoreCase ) ) ).thenReturn( session.get() );
        when( req.getInputStream() ).thenReturn( stream( body ) );
        when( req.startAsync() ).thenReturn( mock( AsyncContext.class ) );
        when( req.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) ).thenReturn( key );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        final StringWriter answer = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( answer ) );
        doAnswer( i -> {
            session.set( i.getArgument( 1 ) );
            return null;
        } ).when( resp ).setHeader( argThat( SESSION_ID::equalsIgnoreCase ), any() );
        transport.service( req, resp );
        assertFalse( answer.toString().contains( "\"error\"" ) || answer.toString().contains( "\"code\"" ), answer.toString() );
    }

    private static ServletInputStream stream( final String body ) {
        final ByteArrayInputStream in = new ByteArrayInputStream( body.getBytes( StandardCharsets.UTF_8 ) );
        return new ServletInputStream() {
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener( final ReadListener listener ) { }
            @Override public int read() { return in.read(); }
        };
    }

    private JsonObject callTool( final ApiKeyService.Record key ) throws Exception {
        post( key, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\","
                + "\"capabilities\":{},\"clientInfo\":{\"name\":\"somebody-else\",\"version\":\"1\"}}}" );
        post( key, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}" );
        final List< JsonObject > out = McpCallEventTest.rendered( () -> {
            try {
                post( key, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{}}}" );
            } catch ( final Exception e ) {
                throw new IllegalStateException( e );
            }
        } );
        assertEquals( 1, out.size(), out.toString() );
        assertNotEquals( Thread.currentThread(), toolThread.get(), "the SDK now runs tools on the request's thread: this test proves nothing" );
        return out.get( 0 );
    }

    private static String str( final JsonObject o, final String key ) {
        return o.has( key ) ? o.get( key ).getAsString() : null;
    }

    @Test
    void theEventNamesTheKeyAndTheRequestsTrace() throws Exception {
        ThreadContext.put( "trace.id", TRACE );
        final JsonObject e = callTool( KEY );
        assertEquals( TRACE, str( e, "trace.id" ) );
        assertEquals( TRACE, traceInTool.get(), "every line the tool logs, and every call it makes, belongs to the trace" );
        assertEquals( "agent", str( e, "caller.kind" ) );
        assertEquals( "17", str( e, "caller.id" ) );
        assertEquals( "laptop agent", str( e, "caller.name" ) );
        assertEquals( "alice", str( e, "caller.owner" ) );
        assertEquals( "somebody-else", str( e, "mcp.client.name" ), "what the client calls itself stays beside it" );
        assertFalse( e.toString().contains( "the-hash" ), e.toString() );
    }

    @Test
    void aCallLetInWithNoCredentialHasTheKindNone() throws Exception {
        ThreadContext.put( "trace.id", TRACE );
        final JsonObject e = callTool( null );
        assertEquals( "none", str( e, "caller.kind" ) );
        assertNull( str( e, "caller.id" ) );
        assertEquals( TRACE, str( e, "trace.id" ) );
    }

    @Test
    void aCallWithNoTraceInScopeGetsOne() throws Exception {
        assertTrue( str( callTool( KEY ), "trace.id" ).matches( "[0-9a-f]{32}" ) );
    }
}
