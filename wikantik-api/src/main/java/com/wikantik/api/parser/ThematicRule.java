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
package com.wikantik.api.parser;

/** Setext underline / thematic break recognition for {@link CodeMask}, scanned by hand. */
final class ThematicRule {

    private ThematicRule() {
    }

    /**
     * Setext underline or thematic break: up to 3 spaces, then {@code =+}, {@code -+}, or three or more {@code *} / {@code _}
     * separated by whitespace. Scanned by hand: the equivalent regex ({@code (\\*\\s*){3,}}) recurses once per
     * {@code *} and overflows the stack on a 10 KB run of them.
     */
    static boolean isRule( final String line ) {
        int i = 0;
        while ( i < line.length() && i < 3 && line.charAt( i ) == ' ' ) {
            i++;
        }
        if ( i >= line.length() ) {
            return false;
        }
        final char mark = line.charAt( i );
        if ( mark != '=' && mark != '-' && mark != '*' && mark != '_' ) {
            return false;
        }
        return mark == '=' || mark == '-' ? isUnderline( line, i, mark ) : isStarOrUnderscoreBreak( line, i, mark );
    }

    /** Run of {@code mark} followed only by whitespace. */
    private static boolean isUnderline( final String line, final int from, final char mark ) {
        int i = from;
        while ( i < line.length() && line.charAt( i ) == mark ) {
            i++;
        }
        for ( ; i < line.length(); i++ ) {
            if ( !isRegexSpace( line.charAt( i ) ) ) {
                return false;
            }
        }
        return true;
    }

    /** Three or more {@code mark} characters separated only by whitespace. */
    private static boolean isStarOrUnderscoreBreak( final String line, final int from, final char mark ) {
        int count = 0;
        for ( int i = from; i < line.length(); i++ ) {
            final char c = line.charAt( i );
            if ( c == mark ) {
                count++;
            } else if ( !isRegexSpace( c ) ) {
                return false;
            }
        }
        return count >= 3;
    }

    private static boolean isRegexSpace( final char c ) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }
}
