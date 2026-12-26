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

import static com.wikantik.markdown.extensions.fences.FenceLines.MAX_FENCE_INDENT;
import static com.wikantik.markdown.extensions.fences.FenceLines.countSpaces;
import static com.wikantik.markdown.extensions.fences.FenceLines.isBlank;
import static com.wikantik.markdown.extensions.fences.FenceLines.listMarkerEnd;

/**
 * The list items a {@link FenceScanRun} line sits in: the stack of their content columns, popped as lines dedent and
 * pushed as (possibly nested) list markers are consumed.
 */
final class ListContainers {

    private static final int MAX_LIST_SPACES = 4;

    private final FenceLines.IntStack stack = new FenceLines.IntStack();
    /** Total list-content columns of the line being processed (the top of the stack, plus new markers). */
    private int cols;
    /** Whether the line being processed closed a list item. */
    private boolean poppedItem;
    /** Whether the line being processed opened a list item. */
    private boolean openedItem;

    /** Content columns of the innermost open item, 0 when none. */
    int topCols() {
        return stack.isEmpty() ? 0 : stack.peek();
    }

    /** Forgets every open item (the blockquote depth changed). */
    void clear() {
        stack.clear();
    }

    /** Total list-content columns of the line last passed to {@link #enter}. */
    int cols() {
        return cols;
    }

    /** Whether the line last passed to {@link #enter} closed a list item. */
    boolean poppedItem() {
        return poppedItem;
    }

    /** Whether the line last passed to {@link #enter} opened a list item. */
    boolean openedItem() {
        return openedItem;
    }

    /**
     * Pops finished list items, strips the container indent and consumes any (nested) list markers; returns the new
     * position. {@code leadParagraph}: the open paragraph is the one its item opened with.
     */
    int enter( final String line, final int from, final boolean blank, final boolean inParagraph, final boolean leadParagraph ) {
        final int ind = countSpaces( line, from, Integer.MAX_VALUE );
        poppedItem = !blank && popFinished( ind );
        // an empty item cannot interrupt a paragraph of the container it continues, nor can an ordered one not
        // numbered 1, unless the paragraph is the one its item opened with (as Flexmark has it); a line that closed an item is a sibling or an outer item, not an interruption
        final boolean interrupting = inParagraph && !blank && !poppedItem;
        cols = topCols();
        final int start = from + Math.min( ind, cols );
        final int pos = consumeMarkers( line, start, interrupting, leadParagraph );
        openedItem = pos > start;
        return pos;
    }

    /** Pops the items the line is dedented out of; whether it popped any. */
    private boolean popFinished( final int ind ) {
        boolean popped = false;
        while ( !stack.isEmpty() && ind < stack.peek() ) {
            stack.pop();
            popped = true;
        }
        return popped;
    }

    /** Consumes list markers (possibly nested on one line), pushing each item's columns. */
    private int consumeMarkers( final String line, final int from, final boolean interruptingAtStart, final boolean anyNumber ) {
        int pos = from;
        boolean interrupting = interruptingAtStart;
        while ( true ) {
            final int rel = countSpaces( line, pos, Integer.MAX_VALUE );
            if ( rel > MAX_FENCE_INDENT ) {
                break;
            }
            final int m = listMarkerEnd( line, pos + rel );
            if ( m < 0 || FenceScanRun.isThematicBreak( line, pos + rel ) ) {     // "- - -" is a break, not items
                break;
            }
            int sp = countSpaces( line, m, Integer.MAX_VALUE );
            final boolean emptyRest = isBlank( line, m );
            if ( interrupting && ( emptyRest || !anyNumber && notNumberedOne( line, pos + rel, m ) ) ) {
                break;
            }
            interrupting = false;
            if ( emptyRest || sp > MAX_LIST_SPACES ) {
                sp = 1;
            }
            final int width = rel + ( m - ( pos + rel ) ) + sp;
            cols += width;
            stack.push( cols );
            pos += width;
            if ( emptyRest ) {
                break;
            }
        }
        return pos;
    }

    /** True when the marker spanning {@code from..end} is ordered with a start number other than 1. */
    private static boolean notNumberedOne( final String line, final int from, final int end ) {
        final char first = line.charAt( from );
        return first >= '0' && first <= '9' && Integer.parseInt( line.substring( from, end - 1 ) ) != 1;
    }
}
