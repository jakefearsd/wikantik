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
package com.wikantik.war;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Sends a request exactly as written, which an HTTP client library would refuse to, and reads the whole answer. */
final class RawHttp {

    /** @param headers as sent, in order, {@code Name: value} */
    record Answer( int status, List< String > headers, String body ) { }

    private RawHttp() {
    }

    /** Sends {@code requestLine} ("GET /x HTTP/1.1"), the headers and the body over a connection of its own. */
    static Answer send( final int port, final String requestLine, final List< String > headers, final byte[] body )
            throws IOException {
        final StringBuilder head = new StringBuilder( requestLine ).append( "\r\nHost: wiki.test\r\nConnection: close\r\n" );
        headers.forEach( h -> head.append( h ).append( "\r\n" ) );
        if ( body != null ) {
            head.append( "Content-Length: " ).append( body.length ).append( "\r\n" );
        }
        head.append( "\r\n" );
        try ( Socket socket = new Socket( "127.0.0.1", port ) ) {
            socket.setSoTimeout( 30_000 );
            final ByteArrayOutputStream request = new ByteArrayOutputStream();
            request.write( head.toString().getBytes( StandardCharsets.ISO_8859_1 ) );
            if ( body != null ) {
                request.write( body );
            }
            socket.getOutputStream().write( request.toByteArray() );
            return parse( socket.getInputStream().readAllBytes() );
        }
    }

    private static Answer parse( final byte[] raw ) throws IOException {
        final String text = new String( raw, StandardCharsets.ISO_8859_1 );
        final int end = text.indexOf( "\r\n\r\n" );
        if ( end < 0 ) {
            throw new IOException( "No complete answer: " + text );
        }
        final List< String > lines = new ArrayList<>( List.of( text.substring( 0, end ).split( "\r\n" ) ) );
        final int status = Integer.parseInt( lines.remove( 0 ).split( " " )[ 1 ] );
        final byte[] rest = java.util.Arrays.copyOfRange( raw, end + 4, raw.length );
        final boolean chunked = lines.stream().anyMatch( l -> "transfer-encoding: chunked".equalsIgnoreCase( l ) );
        return new Answer( status, lines, new String( chunked ? joined( rest ) : rest, StandardCharsets.UTF_8 ) );
    }

    /** The chunks as one; an answer cut off by the server ends with "[cut off]". */
    private static byte[] joined( final byte[] raw ) throws IOException {
        final ByteArrayInputStream in = new ByteArrayInputStream( raw );
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        while ( true ) {
            final StringBuilder size = new StringBuilder();
            for ( int c = in.read(); c != '\n' && c >= 0; c = in.read() ) {
                size.append( ( char ) c );
            }
            if ( size.toString().isBlank() ) {
                out.write( "[cut off]".getBytes( StandardCharsets.US_ASCII ) );
                return out.toByteArray();
            }
            final int length = Integer.parseInt( size.toString().trim(), 16 );
            if ( length == 0 ) {
                return out.toByteArray();
            }
            out.write( in.readNBytes( length ) );
            in.readNBytes( 2 );
        }
    }
}
