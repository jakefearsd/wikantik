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
package com.wikantik.parser.markdown;

/** The character-level line tests {@link NestingGuard} and its collaborators share; every one is a single pass over at most one line. */
final class LineText {

    private LineText() {
    }

    static int firstNonSpace( final CharSequence s, final int from, final int end ) {
        int i = from;
        while ( i < end && ( s.charAt( i ) == ' ' || s.charAt( i ) == '\t' ) ) {
            i++;
        }
        return i;
    }

    static int columns( final CharSequence s, final int from, final int to ) {
        int cols = 0;
        for ( int i = from; i < to; i++ ) {
            cols += s.charAt( i ) == '\t' ? 4 : 1;
        }
        return cols;
    }

    static boolean isThematicBreak( final CharSequence s, final int from, final int end ) {
        char mark = 0;
        int count = 0;
        for ( int i = from; i < end; i++ ) {
            final char c = s.charAt( i );
            if ( c == ' ' || c == '\t' ) {
                continue;
            }
            if ( c != '-' && c != '*' && c != '_' ) {
                return false;
            }
            if ( mark == 0 ) {
                mark = c;
            } else if ( c != mark ) {
                return false;
            }
            count++;
        }
        return count >= 3;
    }

    static boolean isDollars( final CharSequence s, final int from, final int end ) {
        return end - from == 2 && s.charAt( from ) == '$' && s.charAt( from + 1 ) == '$';
    }

    static boolean startsComment( final CharSequence s, final int from, final int end ) {
        return end - from >= 4 && s.charAt( from + 1 ) == '!' && s.charAt( from + 2 ) == '-' && s.charAt( from + 3 ) == '-';
    }

    static boolean contains( final CharSequence s, final int from, final int end, final String needle ) {
        final int m = needle.length();
        for ( int i = from; i + m <= end; i++ ) {
            int k = 0;
            while ( k < m && s.charAt( i + k ) == needle.charAt( k ) ) {
                k++;
            }
            if ( k == m ) {
                return true;
            }
        }
        return false;
    }

    static boolean isBlank( final CharSequence s, final int from, final int end ) {
        return firstNonSpace( s, from, end ) == end;
    }

    static boolean isSpace( final char c ) {
        return c == ' ' || c == '\t';
    }
}
