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
 *
 * <p>Code is not nesting: fenced code, indented code, {@code $$} math (when closed) and HTML comments are skipped, each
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
        Region region = Region.NONE;
        char fenceChar;
        int fenceLen;
        int regionQuotes;
        int regionIndent;
        boolean prevBlank = true;
        boolean prevIndentedCode;
        boolean listContext;
        boolean noDollarCloser;
    }

    /** What the container prefix of one line holds. */
    private record Prefix( int markers, int quotes, boolean list, int lastEnd, int content ) {
    }

    /** Whether any line of {@code body} nests more than {@link #MAX_LINE_MARKERS} quotes or list items (code excepted). */
    public static boolean tooDeep( final CharSequence body ) {
        final int n = body.length();
        final State st = new State();
        int i = 0;
        while ( i < n ) {
            int end = i;
            while ( end < n && body.charAt( end ) != '\n' ) {
                end++;
            }
            if ( line( body, i, end, n, st ) ) {
                return true;
            }
            i = end + 1;
        }
        return false;
    }

    private static boolean line( final CharSequence s, final int from, final int rawEnd, final int n, final State st ) {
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
        if ( p.markers() > MAX_LINE_MARKERS ) {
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
        if ( indent <= 3 && r < end && opens( s, from, end, rawEnd, r, n, p, st ) ) {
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
    private static boolean opens( final CharSequence s, final int from, final int end, final int rawEnd, final int r, final int n,
                                  final Prefix p, final State st ) {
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
        if ( c == '$' && isDollars( s, r, end ) && !st.noDollarCloser ) {
            if ( dollarCloserAfter( s, rawEnd + 1, n ) ) {
                begin( st, Region.MATH, p, contentCols );
                return true;
            }
            st.noDollarCloser = true;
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

    /** Whether a later line is exactly {@code $$} (an unclosed one is not math: the body converter pairs only closed ones). */
    private static boolean dollarCloserAfter( final CharSequence s, final int from, final int n ) {
        int i = from;
        while ( i < n ) {
            int end = i;
            while ( end < n && s.charAt( end ) != '\n' ) {
                end++;
            }
            int e = end;
            if ( e > i && s.charAt( e - 1 ) == '\r' ) {
                e--;
            }
            if ( isDollars( s, firstNonSpace( s, i, e ), e ) ) {
                return true;
            }
            i = end + 1;
        }
        return false;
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
