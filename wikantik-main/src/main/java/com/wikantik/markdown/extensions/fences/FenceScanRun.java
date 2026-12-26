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
import static com.wikantik.markdown.extensions.fences.FenceLines.skipBlockquoteMarker;
import static com.wikantik.markdown.extensions.fences.HtmlBlockRules.htmlEnds;
import static com.wikantik.markdown.extensions.fences.HtmlBlockRules.htmlStartType;

/**
 * One single-pass run of {@link RenderedFenceScanner#scan}: holds the open-fence, list-container and HTML-block
 * state and consumes the document one line at a time.
 */
final class FenceScanRun {

    private static final Pattern SETEXT_UNDERLINE = Pattern.compile( "(?:-+|=+)[ \\t]*" );

    private final List< String > lines;
    private final List< ScannedFence > out = new ArrayList<>();
    private final ListContainers lists = new ListContainers();
    private int lastBq;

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
    /** Whether the open paragraph is the one its list item opened with. */
    private boolean leadParagraph;
    /** Whether the previous line opened a list item and held nothing else. */
    private boolean emptyItem;
    /** Whether the line being processed lazily continues a paragraph whose item or blockquote it closed. */
    private boolean lazyNow;
    /** Position after the blockquote markers {@link #stripBlockquoteMarkers} last consumed. */
    private int scanPos;

    FenceScanRun( final List< String > lines ) {
        this.lines = lines;
    }

    List< ScannedFence > run() {
        for ( final String raw : lines ) {
            lineNo++;
            if ( inFence && continueFence( raw ) ) {
                continue;
            }
            processOrdinaryLine( FenceLines.expandTabs( raw, Integer.MAX_VALUE, true ) );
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
    private boolean continueFence( final String raw ) {
        final String line = FenceLines.expandTabs( raw, bqDepth, false );     // structure is decided on columns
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
            consumeFenceLine( raw, line, pos );
            return true;
        }
        // container ended without a closer: emit and re-process this line as ordinary text
        emitFence();
        return false;
    }

    private void consumeFenceLine( final String raw, final String line, final int from ) {
        int pos = from;
        final int ind = countSpaces( line, pos, Integer.MAX_VALUE );
        if ( ind <= MAX_FENCE_INDENT && isCloser( line, pos + ind, fenceChar, fenceLen ) ) {
            emitFence();
            return;
        }
        if ( container > 0 && isBlank( line, pos ) ) {
            content.append( '\n' );     // Flexmark empties a whitespace-only line inside a list item (not at top level or in a quote)
            return;
        }
        pos += countSpaces( line, pos, openIndent );
        content.append( rawContent( raw, line, pos ) ).append( '\n' );
    }

    /**
     * The content of a fence line as Flexmark keeps it: the container is stripped as columns (a tab straddling its
     * edge stays), the opener indent as literal spaces. Falls back to
     * {@code expanded} when the quote markers cannot be read from the raw line.
     */
    private String rawContent( final String raw, final String expanded, final int expandedPos ) {
        int pos = 0;
        for ( int d = 0; d < bqDepth; d++ ) {
            pos = skipBlockquoteMarker( raw, pos );
            if ( pos < 0 ) {
                return expanded.substring( expandedPos );
            }
        }
        final String inItem = FenceLines.stripColumns( raw, pos, container );
        return inItem.substring( countSpaces( inItem, 0, openIndent ) );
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
        if ( htmlType != 0 ) {
            final int htmlDepth = stripBlockquoteMarkers( line, htmlBq );
            if ( continueHtmlInContainers( line, scanPos, htmlDepth ) ) {
                return;
            }
        }
        final int bq = stripBlockquoteMarkers( line, Integer.MAX_VALUE );     // an HTML block that just ended: every marker counts again
        final int pos = enterContainers( line, scanPos, bq );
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
        startBlock( line, pos, rel, bq );
    }

    /**
     * Applies the blockquote depth {@code bq} and the list items to the line, sets {@link #lazyNow}, and returns the
     * position after the list markers.
     */
    private int enterContainers( final String line, final int from, final int bq ) {
        final boolean wasParagraph = prevParagraph;
        final boolean wasLazy = lazyParagraph;
        lazyParagraph = false;
        final boolean lostBlockquote = bq < lastBq;
        if ( bq != lastBq ) {
            outerCols = lists.topCols();
            lists.clear();
            lastBq = bq;
        }
        // A paragraph is only interrupted by what its own containers still match: a line that closed a blockquote
        // or list item (a lazy continuation line) starts blocks as if no paragraph were open.
        final int pos = lists.enter( line, from, isBlank( line, from ), prevParagraph && !lostBlockquote && !wasLazy, leadParagraph );
        trackLeadParagraph( wasParagraph, isBlank( line, pos ) );
        final boolean leftContainer = lostBlockquote || lists.poppedItem();
        // a text line that closed an item or blockquote the open paragraph lives in is a lazy continuation line:
        // the paragraph stays open, and still belongs to the closed container. A line that opens an item never is one:
        // its text starts a paragraph of that item
        lazyNow = wasParagraph && !lists.openedItem() && ( leftContainer || wasLazy );
        if ( leftContainer ) {
            prevParagraph = false;
        }
        return pos;
    }

    /** Sets {@link #leadParagraph} and {@link #emptyItem} for the line whose list items were just entered. */
    private void trackLeadParagraph( final boolean wasParagraph, final boolean blankRest ) {
        leadParagraph = lists.openedItem() || leadParagraph && ( wasParagraph || emptyItem && !lists.poppedItem() );
        emptyItem = lists.openedItem() && blankRest;
    }

    /** Handles a non-blank line indented at most {@link FenceLines#MAX_FENCE_INDENT} past its containers. */
    private void startBlock( final String line, final int pos, final int rel, final int bq ) {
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
        final int cols = lists.topCols();
        if ( !isBlank( line, pos ) && ( ind < cols || countSpaces( line, 0, Integer.MAX_VALUE ) < htmlOuterCols ) ) {
            htmlType = 0;
            return false;
        }
        continueHtmlBlock( line, pos + Math.min( ind, cols ) );
        return true;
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
        container = lists.cols();
        openIndent = rel;
        info = FenceInfo.parse( infoStr );
        openLine = lineNo;
        content = new StringBuilder();
    }
}
