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

import static com.wikantik.parser.markdown.LineText.columns;
import static com.wikantik.parser.markdown.LineText.firstNonSpace;
import static com.wikantik.parser.markdown.LineText.isBlank;
import static com.wikantik.parser.markdown.LineText.isThematicBreak;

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

    private static final class State {
        final int maxMarkers;
        final NestingRegions regions;
        boolean prevBlank = true;
        boolean prevIndentedCode;
        boolean listContext;

        State( final int maxMarkers ) {
            this.maxMarkers = maxMarkers;
            this.regions = new NestingRegions( maxMarkers );
        }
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
        if ( st.regions.active() && inRegion( s, from, end, blank, st ) ) {
            return false;
        }
        if ( !blank && !st.listContext && ( afterBlank || st.prevIndentedCode )
                && columns( s, from, firstNonSpace( s, from, end ) ) >= 4 ) {
            st.prevIndentedCode = true;
            st.prevBlank = false;
            return false;
        }
        final LinePrefix p = LinePrefix.parse( s, from, end );
        if ( p.markers() > st.maxMarkers ) {
            return tooManyMarkers( s, from, end, p, st );
        }
        afterPrefix( s, from, end, blank, afterBlank, p, st );
        return false;
    }

    /** Consumes the line when the open region continues through it; otherwise ends the region and lets the line be read as text. */
    private static boolean inRegion( final CharSequence s, final int from, final int end, final boolean blank, final State st ) {
        if ( st.regions.continues( s, from, end, blank ) ) {
            st.regions.closeIfEnds( s, from, end );
            st.prevBlank = blank;
            st.prevIndentedCode = false;
            return true;
        }
        st.regions.end();
        return false;
    }

    /** A line stacking more markers than allowed is too deep unless it is a short thematic break; true when too deep. */
    private static boolean tooManyMarkers( final CharSequence s, final int from, final int end, final LinePrefix p, final State st ) {
        if ( p.markers() > MAX_BREAK_MARKERS || !isThematicBreak( s, from, end ) ) {
            return true;
        }
        st.prevBlank = false;
        st.prevIndentedCode = false;
        return false;
    }

    /** Records what the line after its container prefix is: a region opener, or text that settles the list context. */
    private static void afterPrefix( final CharSequence s, final int from, final int end, final boolean blank,
                                     final boolean afterBlank, final LinePrefix p, final State st ) {
        final int r = p.content();
        final int indent = columns( s, p.markers() > 0 ? Math.min( p.lastEnd() + 1, r ) : from, r );
        st.prevIndentedCode = false;
        st.prevBlank = blank;
        if ( indent <= 3 && r < end && st.regions.opens( s, from, end, r, p ) ) {
            return;
        }
        if ( p.list() ) {
            st.listContext = true;
        } else if ( !blank && p.markers() == 0 && indent == 0 && afterBlank ) {
            st.listContext = false;
        }
    }
}
