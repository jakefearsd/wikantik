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

import com.wikantik.api.core.Engine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.util.regex.Pattern;

/**
 * The CORS header policy of {@link RestServletBase}, held apart so the servlet base carries only request plumbing.
 *
 * <p>Invariant: an {@code Origin} is echoed only when it passes {@link #isSafeHeaderValue} and matches an entry of
 * {@link RestServletBase#PROP_ALLOWED_ORIGINS}; {@code Access-Control-Allow-Credentials} is never set.</p>
 */
final class RestCors {

    private RestCors() {
    }

    /**
     * Applies the CORS headers for one request; a no-op when {@code crossOriginAllowed} is false.
     *
     * @param engineSource supplies the engine whose properties hold the allow-list (a {@code null} engine means an empty
     *        allow-list); read only once an allowed Origin is present, matching the original lookup order
     */
    static void apply( final HttpServletRequest request, final HttpServletResponse response,
                       final boolean crossOriginAllowed, final java.util.function.Supplier< Engine > engineSource ) {
        if ( !crossOriginAllowed ) {
            return;
        }
        response.setHeader( "Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS" );
        response.setHeader( "Access-Control-Allow-Headers", "Content-Type, Authorization" );
        final String origin = request.getHeader( "Origin" );
        if ( origin == null || origin.isEmpty() || !isSafeHeaderValue( origin ) ) {
            return;
        }
        response.setHeader( "Vary", "Origin" );
        final Engine engine = engineSource.get();
        final String allowed = ( engine != null )
                ? engine.getWikiProperties().getProperty( RestServletBase.PROP_ALLOWED_ORIGINS, "" )
                : "";
        for ( final String candidate : allowed.split( "," ) ) {
            if ( originMatches( origin, candidate.trim() ) ) {
                response.setHeader( "Access-Control-Allow-Origin", origin );
                return;
            }
        }
    }

    /**
     * Rejects Origin header values that contain CR, LF, or other control chars.
     * Prevents header-injection attacks where an attacker smuggles additional
     * response headers (HRS) via a malicious {@code Origin} request header.
     */
    static boolean isSafeHeaderValue( final String value ) {
        for ( int i = 0; i < value.length(); i++ ) {
            final char c = value.charAt( i );
            if ( c < 0x20 || c == 0x7F ) {
                return false;
            }
        }
        return true;
    }

    /**
     * Matches an {@code Origin} header value against a single whitelist entry.
     * Plain entries match exactly (case-insensitive). Entries containing
     * {@code *} are treated as wildcards: each {@code *} matches one-or-more
     * characters except {@code /}, so {@code https://*.example.com} matches
     * any subdomain depth under {@code example.com} but never the apex, a
     * sibling host like {@code evil-example.com}, a different scheme, or a
     * URL with path-injection trickery.
     */
    static boolean originMatches( final String origin, final String candidate ) {
        if ( candidate.isEmpty() ) {
            return false;
        }
        if ( candidate.indexOf( '*' ) < 0 ) {
            return origin.equalsIgnoreCase( candidate );
        }
        final StringBuilder regex = new StringBuilder();
        int from = 0;
        for ( int star = candidate.indexOf( '*' ); star >= 0; star = candidate.indexOf( '*', from ) ) {
            regex.append( Pattern.quote( candidate.substring( from, star ) ) );
            regex.append( "[^/]+" );
            from = star + 1;
        }
        regex.append( Pattern.quote( candidate.substring( from ) ) );
        return Pattern.compile( regex.toString(), Pattern.CASE_INSENSITIVE ).matcher( origin ).matches();
    }
}
