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
package com.wikantik.markdown.extensions.fences;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.wikantik.markdown.extensions.fences.FenceLines.MAX_FENCE_INDENT;
import static com.wikantik.markdown.extensions.fences.FenceLines.countSpaces;
import static com.wikantik.markdown.extensions.fences.FenceLines.isBlank;
import static com.wikantik.markdown.extensions.fences.FenceLines.isCloser;
import static com.wikantik.markdown.extensions.fences.FenceLines.listMarkerEnd;
import static com.wikantik.markdown.extensions.fences.FenceLines.skipBlockquoteMarker;
import static com.wikantik.markdown.extensions.fences.HtmlBlockRules.htmlEnds;
import static com.wikantik.markdown.extensions.fences.HtmlBlockRules.htmlStartType;

/**
 * One single-pass run of {@link RenderedFenceScanner#scan}: holds the open-fence, list-container and HTML-block
 * state and consumes the document one line at a time.
 */
final class FenceScanRun {

    private static final int MAX_LIST_SPACES = 4;
    private static final Pattern SETEXT_UNDERLINE = Pattern.compile( "(?:-+|=+)[ \\t]*" );

    private final List< String > lines;
    private final List< ScannedFence > out = new ArrayList<>();
    private final FenceLines.IntStack listStack = new FenceLines.IntStack();
    private int lastBq;
    /** Total list-content columns of the line being processed (the top of the list stack, plus new markers). */
    private int containerCols;

    // open-fence state
    private boolean inFence;
    private char fenceChar;
    private int fenceLen;
    private int bqDepth;
    private int container;     // total list-content columns to strip after the blockquote markers
    private int openIndent;    // opener indent relative to the container
    private FenceInfo info;
    private int openLine;
    /** 1-based number of the line being processed. */
    private int lineNo;
    private StringBuilder content;

    // open HTML block: 0 none; 1-5 end on a marker; 6-7 end on a blank line
    private int htmlType;
    /** Content columns of the item(s) a blockquote opened inside, as last cleared (the scanner does not nest them). */
    private int outerCols;
    /** {@link #outerCols} when the open HTML block started inside a blockquote. */
    private int htmlOuterCols;
    /** Blockquote depth the open HTML block started in. */
    private int htmlBq;
    private boolean prevParagraph;
    /** Whether the open paragraph was continued lazily, after the item or blockquote it began in had closed. */
    private boolean lazyParagraph;
    /** Position after the blockquote markers {@link #stripBlockquoteMarkers} last consumed. */
    private int scanPos;
    /** Whether the line being processed closed a list item. */
    private boolean poppedItem;

    FenceScanRun( final List< String > lines ) {
        this.lines = lines;
    }

    List< ScannedFence > run() {
        for ( final String line : lines ) {
            lineNo++;
            if ( inFence && continueFence( line ) ) {
                continue;
            }
            processOrdinaryLine( line );
        }
        if ( inFence ) {
            emitFence();
        }
        return out;
    }

    private void emitFence() {
        out.add( new ScannedFence( info, content.toString(), openLine ) );
        inFence = false;
    }

    /** Handles a line inside an open fence; false when the container ended and the line must be re-processed. */
    private boolean continueFence( final String line ) {
        int pos = 0;
        boolean ok = true;
        for ( int d = 0; d < bqDepth && ok; d++ ) {
            final int p = skipBlockquoteMarker( line, pos );
            if ( p < 0 ) {
                ok = false;
            } else {
                pos = p;
            }
        }
        if ( ok ) {
            final int stripped = countSpaces( line, pos, container );
            if ( stripped < container && !isBlank( line, pos ) ) {
                ok = false;     // dedent out of the list item: the container (and the fence) ends
            } else {
                pos += stripped;
            }
        }
        if ( ok ) {
            consumeFenceLine( line, pos );
            return true;
        }
        // container ended without a closer: emit and re-process this line as ordinary text
        emitFence();
        return false;
    }

    private void consumeFenceLine( final String line, final int from ) {
        int pos = from;
        final int ind = countSpaces( line, pos, Integer.MAX_VALUE );
        if ( ind <= MAX_FENCE_INDENT && isCloser( line, pos + ind, fenceChar, fenceLen ) ) {
            emitFence();
            return;
        }
        pos += countSpaces( line, pos, openIndent );
        content.append( line, pos, line.length() ).append( '\n' );
    }

