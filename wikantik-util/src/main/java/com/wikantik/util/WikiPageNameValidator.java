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
package com.wikantik.util;

import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Strict pre-check for caller-supplied wiki page names — rejects inputs the
 * existing {@link TextUtil#cleanString} would silently normalise into nonsense
 * (path-traversal sequences, control characters, multi-kilobyte names).
 *
 * <p>Used at MCP boundaries before any further processing. Internal uses of
 * {@code cleanLink}/{@code wikifyLink} that operate on already-stored page
 * names continue to work unchanged.</p>
 */
public final class WikiPageNameValidator {
    private static final Logger LOG = LogManager.getLogger( WikiPageNameValidator.class );


    /** Hard cap on a wiki page name. Matches typical filesystem and UI limits. */
    public static final int MAX_LENGTH = 128;

    private WikiPageNameValidator() {}

    /**
     * Throws {@link IllegalArgumentException} when {@code name} is unfit to be a
     * caller-supplied page name. The message is safe to surface to the caller.
     */
    public static void requireValid( final String name, final String fieldName ) {
        final String label = fieldName == null ? "page name" : fieldName;
        if ( name == null ) {
            throw new IllegalArgumentException( label + " is required" );
        }
        final String trimmed = name.trim();
        for ( final Rule rule : RULES ) {
            final String problem = rule.check( label, trimmed );
            if ( problem != null ) {
                throw new IllegalArgumentException( problem );
            }
        }
    }

    /**
     * One validation rule: returns the error message for a violation, or {@code null} when the
     * (already trimmed) name passes. Rules form an ordered chain; the first violation wins.
     */
    @FunctionalInterface
    private interface Rule {
        String check( String label, String trimmed );
    }

    /**
     * Ordered so the cheapest, most general complaint is reported first (blank, then length, then
     * the per-character scan, then the whole-string {@code ..} test). The order is observable
     * through the message a caller sees for a name that breaks several rules, so do not reorder.
     */
    private static final List< Rule > RULES = List.of(
        ( label, t ) -> t.isEmpty() ? label + " must not be blank" : null,
        ( label, t ) -> t.length() > MAX_LENGTH
            ? label + " exceeds maximum length (" + MAX_LENGTH + " characters)" : null,
        WikiPageNameValidator::firstBadCharacter,
        ( label, t ) -> t.contains( ".." )
            ? label + " must not contain path-traversal sequence '..'" : null );

    /**
     * Scans left to right and reports the first offending character. Control characters and path
     * separators are checked per character (not as two separate passes) so that whichever bad
     * character appears first decides the message.
     */
    private static String firstBadCharacter( final String label, final String trimmed ) {
        for ( int i = 0; i < trimmed.length(); i++ ) {
            final char c = trimmed.charAt( i );
            if ( c == 0 || Character.isISOControl( c ) ) {
                return label + " contains a control character (0x" + Integer.toHexString( c ) + ")";
            }
            if ( c == '/' || c == '\\' ) {
                return label + " must not contain path separators ('/' or '\\\\')";
            }
        }
        return null;
    }

    /** Convenience: returns true iff {@link #requireValid} would accept {@code name}. */
    public static boolean isValid( final String name ) {
        try { requireValid( name, null ); return true; }
        catch ( final IllegalArgumentException e ) {
            // isValid() reports the answer as false.
            LOG.debug( "'{}' is not a valid page name: {}", name, e.getMessage() );
            return false;
        }
    }
}
