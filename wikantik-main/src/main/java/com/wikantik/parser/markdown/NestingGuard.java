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

/**
 * Refuses, before Flexmark sees the text, a body whose block nesting is absurd. Flexmark finalizes nested containers
 * quadratically ({@code "1. " x 40000} on one line takes seconds) and its renderers and visitors recurse once per level
 * (a stack overflow at a few thousand). Real pages nest a handful of levels, so the bound is generous; one linear pass
 * over the text finds an offender.
 */
final class NestingGuard {

    /** Most block-quote and list-item markers one line may stack before the body is not parsed as Markdown. */
    static final int MAX_LINE_MARKERS = 100;

    private NestingGuard() {
    }

    /** Whether any line of {@code body} opens more than {@link #MAX_LINE_MARKERS} nested quotes or list items. */
    static boolean tooDeep( final CharSequence body ) {
        final int n = body.length();
        int i = 0;
        while ( i < n ) {
            i = scanLine( body, i, n );
            if ( i < 0 ) {
                return true;
            }
        }
        return false;
    }

    /** Counts the container markers leading the line at {@code from}; returns the next line's start, or -1 when over the bound. */
    private static int scanLine( final CharSequence s, final int from, final int n ) {
        int i = from;
        int markers = 0;
        boolean leading = true;
        while ( i < n && s.charAt( i ) != '\n' ) {
            if ( leading ) {
                final char c = s.charAt( i );
                if ( c == ' ' || c == '\t' || c == '\r' ) {
                    i++;
                } else if ( c == '>' ) {
                    markers++;
                    i++;
                } else if ( ( c == '-' || c == '*' || c == '+' ) && i + 1 < n && isSpace( s.charAt( i + 1 ) ) ) {
                    markers++;
                    i++;
                } else if ( c >= '0' && c <= '9' ) {
                    int j = i;
                    while ( j < n && s.charAt( j ) >= '0' && s.charAt( j ) <= '9' ) {
                        j++;
                    }
                    if ( j + 1 < n && ( s.charAt( j ) == '.' || s.charAt( j ) == ')' ) && isSpace( s.charAt( j + 1 ) ) ) {
                        markers++;
                        i = j + 1;
                    } else {
                        leading = false;
                    }
                } else {
                    leading = false;
                }
                if ( markers > MAX_LINE_MARKERS ) {
                    return -1;
                }
            } else {
                i++;
            }
        }
        return i + 1;
    }

    private static boolean isSpace( final char c ) {
        return c == ' ' || c == '\t';
    }
}
