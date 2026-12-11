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

import java.util.Arrays;
import java.util.BitSet;

import static com.wikantik.parser.markdown.LineText.columns;
import static com.wikantik.parser.markdown.LineText.firstNonSpace;
import static com.wikantik.parser.markdown.LineText.isDollars;
import static com.wikantik.parser.markdown.LineText.isSpace;

/**
 * The line starts of every {@code $$} line whose math closes in its own container (an unclosed one is not math: the
 * body converter pairs only closed ones), found in one backward pass so that many openers cost one scan. A region
 * opened at quote depth {@code q} lasts while lines keep {@code q} quotes and closes at the first {@code $$} line
 * of exactly that depth; one opened in a list item lasts while non-blank lines keep its indent and closes at the
 * first unquoted {@code $$} line, as {@link NestingRegions} reads it.
 */
final class MathClosers {

    /** What leads a line: how many quotes, and where its content (past quote markers and spaces) starts. */
    private record Lead( int quotes, int contentStart ) {
    }

    private final CharSequence s;
    private final int maxMarkers;
    private final BitSet closed;
    /** Nearest later line closing a region of q quotes, by start offset. */
    private final int[] nextCloser;
    /** Nearer-to-farther lines each quoted less than all lines before it (quote counts strictly increase bottom to top). */
    private int[] stackQuotes = new int[ 16 ];
    private int[] stackStart = new int[ 16 ];
    private int top;
    /** Least indent of the non-blank lines up to the nearest later unquoted $$ line; -1 when there is none. */
    private int minIndent = -1;

    private MathClosers( final CharSequence s, final int maxMarkers ) {
        this.s = s;
        this.maxMarkers = maxMarkers;
        this.closed = new BitSet( s.length() + 1 );
        this.nextCloser = new int[ maxMarkers + 1 ];
        Arrays.fill( nextCloser, Integer.MAX_VALUE );
    }

    /** The start offsets of the {@code $$} lines of {@code s} that close in their own container. */
    static BitSet find( final CharSequence s, final int maxMarkers ) {
        final MathClosers scan = new MathClosers( s, maxMarkers );
        int e = s.length();
        while ( true ) {
            int start = e;
            while ( start > 0 && s.charAt( start - 1 ) != '\n' ) {
                start--;
            }
            int end = e;
            if ( end > start && s.charAt( end - 1 ) == '\r' ) {
                end--;
            }
            scan.line( start, end );
            if ( start == 0 ) {
                return scan.closed;
            }
            e = start - 1;
        }
    }

    private void line( final int start, final int end ) {
        markIfCloses( start, end );
        final Lead lead = lead( start, end );
        final boolean dollars = isDollars( s, lead.contentStart(), end );
        final int first = firstNonSpace( s, start, end );
        if ( dollars && lead.quotes() == 0 ) {
            minIndent = columns( s, start, first );
        } else if ( first < end && minIndent >= 0 ) {
            minIndent = Math.min( minIndent, columns( s, start, first ) );
        }
        if ( dollars && lead.quotes() >= 1 && lead.quotes() <= maxMarkers ) {
            nextCloser[ lead.quotes() ] = start;
        }
        push( lead.quotes(), start );
    }

    private Lead lead( final int start, final int end ) {
        int quotes = 0;
        int k = start;
        while ( k < end && ( s.charAt( k ) == '>' || isSpace( s.charAt( k ) ) ) ) {
            if ( s.charAt( k ) == '>' ) {
                quotes++;
            }
            k++;
        }
        return new Lead( quotes, k );
    }

    /** Marks the line when it is a {@code $$} line whose region closes later in its own container. */
    private void markIfCloses( final int start, final int end ) {
        if ( end - start < 2 || s.charAt( end - 1 ) != '$' || s.charAt( end - 2 ) != '$' ) {
            return;
        }
        final LinePrefix p = LinePrefix.parse( s, start, end );
        if ( p.content() == end - 2 && p.markers() <= maxMarkers && closesLater( p, start, end ) ) {
            closed.set( start );
        }
    }

    private boolean closesLater( final LinePrefix p, final int start, final int end ) {
        final int q = p.quotes();
        if ( q == 0 ) {
            return minIndent >= ( p.list() ? columns( s, start, end - 2 ) : 0 );
        }
        return nextCloser[ q ] < startOfShallowerLine( q );
    }

    /** Start of the nearest later line quoted less than {@code q}, which ends a region of q quotes; none is the maximum. */
    private int startOfShallowerLine( final int q ) {
        int lo = 0;
        int hi = top - 1;
        int ends = Integer.MAX_VALUE;
        while ( lo <= hi ) {
            final int mid = ( lo + hi ) >>> 1;
            if ( stackQuotes[ mid ] < q ) {
                ends = stackStart[ mid ];
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ends;
    }

    private void push( final int quotes, final int start ) {
        while ( top > 0 && stackQuotes[ top - 1 ] >= quotes ) {
            top--;
        }
        if ( top == stackQuotes.length ) {
            stackQuotes = Arrays.copyOf( stackQuotes, top * 2 );
            stackStart = Arrays.copyOf( stackStart, top * 2 );
        }
        stackQuotes[ top ] = quotes;
        stackStart[ top ] = start;
        top++;
    }
}
