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

    /**
     * Whether any line of {@code body} opens more than {@link #MAX_LINE_MARKERS} nested quotes or list items. Code is
     * not nesting: fenced code ({@code ```} or {@code ~~~}, any length, CRLF), indented code, {@code $$} math and HTML
     * comments are skipped, and a thematic break ({@code - - - ...}) is not a stack of list items.
     */
    static boolean tooDeep( final CharSequence body ) {
        final int n = body.length();
        final State st = new State();
        int i = 0;
        while ( i < n ) {
            int end = i;
            while ( end < n && body.charAt( end ) != '\n' ) {
                end++;
            }
            if ( lineTooDeep( body, i, end, st ) ) {
                return true;
            }
            i = end + 1;
        }
        return false;
    }

    private static final class State {
        char fenceChar;
        int fenceLen;
        boolean inComment;
        boolean inMath;
        boolean prevBlank = true;
        boolean prevIndentedCode;
        boolean listContext;
    }

    private static boolean lineTooDeep( final CharSequence s, final int from, final int rawEnd, final State st ) {
        int end = rawEnd;
        if ( end > from && s.charAt( end - 1 ) == '\r' ) {
            end--;
        }
        final boolean blank = isBlank( s, from, end );
        if ( st.inComment ) {
            st.inComment = !contains( s, from, end, "-->" );
            st.prevBlank = blank;
            return false;
        }
        // Consume the container prefix, counting markers
        int i = from;
        int markers = 0;
        boolean list = false;
        while ( i < end ) {
            final char c = s.charAt( i );
            if ( c == ' ' || c == '\t' ) {
                i++;
            } else if ( c == '>' ) {
                markers++;
                i++;
            } else if ( isBullet( c ) && i + 1 < end && isSpace( s.charAt( i + 1 ) ) ) {
                markers++;
                i++;
                list = true;
            } else if ( c >= '0' && c <= '9' ) {
                int j = i;
                while ( j < end && s.charAt( j ) >= '0' && s.charAt( j ) <= '9' ) {
                    j++;
                }
                if ( j + 1 < end && ( s.charAt( j ) == '.' || s.charAt( j ) == ')' ) && isSpace( s.charAt( j + 1 ) ) ) {
                    markers++;
                    i = j + 1;
                    list = true;
                } else {
                    break;
                }
            } else {
                break;
            }
            if ( markers > MAX_LINE_MARKERS && st.fenceChar == 0 && !isThematicBreak( s, from, end ) && !startsComment( s, i, end ) ) {
                // may still be a fenced/indented/math line; decided below once the rest is known
                break;
            }
        }
        final boolean over = markers > MAX_LINE_MARKERS;
        // Inside a fence: only a closing fence matters
        if ( st.fenceChar != 0 ) {
            final int r = skipPrefix( s, from, end );
            int k = r;
            while ( k < end && s.charAt( k ) == st.fenceChar ) {
                k++;
            }
            if ( k - r >= st.fenceLen && isBlank( s, k, end ) ) {
                st.fenceChar = 0;
            }
            st.prevBlank = blank;
            st.prevIndentedCode = false;
            return false;
        }
        if ( st.inMath ) {
            if ( isDollars( s, from, end ) ) {
                st.inMath = false;
            }
            st.prevBlank = blank;
            return false;
        }
        final int r = skipPrefix( s, from, end );
        if ( r < end && ( s.charAt( r ) == '`' || s.charAt( r ) == '~' ) ) {
            final char fc = s.charAt( r );
            int k = r;
            while ( k < end && s.charAt( k ) == fc ) {
                k++;
            }
            if ( k - r >= 3 && ( fc != '`' || !contains( s, k, end, "`" ) ) ) {
                st.fenceChar = fc;
                st.fenceLen = k - r;
                st.prevBlank = blank;
                st.prevIndentedCode = false;
                return false;
            }
        }
        if ( isDollars( s, from, end ) ) {
            st.inMath = true;
            st.prevBlank = blank;
            return false;
        }
        if ( startsComment( s, r, end ) ) {
            st.inComment = !contains( s, r, end, "-->" );
            st.prevBlank = blank;
            return false;
        }
        final boolean indented = end > from && ( s.charAt( from ) == '\t' || startsWithSpaces( s, from, end, 4 ) );
        if ( !blank && indented && !st.listContext && ( st.prevBlank || st.prevIndentedCode ) ) {
            st.prevIndentedCode = true;
            st.prevBlank = false;
            return false;
        }
        st.prevIndentedCode = false;
        st.prevBlank = blank;
        if ( list ) {
            st.listContext = true;
        } else if ( !blank && s.charAt( from ) != ' ' && s.charAt( from ) != '\t' ) {
            st.listContext = false;
        }
        return over && !isThematicBreak( s, from, end );
    }

    /** The index after leading whitespace, quote markers and list markers (as the container prefix). */
    private static int skipPrefix( final CharSequence s, final int from, final int end ) {
        int i = from;
        int last = from;
        while ( i < end ) {
            final char c = s.charAt( i );
            if ( c == ' ' || c == '\t' ) {
                i++;
            } else if ( c == '>' ) {
                i++;
                last = i;
            } else if ( isBullet( c ) && i + 1 < end && isSpace( s.charAt( i + 1 ) ) ) {
                i++;
                last = i;
            } else if ( c >= '0' && c <= '9' ) {
                int j = i;
                while ( j < end && s.charAt( j ) >= '0' && s.charAt( j ) <= '9' ) {
                    j++;
                }
                if ( j + 1 < end && ( s.charAt( j ) == '.' || s.charAt( j ) == ')' ) && isSpace( s.charAt( j + 1 ) ) ) {
                    i = j + 1;
                    last = i;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        // the fence/text starts after the whitespace following the last marker
        int r = Math.max( last, from );
        while ( r < end && ( s.charAt( r ) == ' ' || s.charAt( r ) == '\t' ) ) {
            r++;
        }
        return r;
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
        int i = from;
        while ( i < end && ( s.charAt( i ) == ' ' || s.charAt( i ) == '\t' ) ) {
            i++;
        }
        return end - i == 2 && s.charAt( i ) == '$' && s.charAt( i + 1 ) == '$';
    }

    private static boolean startsComment( final CharSequence s, final int from, final int end ) {
        return end - from >= 4 && s.charAt( from ) == '<' && s.charAt( from + 1 ) == '!'
                && s.charAt( from + 2 ) == '-' && s.charAt( from + 3 ) == '-';
    }

    private static boolean startsWithSpaces( final CharSequence s, final int from, final int end, final int count ) {
        if ( end - from < count ) {
            return false;
        }
        for ( int i = from; i < from + count; i++ ) {
            if ( s.charAt( i ) != ' ' ) {
                return false;
            }
        }
        return true;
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
        for ( int i = from; i < end; i++ ) {
            if ( s.charAt( i ) != ' ' && s.charAt( i ) != '\t' ) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBullet( final char c ) {
        return c == '-' || c == '*' || c == '+';
    }

    private static boolean isSpace( final char c ) {
        return c == ' ' || c == '\t';
    }
}
