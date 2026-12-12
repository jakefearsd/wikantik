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
import com.google.gson.JsonParser;
import com.wikantik.api.core.Engine;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.Servlet;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Bug hunt E6 / E7: the guard in front of the SDK transport, exercised against the real transport. */
class McpProtocolGuardServletTest {

    private HttpServlet guard;
    private volatile String duringTool;
    private volatile ByteArrayOutputStream currentOut;
    private volatile int flushes;
    private volatile String sessionOut;
    private io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider provider;

    @BeforeEach
    void setUp() {
        final ServletContext context = mock( ServletContext.class );
        final ServletRegistration.Dynamic registration = mock( ServletRegistration.Dynamic.class );
        when( context.addServlet( anyString(), any( Servlet.class ) ) ).thenReturn( registration );
        provider = McpEndpointBootstrapper.builder().logTag( "T" ).endpointPath( "/test-mcp" )
                .filterName( "f" ).servletName( "s" ).engine( mock( Engine.class ) ).build()
                .registerTransport( context );
        final McpSchema.Tool tool = McpSchema.Tool.builder().name( "t" )
                .inputSchema( new McpSchema.JsonSchema( "object", java.util.Map.of(), java.util.List.of(), null, null, null ) )
                .build();
        McpServer.sync( provider ).serverInfo( new McpSchema.Implementation( "t", "T", "1" ) )
                .capabilities( McpSchema.ServerCapabilities.builder().tools( true ).logging().build() )
                .toolCall( tool, ( ex, r ) -> {
                    ex.loggingNotification( McpSchema.LoggingMessageNotification.builder()
                            .level( McpSchema.LoggingLevel.EMERGENCY ).data( "progress-1" ).build() );
                    synchronized ( this ) {
                        duringTool = "bytes=" + currentOut.size() + " flushes=" + flushes;
                    }
                    return McpSchema.CallToolResult.builder().content( java.util.List.of( new McpSchema.TextContent( "ok" ) ) ).build();
                } )
                .build();
        final ArgumentCaptor< Servlet > servlet = ArgumentCaptor.forClass( Servlet.class );
        verify( context ).addServlet( anyString(), servlet.capture() );
        guard = ( HttpServlet ) servlet.getValue();
    }

    @AfterEach
    void tearDown() {
        provider.closeGracefully().block();
        SdkSessionSweepers.disposeAll();
    }

    private record Reply( int status, String body ) { }

    private static final String ACCEPT = "application/json, text/event-stream";

