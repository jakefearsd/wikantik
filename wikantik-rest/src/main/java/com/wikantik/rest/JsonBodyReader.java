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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;

/** Bounded reading and parsing of a JSON request body, for {@link RestJson}. */
final class JsonBodyReader {

    private static final Logger LOG = LogManager.getLogger( JsonBodyReader.class );

    private JsonBodyReader() {
    }

    /**
     * Reads at most {@code maxChars} of the body and parses it as an object; a blank body is an empty object when
     * {@code blankIsEmpty}. Null once a 413 or 400 has been sent.
     */
    static JsonObject parseBounded( final HttpServletRequest request, final HttpServletResponse response,
                                    final long maxChars, final boolean blankIsEmpty ) throws IOException {
        final String text = readBounded( request, response, maxChars );
        if ( text == null ) {
            return null;
        }
        return blankIsEmpty && text.isBlank() ? new JsonObject() : parseObject( text, request, response );
    }

    /** The body as text, at most {@code maxChars}; null once a 413 has been sent. */
    static String readBounded( final HttpServletRequest request, final HttpServletResponse response,
                                       final long maxChars ) throws IOException {
        final StringBuilder sb = new StringBuilder();
        try ( BufferedReader reader = request.getReader() ) {
            if ( reader == null ) {
                return "";   // no body stream at all (a container always gives one; a test double may not)
            }
            final char[] buf = new char[ 8192 ];
            int n;
            while ( ( n = reader.read( buf, 0, ( int ) Math.min( buf.length, maxChars + 1 - sb.length() ) ) ) > 0 ) {
                sb.append( buf, 0, n );
                if ( sb.length() > maxChars ) {
                    LOG.warn( "Rejecting a JSON body over {} characters for {}", maxChars, request.getRequestURI() );
                    RestJson.sendError( response, 413, "Request body is limited to " + maxChars + " characters" );
                    return null;
                }
            }
        }
        return sb.toString();
    }

    static JsonObject parseObject( final String text, final HttpServletRequest request,
                                           final HttpServletResponse response ) throws IOException {
        try {
            return JsonParser.parseString( text ).getAsJsonObject();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Rejecting malformed JSON body for {}: {}", request.getRequestURI(), e.getMessage() );
            RestJson.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid JSON body: " + RestJson.sanitizeParseError( e.getMessage() ) );
            return null;
        }
    }
}
