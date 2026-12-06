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

/**
 * HTML escaping behind {@code TextUtil.escapeHtml} (unconditional) and
 * {@code TextUtil.escapeHTMLEntities} (preserves existing entity references). Stateless.
 */
final class HtmlEscaper {

    private HtmlEscaper() {
    }

    /**
     *  Escapes HTML special characters unconditionally. Every {@code &}, {@code <}, {@code >},
     *  and {@code "} is escaped — even if it already appears inside an entity reference.
     *
     *  <p>This differs from {@link #escapeHTMLEntities(String)}, which preserves existing
     *  XML entity references.
     *
     *  @param text String to be escaped; {@code null} is treated as empty.
     *  @return the escaped string, never {@code null}
     *  @since 3.0.8
     */
    static String escapeHtml( final String text ) {
        if ( text == null || text.isEmpty() ) {
            return "";
        }
        return text
            .replace( "&", "&amp;" )
            .replace( "<", "&lt;" )
            .replace( ">", "&gt;" )
            .replace( "\"", "&quot;" );
    }

    /**
     *  Escapes XML entities in an HTML-compatible way (i.e. does not escape entities that are already escaped).
     *
     *  @param buf String to be escaped.
     *  @return An escaped string.
     */
    static String escapeHTMLEntities( final String buf ) {
        final StringBuilder out = new StringBuilder( buf.length() + 20 );
        for( int i = 0; i < buf.length(); i++ ) {
            final char ch = buf.charAt( i );
            switch( ch ) {
                case '<'  -> out.append( "&lt;" );
                case '>'  -> out.append( "&gt;" );
                case '\"' -> out.append( "&quot;" );
                case '&'  -> i = escapeAmpersand( buf, i, out );
                default   -> out.append( ch );
            }
        }
        return out.toString();
    }

    /**
     * Handles a {@code &} at position {@code start}. If the characters immediately
     * following form an existing entity reference (e.g. {@code &amp;}, {@code &#39;}),
     * the entity is copied verbatim and the index of its terminating {@code ;} is
     * returned so the outer loop advances past it. Otherwise {@code &amp;} is appended
     * and the original index is returned.
     */
    private static int escapeAmpersand( final String buf, final int start, final StringBuilder out ) {
        final int entityEnd = findExistingEntityEnd( buf, start );
        if( entityEnd < 0 ) {
            out.append( "&amp;" );
            return start;
        }
        out.append( buf, start, entityEnd + 1 );
        return entityEnd;
    }

    /**
     * Scans forward from an {@code &} at {@code ampIdx} looking for a well-formed
     * entity reference. Returns the index of the terminating {@code ;} if one is
     * found before any disallowed character, or {@code -1} if the ampersand is bare.
     */
    private static int findExistingEntityEnd( final String buf, final int ampIdx ) {
        if( ampIdx >= buf.length() - 1 ) {
            return -1;
        }
        for( int j = ampIdx; j < buf.length(); j++ ) {
            final char c = buf.charAt( j );
            if( c == ';' ) {
                return j;
            }
            final boolean isEntityChar = Character.isLetterOrDigit( c )
                    || ( c == '#' && j == ampIdx + 1 )
                    || c == '&';
            if( !isEntityChar ) {
                return -1;
            }
        }
        return -1;
    }

}
