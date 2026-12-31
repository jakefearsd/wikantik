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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.wikantik.attestation.AttestationKind;
import com.wikantik.attestation.AttestationWrites;
import com.wikantik.rest.PinsRequests.Refused;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The fields of a {@code POST /api/attestations} body (DPA-14). A field that is missing, too long or unusable is
 * refused by name; no refusal repeats what it held.
 */
final class AttestationRequests {

    private static final java.util.regex.Pattern USABLE_PREFIX =
            java.util.regex.Pattern.compile( "https?://[^/\\s?#@]+/\\S*" );

    private static final Logger LOG = LogManager.getLogger( AttestationRequests.class );

    private static final int MAX_NAME = 100;
    private static final int MAX_REF = 200;
    private static final int MAX_NOTE = 500;
    private static final int MAX_KEY = 100;
    private static final int MAX_PRODUCT = 100;
    private static final int MAX_ITEM = 100;
    private static final int MAX_URL = 2000;
    /** How far ahead of the wiki's clock {@code at} may be. */
    private static final Duration AHEAD = Duration.ofMinutes( 5 );

    private static final Pattern HASH = Pattern.compile( "v1:[0-9a-f]{64}" );

    private AttestationRequests() {
    }

    /** @param urlPrefixes the comma-separated starts a {@code source.url} may have; blank accepts no link */
    static AttestationWrites.Request read( final JsonObject body, final String urlPrefixes, final Instant now )
            throws Refused {
        final AttestationKind kind = AttestationKind.fromWire( required( body, "kind", "kind", MAX_NAME ) );
        if ( kind == AttestationKind.UNKNOWN ) {
            throw Refused.invalid( "kind" );
        }
        final String canonicalId = required( body, "canonicalId", "canonicalId", MAX_NAME );
        if ( !PinsRequests.usableId( canonicalId ) ) {
            throw Refused.invalid( "canonicalId" );
        }
        final boolean withdrawal = kind == AttestationKind.WITHDRAWN;
        // A withdrawal names a record and no text; the other kinds name a text and no record.
        absent( body, withdrawal ? "bodyHash" : "withdraws" );
        final String bodyHash = withdrawal ? null : required( body, "bodyHash", "bodyHash", MAX_NAME );
        if ( bodyHash != null && !HASH.matcher( bodyHash ).matches() ) {
            throw Refused.invalid( "bodyHash" );
        }
        final Long withdraws = withdrawal ? id( body, "withdraws" ) : null;
        final JsonObject by = object( body, "by" );
        final JsonObject source = object( body, "source" );
        return new AttestationWrites.Request( kind, canonicalId, bodyHash, withdraws,
                required( by, "name", "by.name", MAX_NAME ), optional( by, "ref", "by.ref", MAX_REF ),
                optional( body, "note", "note", MAX_NOTE ), at( body, now ),
                required( source, "product", "source.product", MAX_PRODUCT ),
                optional( source, "item", "source.item", MAX_ITEM ), url( source, urlPrefixes ),
                required( body, "idempotencyKey", "idempotencyKey", MAX_KEY ) );
    }

    private static Instant at( final JsonObject body, final Instant now ) throws Refused {
        try {
            final Instant at = Instant.parse( required( body, "at", "at", MAX_NAME ) );
            if ( !at.isBefore( Instant.EPOCH ) && !at.isAfter( now.plus( AHEAD ) ) ) {
                return at;
            }
        } catch ( final DateTimeParseException e ) {
            LOG.debug( "at is not an ISO-8601 time: {}", e.getClass().getSimpleName() );
        }
        throw Refused.invalid( "at" );
    }

    private static String url( final JsonObject source, final String urlPrefixes ) throws Refused {
        final String url = optional( source, "url", "source.url", MAX_URL );
        if ( url == null ) {
            return null;
        }
        if ( url.chars().anyMatch( c -> c <= ' ' ) || usablePrefixes( urlPrefixes ).stream().noneMatch( url::startsWith ) ) {
            throw Refused.invalid( "source.url" );
        }
        return url;
    }

    /**
     * The configured link prefixes that are safe to compare by "starts with": http or https, and a {@code /} after
     * the host. {@code https://work.example.com} would also admit {@code https://work.example.com.evil.test/} and
     * {@code https://work.example.com@evil.test/}, so a prefix like it is not used at all.
     */
    static List< String > usablePrefixes( final String urlPrefixes ) {
        return Arrays.stream( urlPrefixes.split( "," ) ).map( String::strip )
                .filter( p -> USABLE_PREFIX.matcher( p ).matches() ).toList();
    }

    private static boolean has( final JsonObject object, final String key ) {
        return object.has( key ) && !object.get( key ).isJsonNull();
    }

    private static void absent( final JsonObject body, final String key ) throws Refused {
        if ( has( body, key ) ) {
            throw Refused.invalid( key );
        }
    }

    private static JsonObject object( final JsonObject body, final String key ) throws Refused {
        if ( body.get( key ) instanceof JsonObject object ) {
            return object;
        }
        throw Refused.invalid( key );
    }

    private static Long id( final JsonObject body, final String key ) throws Refused {
        final JsonElement value = body.get( key );
        if ( value != null && value.isJsonPrimitive() && value.getAsString().matches( "[0-9]{1,18}" ) ) {
            return Long.parseLong( value.getAsString() );
        }
        throw Refused.invalid( key );
    }

    private static String required( final JsonObject object, final String key, final String field, final int max )
            throws Refused {
        final String value = optional( object, key, field, max );
        if ( value == null || value.isBlank() ) {
            throw Refused.invalid( field );
        }
        return value;
    }

    private static String optional( final JsonObject object, final String key, final String field, final int max )
            throws Refused {
        if ( !has( object, key ) ) {
            return null;
        }
        final String value = RestJson.isMalformedString( object, key ) ? null : RestJson.getJsonString( object, key );
        // No control character: PostgreSQL stores no NUL in text, and a line break in a name, a note or a work
        // item would forge a line wherever the record is logged or shown.
        if ( value == null || value.length() > max || value.chars().anyMatch( Character::isISOControl ) ) {
            throw Refused.invalid( field );
        }
        return value;
    }
}
