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
import java.util.Map;

/**
 * Static JSON/request helper bodies shared by {@link RestServletBase} (whose {@code protected}
 * instance methods delegate here) and by servlet-adjacent helper classes in sub-packages — e.g.
 * helper classes — that cannot reach {@code protected}
 * members declared on {@code RestServletBase} because they neither share its package nor extend
 * it. Before this class existed, that second call site kept its own hand-maintained "verbatim
 * copy" of each method body; the two implementations could silently drift apart. Extracting the
 * logic here gives both call sites exactly one implementation.
 * <p>
 * Uses {@link RestServletBase#GSON} directly (this class lives in the same package, so the
 * {@code protected} field is visible) rather than constructing a second {@code Gson} instance —
 * this guarantees byte-identical JSON serialization at both call sites.
 */
public final class RestJson {

    private static final Logger LOG = LogManager.getLogger( RestJson.class );

    private RestJson() {
    }

    /**
     * Serializes an object to JSON and writes it to the response.
     *
     * @param response the HTTP response
     * @param object   the object to serialize
     * @throws IOException if writing fails
     */
    public static void sendJson( final HttpServletResponse response, final Object object ) throws IOException {
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );
        response.getWriter().write( RestServletBase.GSON.toJson( object ) );
    }

    /**
     * The legacy {@code {"error":"..."}} body with {@code message} safely JSON-encoded, for endpoints whose
     * error shape predates {@link #sendError}. Never build this by string concatenation: the message often
     * carries request-derived text.
     *
     * @param message the error text; any characters are encoded
     * @return the JSON body
     */
    public static String errorBody( final String message ) {
        final JsonObject body = new JsonObject();
        body.addProperty( "error", message );
        return body.toString();
    }

    /** Like {@link #sendJson} but keeps explicit JSON nulls in {@code tree} (the default Gson drops them). */
    static void sendJsonKeepingNulls( final HttpServletResponse response, final com.google.gson.JsonElement tree )
            throws IOException {
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );
        response.getWriter().write( RestServletBase.GSON.newBuilder().serializeNulls().create().toJson( tree ) );
    }

    /** Compact Gson that keeps nulls: the shape the admin status endpoints have always emitted. */
    private static final com.google.gson.Gson NULL_KEEPING_GSON = new com.google.gson.GsonBuilder().serializeNulls().create();

    /**
     * Sets {@code status} and writes {@code payload} as compact JSON, keeping {@code null}-valued fields so clients
     * can rely on a stable shape.
     *
     * @throws IOException if writing fails
     */
    static void sendJsonKeepingNulls( final HttpServletResponse response, final int status, final Object payload )
            throws IOException {
        response.setStatus( status );
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );
        response.getWriter().write( NULL_KEEPING_GSON.toJson( payload ) );
    }

    /**
     * Sends a JSON error response.
     *
     * @param response the HTTP response
     * @param status   the HTTP status code
     * @param message  the error message
     * @throws IOException if writing fails
     */
    public static void sendError( final HttpServletResponse response, final int status, final String message )
            throws IOException {
        response.setStatus( status );
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );
        // a LinkedHashMap, not Map.of: a null message (e.g. Exception.getMessage()) is dropped rather than throwing
        final Map< String, Object > body = new java.util.LinkedHashMap<>();
        body.put( "error", true );
        body.put( "status", status );
        body.put( "message", message );
        response.getWriter().write( RestServletBase.GSON.toJson( body ) );
    }

    /**
     * Sends a JSON error response with a machine-readable {@code reason} beside the usual envelope.
     *
     * @param response the HTTP response
     * @param status   the HTTP status code
     * @param message  the error message
     * @param reason   the machine-readable reason
     * @throws IOException if writing fails
     */
    public static void sendError( final HttpServletResponse response, final int status, final String message,
                                  final String reason ) throws IOException {
        response.setStatus( status );
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );
        // a LinkedHashMap, not Map.of: a null message is dropped rather than throwing; a null reason is "unknown"
        final Map< String, Object > body = new java.util.LinkedHashMap<>();
        body.put( "error", true );
        body.put( "status", status );
        body.put( "message", message );
        body.put( "reason", reason == null ? "unknown" : reason );
        response.getWriter().write( RestServletBase.GSON.toJson( body ) );
    }

    /**
     * Convenience for sending a 404 Not Found error.
     *
     * @param response the HTTP response
     * @param message  the error message
     * @throws IOException if writing fails
     */
    public static void sendNotFound( final HttpServletResponse response, final String message ) throws IOException {
        sendError( response, HttpServletResponse.SC_NOT_FOUND, message );
    }

    /**
     * Sends the error for a refused display name: {@code 409} when it collides with another account (a login or display
     * name already in use), {@code 400} for malformed or reserved input.
     */
    public static void sendNameViolation( final HttpServletResponse response,
            final com.wikantik.auth.ProfileNameRules.NameViolation violation ) throws IOException {
        sendError( response, violation.isConflict() ? HttpServletResponse.SC_CONFLICT : HttpServletResponse.SC_BAD_REQUEST,
                violation.message() );
    }

    /**
     * Parses the JSON body from the request. On parse failure, sends a 400 error
     * (including the parser exception message so clients can debug malformed
     * payloads) and returns {@code null}.
     *
     * @param request  the HTTP request
     * @param response the HTTP response (used to send 400 on failure)
     * @return the parsed {@link JsonObject}, or {@code null} if parsing failed
     * @throws IOException if writing the error response fails
     */
    public static JsonObject parseJsonBody( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        try ( BufferedReader reader = request.getReader() ) {
            return JsonParser.parseReader( reader ).getAsJsonObject();
        } catch ( final Exception e ) {
            // D23: do not echo the raw GSON parser message — it can include URLs to the
            // GSON troubleshooting docs and class names that leak the parser library to
            // API consumers. Log the full cause server-side and return a sanitized
            // human-readable summary.
            LOG.warn( "Rejecting malformed JSON body for {}: {}", request.getRequestURI(), e.getMessage() );
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Invalid JSON body: " + sanitizeParseError( e.getMessage() ) );
            return null;
        }
    }

    /**
     * {@link #parseJsonBody(HttpServletRequest, HttpServletResponse)}, reading no more than {@code maxChars} characters
     * of the body whatever its {@code Content-Length} says — a chunked request carries none: a longer body is refused
     * with a 413 once {@code maxChars + 1} characters are in, the rest never read.
     *
     * @return the parsed object, or {@code null} once a 413 or 400 has been sent
     */
    public static JsonObject parseJsonBody( final HttpServletRequest request, final HttpServletResponse response,
                                            final long maxChars ) throws IOException {
        final String text = readBounded( request, response, maxChars );
        return text == null ? null : parseObject( text, request, response );
    }

    /**
     * {@link #parseJsonBody(HttpServletRequest, HttpServletResponse, long)} for a route whose body is optional: an
     * absent or blank body (whatever its {@code Content-Length} says, chunked included) is an empty object.
     *
     * @return the parsed object, an empty object for no body, or {@code null} once a 413 or 400 has been sent
     */
    public static JsonObject parseOptionalJsonBody( final HttpServletRequest request,
                                                    final HttpServletResponse response, final long maxChars )
            throws IOException {
        final String text = readBounded( request, response, maxChars );
        if ( text == null ) {
            return null;
        }
        return text.isBlank() ? new JsonObject() : parseObject( text, request, response );
    }

    /** The body as text, at most {@code maxChars}; null once a 413 has been sent. */
    private static String readBounded( final HttpServletRequest request, final HttpServletResponse response,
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
                    sendError( response, 413, "Request body is limited to " + maxChars + " characters" );
                    return null;
                }
            }
        }
        return sb.toString();
    }

    private static JsonObject parseObject( final String text, final HttpServletRequest request,
                                           final HttpServletResponse response ) throws IOException {
        try {
            return JsonParser.parseString( text ).getAsJsonObject();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Rejecting malformed JSON body for {}: {}", request.getRequestURI(), e.getMessage() );
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid JSON body: " + sanitizeParseError( e.getMessage() ) );
            return null;
        }
    }

    /**
     * D23: returns a short, library-neutral description of the parser failure. Strips
     * any URLs (e.g. links to GSON's documentation) and Java class names, so the
     * client never sees that we use GSON.
     */
    public static String sanitizeParseError( final String raw ) {
        if ( raw == null || raw.isEmpty() ) {
            return "could not parse body as JSON object";
        }
        // Drop URL fragments
        String s = raw.replaceAll( "https?://\\S+", "" );
        // Drop fully-qualified class names (com.google.gson.x.y) and com/google/gson references
        s = s.replaceAll( "(?i)gson", "" );
        s = s.replaceAll( "[A-Za-z][A-Za-z0-9_]*\\.[A-Za-z][A-Za-z0-9_.]*Exception", "parse error" );
        // Trim trailing whitespace, collapse runs
        s = s.replaceAll( "\\s+", " " ).trim();
        if ( s.isEmpty() ) {
            return "could not parse body as JSON object";
        }
        return s;
    }

    /**
     * Returns a string value from a {@link JsonObject}, or {@code null} if the
     * key is absent, JSON null, or a non-primitive value (object/array). Guarding
     * on {@code isJsonPrimitive} (rather than only {@code !isJsonNull}) keeps
     * {@code getAsString()} from throwing {@code UnsupportedOperationException} on
     * a JSON object/array — which otherwise surfaces as a 500 instead of a 400.
     */
    public static String getJsonString( final JsonObject obj, final String key ) {
        if ( obj.has( key ) && obj.get( key ).isJsonPrimitive() ) {
            return obj.get( key ).getAsString();
        }
        return null;
    }

    /**
     * Returns an int from a {@link JsonObject}, or {@code def} if the key is
     * absent, JSON null, or not a parseable number. Never throws on malformed
     * input (a non-numeric or non-primitive value yields {@code def} rather than
     * a 500).
     */
    public static int getJsonInt( final JsonObject obj, final String key, final int def ) {
        if ( obj.has( key ) && obj.get( key ).isJsonPrimitive() ) {
            try {
                return obj.get( key ).getAsInt();
            } catch ( final NumberFormatException e ) {
                // Client-supplied JSON; the default is the documented fallback.
                LOG.debug( "JSON field '{}' is not an int; using default {}: {}", key, def, e.getMessage() );
                return def;
            }
        }
        return def;
    }

    /**
     * True when {@code key} is present but is not a JSON integer that fits an {@code int} (a string, {@code null}, an
     * object, a fraction or an out-of-range number). An absent key is not malformed.
     */
    public static boolean isMalformedInt( final JsonObject obj, final String key ) {
        if ( !obj.has( key ) ) {
            return false;
        }
        final com.google.gson.JsonElement e = obj.get( key );
        if ( !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() ) {
            return true;
        }
        try {
            new java.math.BigDecimal( e.getAsString() ).intValueExact();
            return false;
        } catch ( final ArithmeticException | NumberFormatException ex ) {
            // Client-supplied JSON; the caller turns "malformed" into a 400.
            LOG.debug( "JSON field '{}' is not an int that fits: {}", key, ex.getMessage() );
            return true;
        }
    }

    /** True when {@code key} is present, not JSON null, and not a JSON boolean (e.g. {@code "yes"}, {@code 1}). */
    public static boolean isMalformedBoolean( final JsonObject obj, final String key ) {
        if ( !obj.has( key ) || obj.get( key ).isJsonNull() ) {
            return false;
        }
        final com.google.gson.JsonElement e = obj.get( key );
        return !( e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() );
    }

    /** True when {@code key} is present, not JSON null, and not a JSON string. */
    public static boolean isMalformedString( final JsonObject obj, final String key ) {
        if ( !obj.has( key ) || obj.get( key ).isJsonNull() ) {
            return false;
        }
        final com.google.gson.JsonElement e = obj.get( key );
        return !( e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() );
    }

    /**
     * Returns a double from a {@link JsonObject}, or {@code def} if the key is
     * absent, JSON null, or not a parseable number. Never throws on malformed input.
     */
    public static double getJsonDouble( final JsonObject obj, final String key, final double def ) {
        if ( obj.has( key ) && obj.get( key ).isJsonPrimitive() ) {
            try {
                return obj.get( key ).getAsDouble();
            } catch ( final NumberFormatException e ) {
                // Client-supplied JSON; the default is the documented fallback.
                LOG.debug( "JSON field '{}' is not a double; using default {}: {}", key, def, e.getMessage() );
                return def;
            }
        }
        return def;
    }

    /**
     * Parses an integer request parameter, returning a default if the parameter
     * is absent or not a valid integer.
     *
     * @param request      the HTTP request
     * @param paramName    the parameter name
     * @param defaultValue the value to return if the parameter is missing or invalid
     * @return the parsed integer or the default
     */
    public static int parseIntParam( final HttpServletRequest request, final String paramName, final int defaultValue ) {
        final String value = request.getParameter( paramName );
        if ( value == null ) {
            return defaultValue;
        }
        try {
            return Integer.parseInt( value );
        } catch ( final NumberFormatException e ) {
            // Client-supplied parameter; falling back to the default is the documented behaviour.
            LOG.debug( "'{}' is not an integer; using default {}: {}", value, defaultValue, e.getMessage() );
            return defaultValue;
        }
    }

}
