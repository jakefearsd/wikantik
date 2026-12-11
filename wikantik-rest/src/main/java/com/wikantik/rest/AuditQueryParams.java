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

import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.audit.AuditQuery;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Instant;
import java.util.Locale;

/** Parses and validates the {@code /admin/audit} query parameters. */
final class AuditQueryParams {

    private static final Logger LOG = LogManager.getLogger( AuditQueryParams.class );
    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;

    private AuditQueryParams() {
    }

    /** Signals a validated-but-invalid query parameter; caught once in {@code AdminAuditResource.doList} to send the 400. */
    static final class BadAuditQueryException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        BadAuditQueryException( final String message ) { super( message ); }
    }

    /** Parses and validates every {@code /admin/audit} query parameter. Throws {@link BadAuditQueryException}
     *  (carrying the exact 400 message) on the first invalid one. */
    static AuditQuery parse( final HttpServletRequest request ) {
        final String actor     = noNul( "actor", request.getParameter( "actor" ) );
        final String eventType = noNul( "eventType", request.getParameter( "eventType" ) );
        final String target    = noNul( "target", request.getParameter( "target" ) );

        final AuditCategory cat = parseCategory( request.getParameter( "category" ) );
        final AuditOutcome out = parseOutcome( request.getParameter( "outcome" ) );
        final Instant fromInstant = parseInstantParam( "from", request.getParameter( "from" ) );
        final Instant toInstant = parseInstantParam( "to", request.getParameter( "to" ) );
        final int limit = parseLimit( request.getParameter( "limit" ) );
        final long beforeSeq = parseBeforeSeq( request.getParameter( "beforeSeq" ) );

        return new AuditQuery( actor, cat, eventType, target, fromInstant, toInstant, out, limit, beforeSeq );
    }

    /** PostgreSQL cannot hold 0x00 in text: a NUL in a text filter is a 400, not a 500 from the query. */
    private static String noNul( final String label, final String value ) {
        if ( value != null && value.indexOf( '\u0000' ) >= 0 ) {
            throw new BadAuditQueryException( "'" + label + "' must not contain NUL characters" );
        }
        return value;
    }

    private static AuditCategory parseCategory( final String category ) {
        if ( category == null || category.isBlank() ) return null;
        try {
            return AuditCategory.valueOf( category.toUpperCase( Locale.ROOT ) );
        } catch ( final IllegalArgumentException e ) {
            throw new BadAuditQueryException( "Unknown category: " + category );
        }
    }

    private static AuditOutcome parseOutcome( final String outcome ) {
        if ( outcome == null || outcome.isBlank() ) return null;
        try {
            return AuditOutcome.valueOf( outcome.toUpperCase( Locale.ROOT ) );
        } catch ( final IllegalArgumentException e ) {
            throw new BadAuditQueryException( "Unknown outcome: " + outcome );
        }
    }

    private static Instant parseInstantParam( final String label, final String value ) {
        if ( value == null || value.isBlank() ) return null;
        try {
            return Instant.parse( value );
        } catch ( final Exception e ) {
            throw new BadAuditQueryException( "Invalid '" + label + "' timestamp: " + value );
        }
    }

    private static int parseLimit( final String limitRaw ) {
        int limit = DEFAULT_LIMIT;
        if ( limitRaw != null && !limitRaw.isBlank() ) {
            try {
                limit = Integer.parseInt( limitRaw.trim() );
            } catch ( final NumberFormatException e ) {
                LOG.warn( "Invalid 'limit' query parameter '{}', using default {}", limitRaw, DEFAULT_LIMIT );
            }
        }
        return Math.min( Math.max( 1, limit ), MAX_LIMIT );
    }

    private static long parseBeforeSeq( final String beforeSeqRaw ) {
        if ( beforeSeqRaw == null || beforeSeqRaw.isBlank() ) return Long.MAX_VALUE;
        try {
            return Long.parseLong( beforeSeqRaw.trim() );
        } catch ( final NumberFormatException e ) {
            throw new BadAuditQueryException( "Invalid 'beforeSeq': " + beforeSeqRaw );
        }
    }
}
