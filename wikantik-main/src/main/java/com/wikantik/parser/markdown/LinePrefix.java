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

import static com.wikantik.parser.markdown.LineText.firstNonSpace;
import static com.wikantik.parser.markdown.LineText.isSpace;

/**
 * What the container prefix of one line holds: quote and list markers, counted up to one past
 * {@link NestingGuard#MAX_BREAK_MARKERS}.
 */
record LinePrefix( int markers, int quotes, boolean list, int lastEnd, int content ) {

    static LinePrefix parse( final CharSequence s, final int from, final int end ) {
        int i = from;
        int markers = 0;
        int quotes = 0;
        boolean list = false;
        int lastEnd = from;
        while ( i < end && markers <= NestingGuard.MAX_BREAK_MARKERS ) {
            final char c = s.charAt( i );
            if ( isSpace( c ) ) {
                i++;
                continue;
            }
            final int next = c == '>' ? i + 1 : listMarkerEnd( s, i, end );
            if ( next < 0 ) {
                break;
            }
            markers++;
            if ( c == '>' ) {
                quotes++;
            } else {
                list = true;
            }
            lastEnd = next - 1;
            i = next;
        }
        return new LinePrefix( markers, quotes, list, lastEnd, firstNonSpace( s, i, end ) );
    }

    /** Offset just past the list marker (a bullet, or digits and a {@code .} or {@code )}) at {@code i} that a space follows; -1 when there is none. */
    private static int listMarkerEnd( final CharSequence s, final int i, final int end ) {
        final char c = s.charAt( i );
        if ( c == '-' || c == '*' || c == '+' ) {
            return i + 1 < end && isSpace( s.charAt( i + 1 ) ) ? i + 1 : -1;
        }
        if ( c < '0' || c > '9' ) {
            return -1;
        }
        int j = i;
        while ( j < end && s.charAt( j ) >= '0' && s.charAt( j ) <= '9' ) {
            j++;
        }
        final boolean marker = j + 1 < end && ( s.charAt( j ) == '.' || s.charAt( j ) == ')' ) && isSpace( s.charAt( j + 1 ) );
        return marker ? j + 1 : -1;
    }
}
