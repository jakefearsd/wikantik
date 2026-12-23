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

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What the guard refuses or repairs before the transport sees a request: body size and character set. */
class McpProtocolGuardLimitsTest {

    private static final int LIMIT = 16 * 1024 * 1024;
    private static final String CALL = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"note\":\"é\"}";

    /** Stands in for the transport and keeps the body it was given, read through both of the request's accessors. */
    private static final class Transport extends HttpServlet {
        private static final long serialVersionUID = 1L;
        private String viaStream;
        private String viaReader;
        private long length;
        private boolean destroyed;

        @Override
        protected void service( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
            viaStream = new String( req.getInputStream().readAllBytes(), StandardCharsets.UTF_8 );
            viaReader = req.getReader().readLine();
            length = req.getContentLengthLong();
            assertEquals( length, req.getContentLength() );
        }

        @Override
        public void destroy() {
            destroyed = true;
        }
    }

    private final Transport transport = new Transport();
    private final McpProtocolGuardServlet guard = new McpProtocolGuardServlet( transport );
    private final HttpServletRequest req = mock( HttpServletRequest.class );
    private final HttpServletResponse resp = mock( HttpServletResponse.class );
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws IOException {
        when( req.getMethod() ).thenReturn( "POST" );
        when( resp.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final WriteListener listener ) { }
            @Override public void write( final int b ) { out.write( b ); }
        } );
    }

    private void post( final byte[] body, final long announcedLength ) throws Exception {
        final ByteArrayInputStream in = new ByteArrayInputStream( body );
        when( req.getContentLengthLong() ).thenReturn( announcedLength );
        when( req.getInputStream() ).thenReturn( new ServletInputStream() {
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener( final ReadListener listener ) { }
            @Override public int read() { return in.read(); }
            @Override public int read( final byte[] b, final int off, final int len ) { return in.read( b, off, len ); }
        } );
        guard.service( req, resp );
    }

    private void assertRefusedAsTooLarge() {
        verify( resp ).setStatus( 413 );
        assertTrue( out.toString( StandardCharsets.UTF_8 ).contains( "Request too large" ) );
        assertNull( transport.viaStream, "the transport must not see the request" );
    }

    @Test
    void refusesABodyAnnouncedOverTheLimit() throws Exception {
        post( new byte[ 0 ], LIMIT + 1L );
        assertRefusedAsTooLarge();
    }

    @Test
    void refusesABodyOverTheLimitWhoseLengthWasNotAnnounced() throws Exception {
        post( new byte[ LIMIT + 1 ], -1 );
        assertRefusedAsTooLarge();
    }

    @Test
    void readsABodyInAnUnknownCharacterSetAsUtf8() throws Exception {
        when( req.getCharacterEncoding() ).thenReturn( "no-such-charset" );
        post( CALL.getBytes( StandardCharsets.UTF_8 ), -1 );
        assertEquals( CALL, transport.viaStream );
        assertEquals( CALL, transport.viaReader );
        assertEquals( CALL.getBytes( StandardCharsets.UTF_8 ).length, transport.length );
    }

    @Test
    void startsAndStopsTheTransportWithItself() throws Exception {
        final ServletConfig config = mock( ServletConfig.class );
        guard.init( config );
        assertEquals( config, transport.getServletConfig() );
        guard.destroy();
        assertTrue( transport.destroyed );
    }
}
