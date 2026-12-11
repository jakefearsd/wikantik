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

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Fronts the SDK's streamable-HTTP transport servlet and closes two protocol-level gaps the SDK leaves open:
 * <ul>
 *   <li>A request whose {@code params} (or a {@code tools/call}'s {@code arguments}) is not a JSON object is
 *       answered with a JSON-RPC {@code -32602} error. The SDK answers such a request with HTTP 200 and an empty
 *       event stream, so the client waits forever.</li>
 *   <li>A 4xx/5xx reply from the SDK serialises the {@code McpError} exception itself, stack trace and all, into
 *       the body. Those bodies are rewritten to a bare JSON-RPC error envelope.</li>
 * </ul>
 * Successful (2xx) replies, including long-lived event streams, pass straight through unbuffered.
 */
public final class McpProtocolGuardServlet extends HttpServlet {

    private static final Logger LOG = LogManager.getLogger( McpProtocolGuardServlet.class );
    private static final int MAX_REQUEST_BYTES = 16 * 1024 * 1024;
    static final int INVALID_REQUEST = -32600;
    static final int INVALID_PARAMS = -32602;

    private final HttpServlet delegate;

    public McpProtocolGuardServlet( final HttpServlet delegate ) {
        this.delegate = delegate;
    }

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        delegate.init( config );
    }

    @Override
    public void destroy() {
        delegate.destroy();
        super.destroy();
    }

    @Override
    protected void service( final HttpServletRequest req, final HttpServletResponse resp )
            throws ServletException, IOException {
        HttpServletRequest request = req;
        if ( "POST".equalsIgnoreCase( req.getMethod() ) ) {
            if ( req.getContentLengthLong() > MAX_REQUEST_BYTES ) {
                LOG.debug( "MCP request refused: announced body of {} bytes exceeds {}", req.getContentLengthLong(),
                        MAX_REQUEST_BYTES );
                writeError( resp, 413, INVALID_REQUEST, "Request too large", null );
                return;
            }
            final byte[] body = req.getInputStream().readNBytes( MAX_REQUEST_BYTES + 1 );
            if ( body.length > MAX_REQUEST_BYTES ) {
                LOG.debug( "MCP request refused: body exceeds {} bytes", MAX_REQUEST_BYTES );
                writeError( resp, 413, INVALID_REQUEST, "Request too large", null );
                return;
            }
            final String text = new String( body, charsetOf( req ) );
            final String problem = paramsProblem( text );
            if ( problem != null ) {
                LOG.debug( "MCP request refused with -32602: {}", problem );
                writeError( resp, 200, INVALID_PARAMS, problem, idOf( text ) );
                return;
            }
            request = new ReplayRequest( req, body, text );
        }
        final SanitizingResponse response = new SanitizingResponse( resp );
        try {
            delegate.service( request, response );
        } finally {
            response.finish( replyId( request ), req );
        }
    }

    /** The id of a POSTed request that expects a reply (and the marker that it does), else null. */
    private static JsonElement replyId( final HttpServletRequest request ) {
        if ( !( request instanceof ReplayRequest replay ) ) {
            return null;
        }
        final JsonObject msg = parseObject( replay.text );
        if ( msg == null || !msg.has( "method" ) || !msg.has( "id" ) ) {
            return null;
        }
        final JsonElement id = msg.get( "id" );
        return id.isJsonPrimitive() ? id : JsonNull.INSTANCE;
    }

    private static Charset charsetOf( final HttpServletRequest req ) {
        try {
            final String enc = req.getCharacterEncoding();
            return enc == null ? StandardCharsets.UTF_8 : Charset.forName( enc );
        } catch ( final IllegalArgumentException e ) {
            LOG.warn( "Unsupported request charset '{}'; reading the MCP body as UTF-8: {}",
                    req.getCharacterEncoding(), e.getMessage() );
            return StandardCharsets.UTF_8;
        }
    }

    /** A message for the first non-object {@code params}/{@code arguments} on a request, or null if none. */
    static String paramsProblem( final String body ) {
        final JsonObject msg = parseObject( body );
        if ( msg == null || !msg.has( "id" ) || !msg.has( "method" ) ) {
            return null;   // not a request that expects a reply: leave it to the SDK
        }
        final JsonElement params = msg.get( "params" );
        if ( params == null || params.isJsonNull() ) {
            return null;
        }
        if ( !params.isJsonObject() ) {
            return "Invalid params: params must be an object";
        }
        final JsonObject p = params.getAsJsonObject();
        final JsonElement meta = p.get( "_meta" );
        if ( meta != null && !meta.isJsonNull() && !meta.isJsonObject() ) {
            return "Invalid params: _meta must be an object";
        }
        final JsonElement method = msg.get( "method" );
        final String m = method.isJsonPrimitive() ? method.getAsString() : "";
        if ( "tools/call".equals( m ) || "prompts/get".equals( m ) ) {
            final JsonElement name = p.get( "name" );
            if ( name != null && !name.isJsonNull()
                    && !( name.isJsonPrimitive() && name.getAsJsonPrimitive().isString() ) ) {
                return "Invalid params: name must be a string";
            }
        }
        if ( "tools/call".equals( m ) ) {
            final JsonElement args = p.get( "arguments" );
            if ( args != null && !args.isJsonNull() && !args.isJsonObject() ) {
                return "Invalid params: arguments must be an object";
            }
        }
        return null;
    }

    private static JsonObject parseObject( final String body ) {
        try {
            final JsonElement root = JsonParser.parseString( body );
            return root.isJsonObject() ? root.getAsJsonObject() : null;
        } catch ( final RuntimeException e ) {
            LOG.debug( "MCP request body is not parseable JSON; the transport will reject it: {}", e.getMessage() );
            return null;
        }
    }

    private static JsonElement idOf( final String body ) {
        final JsonObject msg = parseObject( body );
        final JsonElement id = msg == null ? null : msg.get( "id" );
        return id != null && id.isJsonPrimitive() ? id : null;
    }

    private static String envelope( final int code, final String message, final JsonElement id ) {
        final JsonObject err = new JsonObject();
        err.addProperty( "code", code );
        err.addProperty( "message", message );
        final JsonObject out = new JsonObject();
        out.addProperty( "jsonrpc", "2.0" );
        out.add( "id", id == null ? JsonNull.INSTANCE : id );
        out.add( "error", err );
        return out.toString();
    }

    private static void writeError( final HttpServletResponse resp, final int status, final int code,
                                    final String message, final JsonElement id ) throws IOException {
        final byte[] bytes = envelope( code, message, id ).getBytes( StandardCharsets.UTF_8 );
        resp.setStatus( status );
        resp.setContentType( "application/json" );
        resp.setCharacterEncoding( "UTF-8" );
        resp.setContentLength( bytes.length );
        resp.getOutputStream().write( bytes );
    }

    /**
     * What to send in place of an error body from the SDK: the body itself when it is already a clean JSON-RPC
     * envelope (or empty), otherwise a bare envelope carrying only the SDK's error code and a vetted message.
     */
    static String sanitizeErrorBody( final int status, final String body ) {
        if ( body == null || body.isBlank() ) {
            return body;
        }
        final JsonObject obj = parseObject( body );
        if ( obj != null && obj.get( "error" ) instanceof JsonObject && !obj.has( "stackTrace" ) ) {
            return body;
        }
        int code = INVALID_REQUEST;
        String message = status == 404 ? "Session not found" : "Invalid request";
        if ( obj != null && obj.get( "jsonRpcError" ) instanceof JsonObject rpc ) {
            final JsonElement c = rpc.get( "code" );
            if ( c != null && c.isJsonPrimitive() && c.getAsJsonPrimitive().isNumber() ) {
                code = c.getAsInt();
            }
            final JsonElement m = rpc.get( "message" );
            if ( m != null && m.isJsonPrimitive() && m.getAsString().length() < 200
                    && !m.getAsString().contains( "Exception" ) && !m.getAsString().contains( "$" ) ) {
                message = m.getAsString();
            }
        }
        LOG.debug( "MCP transport error body (status {}) replaced by a bare JSON-RPC error", status );
        return envelope( code, message, null );
    }

    /** Replays an already-consumed request body. */
    private static final class ReplayRequest extends HttpServletRequestWrapper {
        private final byte[] body;
        private final String text;

        ReplayRequest( final HttpServletRequest request, final byte[] body, final String text ) {
            super( request );
            this.body = body;
            this.text = text;
        }

        @Override
        public ServletInputStream getInputStream() {
            final ByteArrayInputStream in = new ByteArrayInputStream( body );
            return new ServletInputStream() {
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener( final ReadListener listener ) {
                    throw new UnsupportedOperationException( "blocking reads only" );
                }
                @Override public int read() { return in.read(); }
                @Override public int read( final byte[] b, final int off, final int len ) { return in.read( b, off, len ); }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader( new InputStreamReader( getInputStream(), charsetOf( this ) ) );
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }

    /** Streams 2xx replies through untouched; buffers 4xx/5xx replies so {@link #finish} can rewrite them. */
    private static final class SanitizingResponse extends HttpServletResponseWrapper {
        private final HttpServletResponse real;
        private int status = HttpServletResponse.SC_OK;
        private ByteArrayOutputStream buffer;
        private boolean decided;
        private ServletOutputStream stream;
        private PrintWriter writer;

        SanitizingResponse( final HttpServletResponse response ) {
            super( response );
            this.real = response;
        }

        @Override
        public void setStatus( final int sc ) {
            status = sc;
            super.setStatus( sc );
        }

        /** The container writes its own error page; record the status and mark the reply as made. */
        @Override
        public void sendError( final int sc ) throws IOException {
            status = sc;
            decided = true;
            super.sendError( sc );
        }

        @Override
        public void sendError( final int sc, final String msg ) throws IOException {
            status = sc;
            decided = true;
            super.sendError( sc, msg );
        }

        @Override
        public ServletOutputStream getOutputStream() {
            if ( stream == null ) {
                stream = new ServletOutputStream() {
                    @Override public boolean isReady() { return true; }
                    @Override public void setWriteListener( final WriteListener listener ) {
                        throw new UnsupportedOperationException( "blocking writes only" );
                    }
                    @Override public void write( final int b ) throws IOException {
                        write( new byte[] { ( byte ) b }, 0, 1 );
                    }
                    @Override public void write( final byte[] b, final int off, final int len ) throws IOException {
                        decide();
                        if ( buffer != null ) {
                            buffer.write( b, off, len );
                        } else {
                            real.getOutputStream().write( b, off, len );
                        }
                    }
                    @Override public void flush() throws IOException {
                        if ( decided && buffer == null ) {
                            real.getOutputStream().flush();
                        }
                    }
                };
            }
            return stream;
        }

        @Override
        public PrintWriter getWriter() {
            if ( writer == null ) {
                final String enc = getCharacterEncoding();
                writer = new PrintWriter( new OutputStreamWriter( getOutputStream(),
                        enc == null ? StandardCharsets.UTF_8 : Charset.forName( enc ) ) );
            }
            return writer;
        }

        @Override
        public void flushBuffer() throws IOException {
            if ( writer != null ) {
                writer.flush();
            }
            if ( buffer == null ) {
                real.flushBuffer();
            }
        }

        private void decide() {
            if ( !decided ) {
                decided = true;
                if ( status >= 400 ) {
                    buffer = new ByteArrayOutputStream();
                }
            }
        }

        void finish( final JsonElement replyId, final HttpServletRequest incoming ) throws IOException {
            if ( writer != null ) {
                writer.flush();
            }
            if ( buffer == null ) {
                // A request that expects a reply must never get 200 and nothing: the client would wait forever.
                // (Skipped while an async reply is still pending, and once anything was written or committed.)
                if ( replyId != null && !decided && status == HttpServletResponse.SC_OK && !incoming.isAsyncStarted()
                        && !real.isCommitted() ) {
                    LOG.warn( "MCP transport answered a request with an empty 200; replying with a JSON-RPC error" );
                    writeError( real, HttpServletResponse.SC_OK, -32603, "Internal error: no reply produced",
                            replyId.isJsonNull() ? null : replyId );
                }
                return;
            }
            final String original = buffer.toString( StandardCharsets.UTF_8 );
            final String clean = sanitizeErrorBody( status, original );
            final byte[] bytes = clean.getBytes( StandardCharsets.UTF_8 );
            if ( !clean.equals( original ) ) {
                real.setContentType( "application/json" );
                real.setCharacterEncoding( "UTF-8" );
            }
            real.setContentLength( bytes.length );
            real.getOutputStream().write( bytes );
        }
    }
}
