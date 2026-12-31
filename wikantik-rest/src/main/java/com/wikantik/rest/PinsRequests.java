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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.wikantik.attestation.PinReads;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What {@link PinsResource} and {@link AttestationsResource} read from a request, and the refusal of one they cannot
 * use. No refusal repeats anything the
 * request said (DPA-05).
 */
final class PinsRequests {

    private static final Logger LOG = LogManager.getLogger( PinsRequests.class );

    private static final int MAX_PINS = 500;
    /** Room for 500 pins with long names of the caller's own. */
    private static final int MAX_BODY_CHARS = 1_048_576;
    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 500;
    private static final int CANONICAL_ID_LENGTH = 26;

    private static final Pattern CURSOR = Pattern.compile( "[0-9]{1,19}" );
    private static final Pattern HASH = Pattern.compile( "v1:[0-9a-f]{64}" );
    private static final Pattern REQUIREMENT = Pattern.compile( "[A-Z][A-Z0-9]*-[0-9]+" );

    private PinsRequests() {
    }

    /** A request that is answered with an error. */
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;
        final String reason;

        Refused( final int status, final String reason, final String message ) {
            super( message, null, false, false );
            this.status = status;
            this.reason = reason;
        }

        static Refused invalid( final String field ) {
            return new Refused( HttpServletResponse.SC_BAD_REQUEST, "invalid", field + " is missing or malformed" );
        }

        static Refused pageMissing() {
            return new Refused( HttpServletResponse.SC_NOT_FOUND, "page_missing", "No such page" );
        }
    }

    /** Whether the text can be a canonical id at all: short enough for the column and storable in it. */
    static boolean usableId( final String canonicalId ) {
        return !canonicalId.isBlank() && canonicalId.length() <= CANONICAL_ID_LENGTH && canonicalId.indexOf( '\0' ) < 0;
    }

    /** The request body as an object, reading no more than {@link #MAX_BODY_CHARS} of it. */
    static JsonObject body( final HttpServletRequest req ) throws Refused, IOException {
        final StringBuilder text = new StringBuilder();
        try ( Reader reader = req.getReader() ) {
            final char[] buffer = new char[ 8192 ];
            for ( int n = reader.read( buffer ); n >= 0; n = reader.read( buffer ) ) {
                if ( text.length() + n > MAX_BODY_CHARS ) {
                    throw new Refused( HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "too_many",
                            "The request body is too large" );
                }
                text.append( buffer, 0, n );
            }
        }
        try {
            if ( JsonParser.parseString( text.toString() ) instanceof JsonObject object ) {
                return object;
            }
        } catch ( final JsonParseException e ) {
            // The parser's message can quote the request, so only its kind is logged.
            LOG.debug( "A request body is not JSON: {}", e.getClass().getSimpleName() );
        }
        throw Refused.invalid( "The request body" );
    }

    static List< PinReads.Pin > pins( final JsonObject body ) throws Refused {
        if ( !( body.get( "pins" ) instanceof JsonArray array ) ) {
            throw Refused.invalid( "pins" );
        }
        if ( array.size() > MAX_PINS ) {
            throw new Refused( HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "too_many",
                    "At most " + MAX_PINS + " pins in one call" );
        }
        final List< PinReads.Pin > pins = new ArrayList<>( array.size() );
        for ( int i = 0; i < array.size(); i++ ) {
            pins.add( pin( array.get( i ), "pins[" + i + "]" ) );
        }
        return pins;
    }

    private static PinReads.Pin pin( final JsonElement element, final String at ) throws Refused {
        if ( !( element instanceof JsonObject pin ) ) {
            throw Refused.invalid( at );
        }
        final String ref = string( pin, "ref", at );
        final String canonicalId = string( pin, "canonicalId", at );
        if ( !usableId( canonicalId ) ) {
            throw Refused.invalid( at + ".canonicalId" );
        }
        final String hash = string( pin, "hash", at );
        if ( !HASH.matcher( hash ).matches() ) {
            throw Refused.invalid( at + ".hash" );
        }
        String requirement = null;
        if ( pin.has( "requirement" ) && !pin.get( "requirement" ).isJsonNull() ) {
            requirement = string( pin, "requirement", at );
            if ( !REQUIREMENT.matcher( requirement ).matches() ) {
                throw Refused.invalid( at + ".requirement" );
            }
        }
        return new PinReads.Pin( ref, canonicalId, requirement, hash );
    }

    private static String string( final JsonObject object, final String key, final String at ) throws Refused {
        final String value = object.has( key ) && !RestJson.isMalformedString( object, key )
                ? RestJson.getJsonString( object, key ) : null;
        if ( value == null || value.isEmpty() ) {
            throw Refused.invalid( at + "." + key );
        }
        return value;
    }

    static int limit( final String raw ) throws Refused {
        return limit( raw, DEFAULT_LIMIT );
    }

    /** A {@code limit} parameter: {@code whenAbsent} without one, never more than {@link #MAX_LIMIT}. */
    static int limit( final String raw, final int whenAbsent ) throws Refused {
        if ( raw == null ) {
            return whenAbsent;
        }
        try {
            final int limit = Integer.parseInt( raw );
            if ( limit > 0 ) {
                return Math.min( limit, MAX_LIMIT );
            }
        } catch ( final NumberFormatException e ) {
            LOG.debug( "limit is not a number: {}", e.getMessage() );
        }
        throw Refused.invalid( "limit" );
    }

    /** The position a {@code since} names: the decimal number an earlier answer gave as {@code next} (DPA-13). */
    static long cursor( final String since ) throws Refused {
        if ( CURSOR.matcher( since ).matches() ) {
            try {
                return Long.parseLong( since );
            } catch ( final NumberFormatException e ) {
                LOG.debug( "since is past the largest position: {}", e.getMessage() );
            }
        }
        throw Refused.invalid( "since" );
    }
}
