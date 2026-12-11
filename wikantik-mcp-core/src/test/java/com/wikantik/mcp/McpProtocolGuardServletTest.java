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
    private io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider provider;

    @BeforeEach
    void setUp() {
        final ServletContext context = mock( ServletContext.class );
        final ServletRegistration.Dynamic registration = mock( ServletRegistration.Dynamic.class );
        when( context.addServlet( anyString(), any( Servlet.class ) ) ).thenReturn( registration );
        provider = McpEndpointBootstrapper.builder().logTag( "T" ).endpointPath( "/test-mcp" )
                .filterName( "f" ).servletName( "s" ).engine( mock( Engine.class ) ).build()
                .registerTransport( context );
        McpServer.sync( provider ).serverInfo( new McpSchema.Implementation( "t", "T", "1" ) ).build();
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

    private Reply post( final String body, final String sessionId ) throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        when( req.getRequestURI() ).thenReturn( "/test-mcp" );
        when( req.getMethod() ).thenReturn( "POST" );
        when( req.getContentType() ).thenReturn( "application/json" );
        when( req.getHeader( "Accept" ) ).thenReturn( "application/json, text/event-stream" );
        when( req.getHeader( "mcp-session-id" ) ).thenReturn( sessionId );
        final byte[] bytes = body.getBytes( StandardCharsets.UTF_8 );
        when( req.getInputStream() ).thenReturn( new jakarta.servlet.ServletInputStream() {
            private final ByteArrayInputStream in = new ByteArrayInputStream( bytes );
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener( final jakarta.servlet.ReadListener l ) { }
            @Override public int read() { return in.read(); }
        } );
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final int[] status = { 200 };
        doAnswer( i -> { status[ 0 ] = i.getArgument( 0 ); return null; } ).when( resp ).setStatus( anyInt() );
        when( resp.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final WriteListener l ) { }
            @Override public void write( final int b ) { out.write( b ); }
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
}
