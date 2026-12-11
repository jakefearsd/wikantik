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

/**
 * Refuses, before Flexmark sees the text, a body whose block nesting is absurd. Flexmark finalizes nested containers
 * quadratically ({@code "1. " x 40000} on one line takes seconds) and its renderers and visitors recurse once per level
 * (a stack overflow at a few thousand). Real pages nest a handful of levels, so the bound is generous; one linear pass
 * over the text finds an offender.
 *
 * <p>Code is not nesting: fenced code, indented code, {@code $$} math (when closed in its own container) and HTML comments are skipped, each
 * only for as long as its own container lasts, and an opener must sit at most three columns inside its container. A line
 * that stacks more than {@link #MAX_LINE_MARKERS} markers is too deep whatever follows it on the line, except a short
 * thematic break ({@code - - - ...}, at most {@link #MAX_BREAK_MARKERS} markers), which is a rule and not a stack.
 */
public final class NestingGuard {

    /** Most block-quote and list-item markers one line may stack before the body is not parsed as Markdown. */
    public static final int MAX_LINE_MARKERS = 100;

    /** Longest thematic break ({@code - - - ...}) exempted: flexmark's own regex for one overflows near 5,000 markers. */
    static final int MAX_BREAK_MARKERS = 1_000;

    private NestingGuard() {
    }

    private enum Region { NONE, FENCE, COMMENT, MATH }

    private static final class State {
        final int maxMarkers;
        Region region = Region.NONE;
        char fenceChar;
        int fenceLen;
        int regionQuotes;
        int regionIndent;
        boolean prevBlank = true;
        boolean prevIndentedCode;
        boolean listContext;
        /** Line starts of the {@code $$} lines whose math closes in their own container; found on the first one. */
        BitSet closedMath;

        State( final int maxMarkers ) {
            this.maxMarkers = maxMarkers;
        }
    }

    /** What the container prefix of one line holds. */
    private record Prefix( int markers, int quotes, boolean list, int lastEnd, int content ) {
    }

    /** Whether any line of {@code body} nests more than {@link #MAX_LINE_MARKERS} quotes or list items (code excepted). */
    public static boolean tooDeep( final CharSequence body ) {
        return tooDeep( body, MAX_LINE_MARKERS );
    }

    /**
     * Whether any line of {@code body} nests more than {@code maxLineMarkers} quotes or list items (code excepted).
     *
     * @param body           the Markdown text
     * @param maxLineMarkers the most markers one line may stack, from {@link #MAX_LINE_MARKERS} to {@link #MAX_BREAK_MARKERS}
     * @return whether some line stacks more
     */
    public static boolean tooDeep( final CharSequence body, final int maxLineMarkers ) {
        if ( maxLineMarkers < MAX_LINE_MARKERS || maxLineMarkers > MAX_BREAK_MARKERS ) {
            throw new IllegalArgumentException( "maxLineMarkers " + maxLineMarkers + " is outside " + MAX_LINE_MARKERS + ".."
                    + MAX_BREAK_MARKERS );
        }
        final int n = body.length();
        final State st = new State( maxLineMarkers );
        int i = 0;
        while ( i < n ) {
            int end = i;
            while ( end < n && body.charAt( end ) != '\n' ) {
                end++;
            }
            if ( line( body, i, end, st ) ) {
                return true;
            }
            i = end + 1;
        }
        return false;
    }

    private static boolean line( final CharSequence s, final int from, final int rawEnd, final State st ) {
        int end = rawEnd;
        if ( end > from && s.charAt( end - 1 ) == '\r' ) {
            end--;
        }
        final boolean blank = isBlank( s, from, end );
        final boolean afterBlank = st.prevBlank;
        if ( st.region != Region.NONE ) {
            if ( continuesRegion( s, from, end, blank, st ) ) {
                closeRegionIfEnds( s, from, end, st );
                st.prevBlank = blank;
                st.prevIndentedCode = false;
                return false;
            }
            st.region = Region.NONE;
        }
        if ( !blank && !st.listContext && ( afterBlank || st.prevIndentedCode )
                && columns( s, from, firstNonSpace( s, from, end ) ) >= 4 ) {
            st.prevIndentedCode = true;
            st.prevBlank = false;
            return false;
        }
        final Prefix p = prefix( s, from, end );
        if ( p.markers() > st.maxMarkers ) {
            if ( p.markers() > MAX_BREAK_MARKERS || !isThematicBreak( s, from, end ) ) {
                return true;
            }
            st.prevBlank = false;
            st.prevIndentedCode = false;
            return false;
        }
        final int r = p.content();
        final int indent = columns( s, p.markers() > 0 ? Math.min( p.lastEnd() + 1, r ) : from, r );
        st.prevIndentedCode = false;
        if ( indent <= 3 && r < end && opens( s, from, end, r, p, st ) ) {
            st.prevBlank = blank;
            return false;
        }
        st.prevBlank = blank;
        if ( p.list() ) {
            st.listContext = true;
        } else if ( !blank && p.markers() == 0 && indent == 0 && afterBlank ) {
            st.listContext = false;
        }
        return false;
    }