    /**
     * Three or more of one of {@code - * _}, with only spaces or tabs between and after them. Single pass: a regex
     * with a repeated back-reference group recurses once per character and overflows the stack on a long line.
     */
    static boolean isThematicBreak( final String s, final int from ) {
        if ( from >= s.length() ) {
            return false;
        }
        final char c = s.charAt( from );
        if ( c != '-' && c != '*' && c != '_' ) {
            return false;
        }
        int count = 0;
        for ( int i = from; i < s.length(); i++ ) {
            final char x = s.charAt( i );
            if ( x == c ) {
                count++;
            } else if ( x != ' ' && x != '\t' ) {
                return false;
            }
        }
        return count >= 3;
    }

    /** Consumes up to {@code limit} leading blockquote markers into {@link #scanPos}; returns how many. */
    private int stripBlockquoteMarkers( final String line, final int limit ) {
        int pos = 0;
        int n = 0;
        for ( int p = skipBlockquoteMarker( line, pos ); p >= 0 && n < limit; p = skipBlockquoteMarker( line, pos ) ) {
            pos = p;
            n++;
        }
        scanPos = pos;
        return n;
    }

    private void processOrdinaryLine( final String line ) {
        // ordinary line: strip blockquote markers (inside an HTML block, only those of its own blockquote: any
        // further '>' is raw HTML text)
        int bq;
        if ( htmlType != 0 ) {
            bq = stripBlockquoteMarkers( line, htmlBq );
            if ( continueHtmlInContainers( line, scanPos, bq ) ) {
                return;
            }
        }
        bq = stripBlockquoteMarkers( line, Integer.MAX_VALUE );     // an HTML block that just ended: every marker counts again
        int pos = scanPos;
        final boolean wasParagraph = prevParagraph;
        final boolean wasLazy = lazyParagraph;
        lazyParagraph = false;
        final boolean lostBlockquote = bq < lastBq;
        if ( bq != lastBq ) {
            outerCols = listStack.isEmpty() ? 0 : listStack.peek();
            listStack.clear();
            lastBq = bq;
        }
        // A paragraph is only interrupted by what its own containers still match: a line that closed a blockquote
        // or list item (a lazy continuation line) starts blocks as if no paragraph were open.
        pos = enterListContainers( line, pos, isBlank( line, pos ), prevParagraph && !lostBlockquote && !wasLazy );
        // a text line that closed an item or blockquote the open paragraph lives in is a lazy continuation line:
        // the paragraph stays open, and still belongs to the closed container
        final boolean lazyNow = wasParagraph && ( lostBlockquote || poppedItem || wasLazy );
        if ( lostBlockquote || poppedItem ) {
            prevParagraph = false;
        }
        final boolean blank = isBlank( line, pos );     // after any list markers: "- " opens an empty item, not a paragraph
        final int rel = countSpaces( line, pos, Integer.MAX_VALUE );
        if ( htmlType != 0 ) {
            continueHtmlBlock( line, pos );
            return;
        }
        if ( rel > MAX_FENCE_INDENT || blank ) {
            // indented code cannot interrupt a paragraph, so a paragraph survives an over-indented line
            prevParagraph = !blank && ( rel <= MAX_FENCE_INDENT || prevParagraph );
            lazyParagraph = prevParagraph && lazyNow;
            return;
        }
        final char c = line.charAt( pos + rel );
        final String rest = line.substring( pos + rel );
        if ( isThematicBreak( rest, 0 ) || prevParagraph && SETEXT_UNDERLINE.matcher( rest ).matches() ) {
            prevParagraph = false;      // a thematic break, or the underline that ends a setext heading's paragraph
            return;
        }
        if ( c == '<' && startHtmlBlock( line, pos + rel ) ) {
            htmlBq = bq;
            htmlOuterCols = bq > 0 && countSpaces( line, 0, Integer.MAX_VALUE ) > 0 ? outerCols : 0;     // indented "> ": inside an item
            return;
        }
        if ( c != '`' && c != '~' ) {
            prevParagraph = c != '#';
            lazyParagraph = prevParagraph && lazyNow;
            return;
        }
        tryOpenFence( line, pos, rel, c, bq );
    }

