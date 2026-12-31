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
import com.wikantik.attestation.ApprovedText;
import com.wikantik.attestation.AttestationAdmin;
import com.wikantik.attestation.AttestationFilter;
import com.wikantik.attestation.AttestationKind;
import com.wikantik.rest.PinsRequests.Refused;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Locale;

/** The parameters of the calls under {@code /admin/attestations}; an unusable one is refused by name. */
final class AdminAttestationRequests {

    private static final int DEFAULT_LIMIT = 50;

    private AdminAttestationRequests() {
    }

    /** The list call's filters and window (DPA-40). */
    static AttestationAdmin.Query query( final HttpServletRequest req ) throws Refused {
        return new AttestationAdmin.Query(
                new AttestationFilter( text( req, "page" ), kind( text( req, "kind" ) ), text( req, "product" ) ),
                orphaned( text( req, "orphaned" ) ), textStatus( text( req, "textStatus" ) ),
                PinsRequests.limit( req.getParameter( "limit" ), DEFAULT_LIMIT ), offset( req.getParameter( "offset" ) ) );
    }

    static String canonicalId( final String raw ) throws Refused {
        if ( raw == null || !PinsRequests.usableId( raw ) ) {
            throw Refused.invalid( "canonicalId" );
        }
        return raw;
    }

    /** The required note of a release (DPA-41), under the same limits as a call's note. */
    static String releaseNote( final JsonObject body ) throws Refused {
        return AttestationRequests.required( body, "note", "note", AttestationRequests.MAX_NOTE );
    }

    /** The optional note of a delete, or null. */
    static String deleteNote( final String note ) throws Refused {
        if ( note != null && ( note.length() > AttestationRequests.MAX_NOTE
                || note.chars().anyMatch( Character::isISOControl ) ) ) {
            throw Refused.invalid( "note" );
        }
        return note == null || note.isBlank() ? null : note;
    }

    /** A filter parameter, or null when it is absent or blank. */
    private static String text( final HttpServletRequest req, final String name ) throws Refused {
        final String value = req.getParameter( name );
        if ( value == null || value.isBlank() ) {
            return null;
        }
        if ( value.indexOf( '\0' ) >= 0 ) {
            throw Refused.invalid( name );
        }
        return value.strip();
    }

    private static long offset( final String raw ) throws Refused {
        if ( raw == null ) {
            return 0;
        }
        if ( raw.matches( "[0-9]{1,18}" ) ) {
            return Long.parseLong( raw );
        }
        throw Refused.invalid( "offset" );
    }

    private static AttestationKind kind( final String raw ) throws Refused {
        if ( raw == null ) {
            return null;
        }
        final AttestationKind kind = AttestationKind.fromWire( raw );
        if ( kind == AttestationKind.UNKNOWN ) {
            throw Refused.invalid( "kind" );
        }
        return kind;
    }

    private static Boolean orphaned( final String raw ) throws Refused {
        if ( raw == null ) {
            return null;
        }
        if ( "true".equals( raw ) || "false".equals( raw ) ) {
            return Boolean.valueOf( raw );
        }
        throw Refused.invalid( "orphaned" );
    }

    private static ApprovedText.TextStatus textStatus( final String raw ) throws Refused {
        if ( raw == null ) {
            return null;
        }
        for ( final ApprovedText.TextStatus status : ApprovedText.TextStatus.values() ) {
            if ( status.wire().equals( raw.toLowerCase( Locale.ROOT ) ) ) {
                return status;
            }
        }
        throw Refused.invalid( "textStatus" );
    }
}
