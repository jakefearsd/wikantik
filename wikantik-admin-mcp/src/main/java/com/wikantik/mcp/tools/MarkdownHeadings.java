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
package com.wikantik.mcp.tools;

import java.util.ArrayList;
import java.util.List;

/** Finds the headings (ATX and setext) of a Markdown body, skipping lines inside fenced code blocks. */
final class MarkdownHeadings {

    /**
     * A heading: offset of its first line, level (1-6), the span of its text (trimmed, without the #'s or a
     * closing run of #'s), and the offset where the heading construct ends (end of the ATX line, or of the
     * setext underline).
     */
    record Heading( int lineStart, int level, int textStart, int textEnd, int endOffset ) {
        String text( final String body ) {
            return body.substring( textStart, textEnd );
        }
    }

    /** A list item line: such a line is never setext heading text (its --- underline is a thematic break). */
    private static final java.util.regex.Pattern LIST_ITEM = java.util.regex.Pattern.compile( "^(?:[-*+]|\\d{1,9}[.)])(?:\\s|$)" );

    private MarkdownHeadings() {
    }

    /** Headings outside fenced code blocks, in document order. */
    static List< Heading > scan( final String body ) {
        final List< Heading > out = new ArrayList<>();
        final LineState state = new LineState();
        int lineStart = 0;
        while ( lineStart <= body.length() ) {
            int lineEnd = body.indexOf( '\n', lineStart );
            if ( lineEnd < 0 ) {
                lineEnd = body.length();
            }
            final Heading h = state.accept( body, lineStart, lineEnd );
            if ( h != null ) {
                out.add( h );
            }
            lineStart = lineEnd + 1;
        }
        return out;
    }

    /** Fence and previous-line state carried from one line to the next. */
    private static final class LineState {
        private char fenceChar;
        private int fenceLen;
        private int prevStart = -1;   // start of the previous line when it can be a setext heading's text
        private int prevEnd = -1;

        Heading accept( final String body, final int lineStart, final int lineEnd ) {
            final String line = body.substring( lineStart, lineEnd );
            final String lead = line.stripLeading();
            final boolean indentOk = line.length() - lead.length() <= 3;
            Heading found = null;
            boolean candidate = false;
            if ( fenceChar != 0 ) {
                closeFenceIfEnds( lead, indentOk );
            } else if ( indentOk && fenceRun( lead ) >= 3 ) {
                fenceChar = lead.charAt( 0 );
                fenceLen = fenceRun( lead );
            } else if ( indentOk && lead.startsWith( "#" ) ) {
                found = atx( body, lineStart, lineEnd );
            } else if ( prevStart >= 0 && indentOk && isSetextUnderline( lead ) ) {
                found = setext( body, prevStart, prevEnd, lineEnd, lead.charAt( 0 ) == '=' ? 1 : 2 );
            } else {
                candidate = indentOk && !lead.isBlank() && !lead.startsWith( ">" ) && !lead.startsWith( "|" )
                    && !LIST_ITEM.matcher( lead ).find();
            }
            prevStart = candidate ? lineStart : -1;
            prevEnd = lineEnd;
            return found;
        }

        private void closeFenceIfEnds( final String lead, final boolean indentOk ) {
            final int run = fenceRun( lead );
            if ( indentOk && run >= fenceLen && lead.charAt( 0 ) == fenceChar && lead.substring( run ).isBlank() ) {
                fenceChar = 0;
            }
        }
    }

    private static boolean isSetextUnderline( final String lead ) {
        final String t = lead.stripTrailing();
        return !t.isEmpty() && ( t.chars().allMatch( c -> c == '=' ) || t.chars().allMatch( c -> c == '-' ) );
    }

    private static int fenceRun( final String lead ) {
        if ( lead.isEmpty() || ( lead.charAt( 0 ) != '`' && lead.charAt( 0 ) != '~' ) ) {
            return 0;
        }
        int n = 0;
        while ( n < lead.length() && lead.charAt( n ) == lead.charAt( 0 ) ) {
            n++;
        }
        return n;
    }

    private static Heading setext( final String body, final int textLineStart, final int textLineEnd,
                                   final int underlineEnd, final int level ) {
        final int[] span = trim( body, textLineStart, textLineEnd );
        return new Heading( textLineStart, level, span[ 0 ], span[ 1 ], underlineEnd );
    }

    private static Heading atx( final String body, final int lineStart, final int lineEnd ) {
        int p = lineStart;
        while ( p < lineEnd && body.charAt( p ) == ' ' ) {
            p++;
        }
        int level = 0;
        while ( p < lineEnd && body.charAt( p ) == '#' ) {
            level++;
            p++;
        }
        if ( level > 6 || p >= lineEnd || ( body.charAt( p ) != ' ' && body.charAt( p ) != '\t' ) ) {
            return null;
        }
        final int[] span = trim( body, p, lineEnd );
        final int textEnd = withoutClosingHashes( body, span[ 0 ], span[ 1 ] );
        return new Heading( lineStart, level, span[ 0 ], textEnd, lineEnd );
    }

    private static int[] trim( final String body, final int from, final int to ) {
        int start = from;
        int end = to;
        while ( start < end && Character.isWhitespace( body.charAt( start ) ) ) {
            start++;
        }
        while ( end > start && Character.isWhitespace( body.charAt( end - 1 ) ) ) {
            end--;
        }
        return new int[] { start, end };
    }

    /** End of the heading text once an optional closing run of #'s (preceded by a space) is dropped. */
    private static int withoutClosingHashes( final String body, final int start, final int end ) {
        int k = end;
        while ( k > start && body.charAt( k - 1 ) == '#' ) {
            k--;
        }
        if ( k == end || ( k > start && !Character.isWhitespace( body.charAt( k - 1 ) ) ) ) {
            return end;
        }
        return trim( body, start, k )[ 1 ];
    }

    /** End of the last non-blank line of the heading's section (or the end of the heading itself). */
    static int sectionInsertPoint( final String body, final List< Heading > headings, final Heading hit ) {
        int sectionEnd = body.length();
        for ( final Heading hd : headings ) {
            if ( hd.lineStart() > hit.lineStart() && hd.level() <= hit.level() ) {
                sectionEnd = hd.lineStart();
                break;
            }
        }
        int pos = sectionEnd;
        while ( pos > hit.endOffset() && Character.isWhitespace( body.charAt( pos - 1 ) ) ) {
            pos--;
        }
        return pos;
    }
}
