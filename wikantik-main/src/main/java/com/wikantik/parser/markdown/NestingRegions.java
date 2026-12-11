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

import java.util.BitSet;

import static com.wikantik.parser.markdown.LineText.columns;
import static com.wikantik.parser.markdown.LineText.contains;
import static com.wikantik.parser.markdown.LineText.firstNonSpace;
import static com.wikantik.parser.markdown.LineText.isBlank;
import static com.wikantik.parser.markdown.LineText.isDollars;
import static com.wikantik.parser.markdown.LineText.startsComment;

/**
 * The code-like region {@link NestingGuard} is currently skipping (a fence, an HTML comment or {@code $$} math), kept
 * only for as long as the container that opened it lasts.
 */
final class NestingRegions {

    private enum Region { NONE, FENCE, COMMENT, MATH }

    private final int maxMarkers;
    private Region region = Region.NONE;
    private char fenceChar;
    private int fenceLen;
    private int regionQuotes;
    private int regionIndent;
    /** Line starts of the {@code $$} lines whose math closes in their own container; found on the first one. */
    private BitSet closedMath;

    NestingRegions( final int maxMarkers ) {
        this.maxMarkers = maxMarkers;
    }

    boolean active() {
        return region != Region.NONE;
    }

    void end() {
        region = Region.NONE;
    }

    /** Starts a fence, comment or math region at {@code r} when the line opens one; whether it did. */
    boolean opens( final CharSequence s, final int from, final int end, final int r, final LinePrefix p ) {
        final char c = s.charAt( r );
        final int contentCols = columns( s, from, r );
        if ( c == '`' || c == '~' ) {
            return opensFence( s, end, r, p, contentCols, c );
        }
        if ( c == '$' && isDollars( s, r, end ) ) {
            if ( closedMath == null ) {
                closedMath = MathClosers.find( s, maxMarkers );
            }
            if ( closedMath.get( from ) ) {
                begin( Region.MATH, p, contentCols );
                return true;
            }
            return false;
        }
        if ( c == '<' && startsComment( s, r, end ) ) {
            if ( !contains( s, r + 4, end, "-->" ) ) {
                begin( Region.COMMENT, p, contentCols );
            }
            return true;
        }
        return false;
    }

    private boolean opensFence( final CharSequence s, final int end, final int r, final LinePrefix p, final int contentCols,
                                final char c ) {
        int k = r;
        while ( k < end && s.charAt( k ) == c ) {
            k++;
        }
        if ( k - r >= 3 && ( c != '`' || !contains( s, k, end, "`" ) ) ) {
            begin( Region.FENCE, p, contentCols );
            fenceChar = c;
            fenceLen = k - r;
            return true;
        }
        return false;
    }

    private void begin( final Region opened, final LinePrefix p, final int contentCols ) {
        region = opened;
        regionQuotes = p.quotes();
        regionIndent = p.quotes() == 0 && p.list() ? contentCols : 0;
    }

    /** Whether the line is still inside the container that opened the region (an ended container ends the region). */
    boolean continues( final CharSequence s, final int from, final int end, final boolean blank ) {
        int quotes = 0;
        int i = from;
        while ( i < end && quotes < regionQuotes ) {
            final char c = s.charAt( i );
            if ( c == '>' ) {
                quotes++;
            } else if ( c != ' ' && c != '\t' ) {
                break;
            }
            i++;
        }
        if ( quotes < regionQuotes ) {
            return false;
        }
        return blank || regionQuotes != 0 || regionIndent == 0 || columns( s, from, firstNonSpace( s, from, end ) ) >= regionIndent;
    }

    /** Ends the region when this line, which {@link #continues}, closes it. */
    void closeIfEnds( final CharSequence s, final int from, final int end ) {
        final int i = afterQuotes( s, from, end );
        final boolean ends = switch ( region ) {
            case COMMENT -> contains( s, from, end, "-->" );
            case MATH -> isDollars( s, firstNonSpace( s, i, end ), end );
            case FENCE -> closesFence( s, i, end );
            default -> false;
        };
        if ( ends ) {
            region = Region.NONE;
        }
    }

    private int afterQuotes( final CharSequence s, final int from, final int end ) {
        int i = from;
        int quotes = 0;
        while ( i < end && quotes < regionQuotes ) {
            if ( s.charAt( i ) == '>' ) {
                quotes++;
            }
            i++;
        }
        return i;
    }

    private boolean closesFence( final CharSequence s, final int i, final int end ) {
        final int r = firstNonSpace( s, i, end );
        if ( regionIndent == 0 && columns( s, i, r ) > 3 ) {
            return false;
        }
        int k = r;
        while ( k < end && s.charAt( k ) == fenceChar ) {
            k++;
        }
        return k - r >= fenceLen && isBlank( s, k, end );
    }
}