    /** Pops finished list items, strips the container indent and consumes any (nested) list markers; returns the new position. */
    private int enterListContainers( final String line, final int from, final boolean blank, final boolean inParagraph ) {
        int pos = from;
        final int ind = countSpaces( line, pos, Integer.MAX_VALUE );
        boolean popped = false;
        poppedItem = false;
        if ( !blank ) {
            while ( !listStack.isEmpty() && ind < listStack.peek() ) {
                listStack.pop();
                popped = true;
                poppedItem = true;
            }
        }
        // an item that is empty, or ordered but not numbered 1, cannot interrupt a paragraph of the container it
        // continues; a line that closed an item is a sibling or an outer item, not an interruption
        boolean interrupting = inParagraph && !blank && !popped;
        containerCols = listStack.isEmpty() ? 0 : listStack.peek();
        pos += Math.min( ind, containerCols );
        // list markers (possibly nested on one line)
        while ( true ) {
            final int rel = countSpaces( line, pos, Integer.MAX_VALUE );
            if ( rel > MAX_FENCE_INDENT ) {
                break;
            }
            final int m = listMarkerEnd( line, pos + rel );
            if ( m < 0 || isThematicBreak( line, pos + rel ) ) {     // "- - -" is a break, not items
                break;
            }
            int sp = countSpaces( line, m, Integer.MAX_VALUE );
            final boolean emptyRest = isBlank( line, m );
            if ( interrupting && ( emptyRest || notNumberedOne( line, pos + rel, m ) ) ) {
                break;
            }
            interrupting = false;
            if ( emptyRest || sp > MAX_LIST_SPACES ) {
                sp = 1;
            }
            final int width = rel + ( m - ( pos + rel ) ) + sp;
            containerCols += width;
            listStack.push( containerCols );
            pos += width;
            if ( emptyRest ) {
                break;
            }
        }
        return pos;
    }

    /**
     * An open HTML block lives in its blockquote and list items: losing either (fewer {@code >} markers, or a
     * non-blank line indented less than the item's content) ends it before the line is looked at, while inside them
     * list markers are raw HTML text. True when the line was consumed as HTML block content.
     */
    private boolean continueHtmlInContainers( final String line, final int pos, final int bq ) {
        if ( bq < htmlBq ) {
            htmlType = 0;
            return false;
        }
        final int ind = countSpaces( line, pos, Integer.MAX_VALUE );
        final int cols = listStack.isEmpty() ? 0 : listStack.peek();
        if ( !isBlank( line, pos ) && ( ind < cols || countSpaces( line, 0, Integer.MAX_VALUE ) < htmlOuterCols ) ) {
            htmlType = 0;
            return false;
        }
        continueHtmlBlock( line, pos + Math.min( ind, cols ) );
        return true;
    }

    /** True when the marker spanning {@code from..end} is ordered with a start number other than 1. */
    private static boolean notNumberedOne( final String line, final int from, final int end ) {
        final char first = line.charAt( from );
        return first >= '0' && first <= '9' && Integer.parseInt( line.substring( from, end - 1 ) ) != 1;
    }

    /** Inside an HTML block nothing else is recognised: a fence here is raw HTML, not a code block. */
    private void continueHtmlBlock( final String line, final int pos ) {
        if ( htmlType >= 6 ? isBlank( line, pos ) : htmlEnds( htmlType, line, pos ) ) {
            htmlType = 0;
            prevParagraph = false;
        }
    }

    /** Starts an HTML block at {@code at} if the line opens one; true when the line was consumed as HTML. */
    private boolean startHtmlBlock( final String line, final int at ) {
        final int t = htmlStartType( line, at, prevParagraph );
        if ( t == 0 ) {
            return false;
        }
        htmlType = t < 6 && htmlEnds( t, line, at ) ? 0 : t;
        prevParagraph = false;
        return true;
    }

    private void tryOpenFence( final String line, final int pos, final int rel, final char c, final int bq ) {
        int end = pos + rel;
        while ( end < line.length() && line.charAt( end ) == c ) {
            end++;
        }
        final int run = end - ( pos + rel );
        if ( run < 3 ) {
            prevParagraph = true;
            return;
        }
        final String infoStr = line.substring( end ).trim();
        if ( infoStr.indexOf( c ) >= 0 ) {     // Flexmark refuses a marker character in the info string of either fence kind
            prevParagraph = true;
            return;
        }
        prevParagraph = false;
        inFence = true;
        fenceChar = c;
        fenceLen = run;
        bqDepth = bq;
        container = containerCols;
        openIndent = rel;
        info = FenceInfo.parse( infoStr );
        openLine = lineNo;
        content = new StringBuilder();
    }
}