    /** Starts a fence, comment or math region at {@code r} when the line opens one; whether it did. */
    private static boolean opens( final CharSequence s, final int from, final int end, final int r, final Prefix p,
                                  final State st ) {
        final char c = s.charAt( r );
        final int contentCols = columns( s, from, r );
        if ( c == '`' || c == '~' ) {
            int k = r;
            while ( k < end && s.charAt( k ) == c ) {
                k++;
            }
            if ( k - r >= 3 && ( c != '`' || !contains( s, k, end, "`" ) ) ) {
                begin( st, Region.FENCE, p, contentCols );
                st.fenceChar = c;
                st.fenceLen = k - r;
                return true;
            }
            return false;
        }
        if ( c == '$' && isDollars( s, r, end ) ) {
            if ( st.closedMath == null ) {
                st.closedMath = closedMath( s, st.maxMarkers );
            }
            if ( st.closedMath.get( from ) ) {
                begin( st, Region.MATH, p, contentCols );
                return true;
            }
            return false;
        }
        if ( c == '<' && startsComment( s, r, end ) ) {
            if ( !contains( s, r + 4, end, "-->" ) ) {
                begin( st, Region.COMMENT, p, contentCols );
            }
            return true;
        }
        return false;
    }

    private static void begin( final State st, final Region region, final Prefix p, final int contentCols ) {
        st.region = region;
        st.regionQuotes = p.quotes();
        st.regionIndent = p.quotes() == 0 && p.list() ? contentCols : 0;
    }

    /** Whether the line is still inside the container that opened the region (an ended container ends the region). */
    private static boolean continuesRegion( final CharSequence s, final int from, final int end, final boolean blank,
                                            final State st ) {
        int quotes = 0;
        int i = from;
        while ( i < end && quotes < st.regionQuotes ) {
            final char c = s.charAt( i );
            if ( c == '>' ) {
                quotes++;
            } else if ( c != ' ' && c != '\t' ) {
                break;
            }
            i++;
        }
        if ( quotes < st.regionQuotes ) {
            return false;
        }
        return blank || st.regionQuotes != 0 || st.regionIndent == 0 || columns( s, from, firstNonSpace( s, from, end ) ) >= st.regionIndent;
    }

    private static void closeRegionIfEnds( final CharSequence s, final int from, final int end, final State st ) {
        int i = from;
        int quotes = 0;
        while ( i < end && quotes < st.regionQuotes ) {
            if ( s.charAt( i ) == '>' ) {
                quotes++;
            }
            i++;
        }
        switch ( st.region ) {
            case COMMENT -> {
                if ( contains( s, from, end, "-->" ) ) {
                    st.region = Region.NONE;
                }
            }
            case MATH -> {
                if ( isDollars( s, firstNonSpace( s, i, end ), end ) ) {
                    st.region = Region.NONE;
                }
            }
            case FENCE -> {
                final int r = firstNonSpace( s, i, end );
                if ( st.regionIndent == 0 && columns( s, i, r ) > 3 ) {
                    return;
                }
                int k = r;
                while ( k < end && s.charAt( k ) == st.fenceChar ) {
                    k++;
                }
                if ( k - r >= st.fenceLen && isBlank( s, k, end ) ) {
                    st.region = Region.NONE;
                }
            }
            default -> { }
        }
    }