    private Reply post( final String body, final String sessionId ) throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        when( req.getRequestURI() ).thenReturn( "/test-mcp" );
        when( req.getMethod() ).thenReturn( "POST" );
        when( req.getContentType() ).thenReturn( "application/json" );
        when( req.getHeader( "Accept" ) ).thenReturn( ACCEPT );
        when( req.getHeader( "mcp-session-id" ) ).thenReturn( sessionId );
        when( req.getHeader( "Mcp-Session-Id" ) ).thenReturn( sessionId );
        final byte[] bytes = body.getBytes( StandardCharsets.UTF_8 );
        when( req.getInputStream() ).thenReturn( new jakarta.servlet.ServletInputStream() {
            private final ByteArrayInputStream in = new ByteArrayInputStream( bytes );
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener( final jakarta.servlet.ReadListener l ) { }
            @Override public int read() { return in.read(); }
        } );
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        currentOut = out;
        flushes = 0;
        sessionOut = null;
        when( req.getHeaderNames() ).thenReturn( java.util.Collections.emptyEnumeration() );
        when( req.startAsync() ).thenReturn( mock( jakarta.servlet.AsyncContext.class ) );
        doAnswer( i -> { if ( "mcp-session-id".equalsIgnoreCase( i.getArgument( 0 ) ) ) { sessionOut = i.getArgument( 1 ); } return null; } )
                .when( resp ).setHeader( anyString(), anyString() );
        final int[] status = { 200 };
        doAnswer( i -> { status[ 0 ] = i.getArgument( 0 ); return null; } ).when( resp ).setStatus( anyInt() );
        when( resp.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final WriteListener l ) { }
            @Override public void write( final int b ) { synchronized ( out ) { out.write( b ); } }
            @Override public void write( final byte[] b, final int o, final int l ) { synchronized ( out ) { out.write( b, o, l ); } }
            @Override public void flush() { flushes++; }
        } );
        when( resp.getWriter() ).thenReturn( new PrintWriter( new java.io.OutputStreamWriter( out, StandardCharsets.UTF_8 ), true ) );
        guard.service( req, resp );
        return new Reply( status[ 0 ], out.toString( StandardCharsets.UTF_8 ) );
    }

    @Test
    void missingSessionIdAnswersABareJsonRpcErrorWithoutAStackTrace() throws Exception {
        final Reply r = post( "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", null );
        assertTrue( r.status() >= 400, r.toString() );
        assertFalse( r.body().contains( "stackTrace" ), r.body() );
        assertFalse( r.body().contains( "className" ), r.body() );
        final JsonObject err = JsonParser.parseString( r.body() ).getAsJsonObject().getAsJsonObject( "error" );
        assertTrue( err.has( "code" ) && err.has( "message" ), r.body() );
        assertTrue( r.body().length() < 500, r.body() );
    }

    @Test
    void invalidJsonAnswersABareJsonRpcErrorWithoutJavaClassNames() throws Exception {
        final Reply r = post( "{not json", null );
        assertTrue( r.status() >= 400, r.toString() );
        assertFalse( r.body().contains( "stackTrace" ), r.body() );
        assertFalse( r.body().contains( "databind" ), r.body() );
    }

    @Test
    void nonObjectArgumentsAreRefusedWithInvalidParams() throws Exception {
        for ( final String args : new String[] { "[]", "\"x\"", "5" } ) {
            final Reply r = post( "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":"
                    + "{\"name\":\"get_ontology\",\"arguments\":" + args + "}}", "whatever" );
            final JsonObject o = JsonParser.parseString( r.body() ).getAsJsonObject();
            assertEquals( -32602, o.getAsJsonObject( "error" ).get( "code" ).getAsInt(), r.body() );
            assertEquals( 4, o.get( "id" ).getAsInt(), r.body() );
        }
    }

    @Test
    void nonObjectParamsAreRefusedWithInvalidParams() throws Exception {
        final Reply r = post( "{\"jsonrpc\":\"2.0\",\"id\":\"abc\",\"method\":\"tools/call\",\"params\":[]}", "whatever" );
        final JsonObject o = JsonParser.parseString( r.body() ).getAsJsonObject();
        assertEquals( -32602, o.getAsJsonObject( "error" ).get( "code" ).getAsInt(), r.body() );
        assertEquals( "abc", o.get( "id" ).getAsString() );
    }

    @Test
    void paramsProblemIgnoresWellFormedAndNonRequestMessages() {
        assertEquals( null, McpProtocolGuardServlet.paramsProblem(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"x\",\"arguments\":null}}" ) );
        assertEquals( null, McpProtocolGuardServlet.paramsProblem(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"x\"}}" ) );
        assertEquals( null, McpProtocolGuardServlet.paramsProblem(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":[]}" ) );
        assertEquals( null, McpProtocolGuardServlet.paramsProblem( "[1,2]" ) );
    }

    private String openSession() throws Exception {
        post( "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\","
                + "\"capabilities\":{},\"clientInfo\":{\"name\":\"c\",\"version\":\"1\"}}}", null );
        final String sid = sessionOut;
        assertTrue( sid != null, "initialize must issue a session id" );
        post( "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", sid );
        return sid;
    }

    @Test
    void malformedNameOrMetaOnALiveSessionIsInvalidParamsNotAnEmptyReply() throws Exception {
        final String sid = openSession();
        int id = 100;
        for ( final String p : new String[] { "{\"name\":[\"t\"]}", "{\"name\":true}",
                "{\"name\":\"t\",\"arguments\":{},\"_meta\":5}", "{\"name\":\"t\",\"arguments\":{},\"_meta\":\"x\"}" } ) {
            final Reply r = post( "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":" + p + "}", sid );
            assertFalse( r.body().isBlank() && r.status() == 200, "empty reply for " + p );
            assertEquals( -32602, JsonParser.parseString( r.body() ).getAsJsonObject()
                    .getAsJsonObject( "error" ).get( "code" ).getAsInt(), r.body() );
            assertEquals( id, JsonParser.parseString( r.body() ).getAsJsonObject().get( "id" ).getAsInt() );
            id++;
        }
    }

    /** BH-A18: one POST parses its JSON body once, not once per question the guard asks of it. */
    @Test
    void aPostedBodyIsParsedOnce() throws Exception {
        final HttpServlet ok = new HttpServlet() {
            @Override protected void service( final HttpServletRequest q, final HttpServletResponse p ) {
                p.setStatus( 200 );
            }
        };
        guard = new McpProtocolGuardServlet( ok );
        final long before = McpMessageRules.PARSE_COUNT.get();
        post( "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":{\"name\":\"t\",\"arguments\":{}}}", "s" );
        assertEquals( 1, McpMessageRules.PARSE_COUNT.get() - before );
    }

    @Test
    void aRequestTheTransportAnswersWithAnEmptyBodyGetsAJsonRpcError() throws Exception {
        final HttpServlet silent = new HttpServlet() {
            @Override protected void service( final HttpServletRequest q, final HttpServletResponse p ) {
                p.setStatus( 200 );
            }
        };
        guard = new McpProtocolGuardServlet( silent );
        final Reply r = post( "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"ping\"}", "s" );
        final JsonObject o = JsonParser.parseString( r.body() ).getAsJsonObject();
        assertEquals( 9, o.get( "id" ).getAsInt(), r.body() );
        assertTrue( o.has( "error" ), r.body() );
        // a notification expects no reply: stay silent
        assertEquals( "", post( "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "s" ).body() );
    }

    @Test
    void successfulStreamsPassThroughAlreadyFlushedBeforeTheCallFinishes() throws Exception {
        final String sid = openSession();
        final Reply r = post( "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"t\",\"arguments\":{}}}", sid );
        assertEquals( 200, r.status() );
        assertTrue( r.body().contains( "progress-1" ) && r.body().contains( "\"ok\"" ), r.body() );
        assertFalse( r.body().contains( "\"error\"" ), r.body() );
        final String during = duringTool;
        assertTrue( during != null && !during.startsWith( "bytes=0 " ) && !during.endsWith( "flushes=0" ),
                "the notification must already be on the wire, flushed, while the tool runs: " + during );
    }

    @Test
    void anAnnouncedOversizeBodyIs413WithoutReadingIt() throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        when( req.getMethod() ).thenReturn( "POST" );
        when( req.getContentLengthLong() ).thenReturn( 64L * 1024 * 1024 );
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        when( resp.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final WriteListener l ) { }
            @Override public void write( final int b ) { out.write( b ); }
        } );
        guard.service( req, resp );
        verify( resp ).setStatus( 413 );
        verify( req, org.mockito.Mockito.never() ).getInputStream();
        assertTrue( out.toString( StandardCharsets.UTF_8 ).contains( "-32600" ) );
    }

    @Test
    void aTransportSendErrorOnAnIdPostIsNotOverwrittenByTheEmptyReplyFallback() throws Exception {
        final HttpServlet failing = new HttpServlet() {
            @Override protected void service( final HttpServletRequest q, final HttpServletResponse p ) throws java.io.IOException {
                p.sendError( 503 );
            }
        };
        guard = new McpProtocolGuardServlet( failing );
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        when( req.getMethod() ).thenReturn( "POST" );
        final byte[] bytes = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ping\"}".getBytes( StandardCharsets.UTF_8 );
        when( req.getInputStream() ).thenReturn( new jakarta.servlet.ServletInputStream() {
            private final ByteArrayInputStream in = new ByteArrayInputStream( bytes );
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener( final jakarta.servlet.ReadListener l ) { }
            @Override public int read() { return in.read(); }
        } );
        guard.service( req, resp );
        verify( resp ).sendError( 503 );
        verify( resp, org.mockito.Mockito.never() ).setStatus( 200 );
        verify( resp, org.mockito.Mockito.never() ).getOutputStream();
    }
}
