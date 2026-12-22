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
package com.wikantik.mcp.tools;

/** Spacing rules for text spliced into a Markdown body: own paragraph, no doubled blank lines. */
final class EditText {

    private EditText() {
    }

    /** A blank line between prose blocks; none when the new text continues a list or table. */
    static String separator( final String head, final String text ) {
        final String last = head.substring( head.lastIndexOf( '\n' ) + 1 );
        return isListOrTableLine( last ) && isListOrTableLine( text.lines().findFirst().orElse( "" ) ) ? "\n" : "\n\n";
    }

    private static boolean isListOrTableLine( final String line ) {
        final String s = line.stripLeading();
        return s.startsWith( "- " ) || s.startsWith( "* " ) || s.startsWith( "+ " ) || s.startsWith( "|" )
            || s.matches( "^\\d+[.)] .*" );
    }

    /** {@code s} without its trailing newlines, spaces and tabs. */
    static String stripTrailingNewlines( final String s ) {
        int end = s.length();
        while ( end > 0 && ( s.charAt( end - 1 ) == '\n' || s.charAt( end - 1 ) == ' ' || s.charAt( end - 1 ) == '\t' ) ) {
            end--;
        }
        return s.substring( 0, end );
    }

    /** {@code s} without leading newlines and without trailing newlines, spaces and tabs. */
    static String trimBlankEdges( final String s ) {
        int start = 0;
        while ( start < s.length() && s.charAt( start ) == '\n' ) {
            start++;
        }
        return stripTrailingNewlines( s.substring( start ) );
    }

    /** True when the text opens with a {@code ---} line that is closed by another {@code ---} line below. */
    static boolean looksLikeFrontmatter( final String lfText ) {
        if ( !lfText.startsWith( "---\n" ) ) {
            return false;
        }
        return lfText.indexOf( "\n---\n", 3 ) >= 0 || lfText.endsWith( "\n---" );
    }

    /** True when most of the page's line breaks are CRLF (a tie counts as LF). */
    static boolean majorityCrlf( final String text ) {
        if ( text == null ) {
            return false;
        }
        int crlf = 0;
        int lf = 0;
        for ( int i = text.indexOf( '\n' ); i >= 0; i = text.indexOf( '\n', i + 1 ) ) {
            if ( i > 0 && text.charAt( i - 1 ) == '\r' ) {
                crlf++;
            } else {
                lf++;
            }
        }
        return crlf > lf;
    }
}