    /** Container prefix of a line: quote and list markers (counted up to one past {@link #MAX_BREAK_MARKERS}). */
    private static Prefix prefix( final CharSequence s, final int from, final int end ) {
        int i = from;
        int markers = 0;
        int quotes = 0;
        boolean list = false;
        int lastEnd = from;
        while ( i < end && markers <= MAX_BREAK_MARKERS ) {
            final char c = s.charAt( i );
            if ( c == ' ' || c == '\t' ) {
                i++;
            } else if ( c == '>' ) {
                markers++;
                quotes++;
                i++;
                lastEnd = i - 1;
            } else if ( ( c == '-' || c == '*' || c == '+' ) && i + 1 < end && isSpace( s.charAt( i + 1 ) ) ) {
                markers++;
                list = true;
                lastEnd = i;
                i++;
            } else if ( c >= '0' && c <= '9' ) {
                int j = i;
                while ( j < end && s.charAt( j ) >= '0' && s.charAt( j ) <= '9' ) {
                    j++;
                }
                if ( j + 1 < end && ( s.charAt( j ) == '.' || s.charAt( j ) == ')' ) && isSpace( s.charAt( j + 1 ) ) ) {
                    markers++;
                    list = true;
                    i = j + 1;
                    lastEnd = j;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        return new Prefix( markers, quotes, list, lastEnd, firstNonSpace( s, i, end ) );
    }

    private static int firstNonSpace( final CharSequence s, final int from, final int end ) {
        int i = from;
        while ( i < end && ( s.charAt( i ) == ' ' || s.charAt( i ) == '\t' ) ) {
            i++;
        }
        return i;
    }

    private static int columns( final CharSequence s, final int from, final int to ) {
        int cols = 0;
        for ( int i = from; i < to; i++ ) {
            cols += s.charAt( i ) == '\t' ? 4 : 1;
        }
        return cols;
    }

    private static boolean isThematicBreak( final CharSequence s, final int from, final int end ) {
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

    private static boolean isDollars( final CharSequence s, final int from, final int end ) {
        return end - from == 2 && s.charAt( from ) == '$' && s.charAt( from + 1 ) == '$';
    }

    /**
     * The line starts of every {@code $$} line whose math closes in its own container (an unclosed one is not math: the
     * body converter pairs only closed ones), found in one backward pass so that many openers cost one scan. A region
     * opened at quote depth {@code q} lasts while lines keep {@code q} quotes and closes at the first {@code $$} line
     * of exactly that depth; one opened in a list item lasts while non-blank lines keep its indent and closes at the
     * first unquoted {@code $$} line, as {@link #continuesRegion} and {@link #closeRegionIfEnds} read it.
     */
    private static BitSet closedMath( final CharSequence s, final int maxMarkers ) {
        final BitSet closed = new BitSet( s.length() + 1 );
        // nearest later line closing a region of q quotes, by start offset
        final int[] nextCloser = new int[ maxMarkers + 1 ];
        Arrays.fill( nextCloser, Integer.MAX_VALUE );
        // nearer-to-farther lines each quoted less than all lines before it (quote counts strictly increase bottom to top)
        int[] stackQuotes = new int[ 16 ];
        int[] stackStart = new int[ 16 ];
        int top = 0;
        // least indent of the non-blank lines up to the nearest later unquoted $$ line; -1 when there is none
        int minIndent = -1;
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
            if ( end - start >= 2 && s.charAt( end - 1 ) == '$' && s.charAt( end - 2 ) == '$' ) {
                final Prefix p = prefix( s, start, end );
                if ( p.content() == end - 2 && p.markers() <= maxMarkers ) {
                    final int q = p.quotes();
                    final boolean closes;
                    if ( q == 0 ) {
                        closes = minIndent >= ( p.list() ? columns( s, start, end - 2 ) : 0 );
                    } else {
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
                        closes = nextCloser[ q ] < ends;
                    }
                    if ( closes ) {
                        closed.set( start );
                    }
                }
            }
            int quotes = 0;
            int k = start;
            while ( k < end && ( s.charAt( k ) == '>' || isSpace( s.charAt( k ) ) ) ) {
                if ( s.charAt( k ) == '>' ) {
                    quotes++;
                }
                k++;
            }
            final boolean dollars = isDollars( s, k, end );
            final int first = firstNonSpace( s, start, end );
            if ( dollars && quotes == 0 ) {
                minIndent = columns( s, start, first );
            } else if ( first < end && minIndent >= 0 ) {
                minIndent = Math.min( minIndent, columns( s, start, first ) );
            }
            if ( dollars && quotes >= 1 && quotes <= maxMarkers ) {
                nextCloser[ quotes ] = start;
            }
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
            if ( start == 0 ) {
                return closed;
            }
            e = start - 1;
        }
    }

    private static boolean startsComment( final CharSequence s, final int from, final int end ) {
        return end - from >= 4 && s.charAt( from + 1 ) == '!' && s.charAt( from + 2 ) == '-' && s.charAt( from + 3 ) == '-';
    }

    private static boolean contains( final CharSequence s, final int from, final int end, final String needle ) {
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

    private static boolean isBlank( final CharSequence s, final int from, final int end ) {
        return firstNonSpace( s, from, end ) == end;
    }

    private static boolean isSpace( final char c ) {
        return c == ' ' || c == '\t';
    }
}
