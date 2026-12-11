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
package com.wikantik.api.livevalues;

import com.wikantik.api.livevalues.LiveValueExpander.Resolution;

import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Line-based, code-aware Markdown scan that expands tokens only outside fenced code, indented code
 * and inline code spans. Inline code spans are matched per line only. Not thread-safe; one per call.
 */
final class MarkdownCodeScanner {

    private static final Pattern FENCE = Pattern.compile( "^\\s*(`{3,}|~{3,})(.*)$" );

    private final Function< String, Resolution > resolve;
    private char fenceChar;
    private int fenceLen;
    private boolean prevBlank = true;
    private boolean prevIndentedCode;
    private boolean listContext;

    MarkdownCodeScanner( final Function< String, Resolution > resolve ) {
        this.resolve = resolve;
    }

    String expand( final String markdown ) {
        final String[] lines = markdown.split( "\n", -1 );
        final StringBuilder out = new StringBuilder( markdown.length() );
        for( int i = 0; i < lines.length; i++ ) {
            out.append( processLine( lines[ i ] ) );
            if( i < lines.length - 1 ) {
                out.append( '\n' );
            }
        }
        return out.toString();
    }

    private String processLine( final String line ) {
        final String content = line.endsWith( "\r" ) ? line.substring( 0, line.length() - 1 ) : line;
        final boolean blank = content.isBlank();
        final String result = fenceChar != 0 ? insideFence( line, content ) : outsideFence( line, content, blank );
        prevBlank = blank;
        return result;
    }

    /**
     * The block-quote and list-marker prefix of a line: {@code (\\s*>)*(\\s*(marker)(?=\\s))*}, scanned by hand because
     * the equivalent regex recurses once per repetition and overflows the stack on a long {@code > > > ...} line.
     *
     * @param end        index just past the last quote or marker (0 when there is none)
     * @param listMarker whether the prefix ends with a list marker
     */
    private record Prefix( int end, boolean listMarker ) {
    }

    private static Prefix prefix( final String c ) {
        final int n = c.length();
        int end = 0;
        int i = 0;
        while( true ) {
            final int j = skipWhitespace( c, i );
            if( j < n && c.charAt( j ) == '>' ) {
                end = j + 1;
                i = end;
            } else {
                break;
            }
        }
        boolean list = false;
        while( true ) {
            final int k = listMarkerEnd( c, skipWhitespace( c, i ) );
            if( k < 0 ) {
                break;
            }
            end = k;
            i = k;
            list = true;
        }
        return new Prefix( end, list );
    }

    /**
     * Index of the whitespace character that follows a list marker ({@code -}, {@code *}, {@code +}, or digits then
     * {@code .} / {@code )}) starting at {@code j}, or -1 when there is no marker there.
     */
    private static int listMarkerEnd( final String c, final int j ) {
        final int n = c.length();
        int k = j;
        if( k < n && ( c.charAt( k ) == '-' || c.charAt( k ) == '*' || c.charAt( k ) == '+' ) ) {
            k++;
        } else {
            while( k < n && c.charAt( k ) >= '0' && c.charAt( k ) <= '9' ) {
                k++;
            }
            if( k == j || k >= n || ( c.charAt( k ) != '.' && c.charAt( k ) != ')' ) ) {
                return -1;
            }
            k++;
        }
        return k >= n || !isRegexSpace( c.charAt( k ) ) ? -1 : k;
    }

    /** Exactly the regex {@code \\s}: [ \\t\\n\\x0B\\f\\r], not every Unicode space. */
    private static boolean isRegexSpace( final char ch ) {
        return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\u000B' || ch == '\f' || ch == '\r';
    }

    private static int skipWhitespace( final String c, final int from ) {
        int i = from;
        while( i < c.length() && isRegexSpace( c.charAt( i ) ) ) {
            i++;
        }
        return i;
    }

    private static int prefixEnd( final String content ) {
        return prefix( content ).end();
    }

    private String insideFence( final String line, final String content ) {
        final Matcher fm = FENCE.matcher( content.substring( prefixEnd( content ) ) );
        if( fm.matches() && closesFence( fm.group( 1 ), fm.group( 2 ) ) ) {
            fenceChar = 0;
        }
        prevIndentedCode = false;
        return line;
    }

    private boolean closesFence( final String marker, final String info ) {
        return marker.charAt( 0 ) == fenceChar && marker.length() >= fenceLen && info.isBlank();
    }

    private String outsideFence( final String line, final String content, final boolean blank ) {
        final Prefix prefix = prefix( content );
        final int prefixEnd = prefix.end();
        final Matcher fm = FENCE.matcher( content.substring( prefixEnd ) );
        final String result;
        if( fm.matches() && opensFence( fm.group( 1 ), fm.group( 2 ) ) ) {
            fenceChar = fm.group( 1 ).charAt( 0 );
            fenceLen = fm.group( 1 ).length();
            result = line;
            prevIndentedCode = false;
        } else if( isIndentedCode( content, blank ) ) {
            result = line;
            prevIndentedCode = true;
        } else {
            result = expandOutsideInlineCode( line );
            prevIndentedCode = false;
        }
        updateListContext( content, prefix.listMarker(), blank );
        return result;
    }

    private static boolean opensFence( final String marker, final String info ) {
        return marker.charAt( 0 ) != '`' || info.indexOf( '`' ) < 0;
    }

    private boolean isIndentedCode( final String content, final boolean blank ) {
        final boolean indented = content.startsWith( "    " ) || content.startsWith( "\t" );
        return !blank && indented && !listContext && ( prevBlank || prevIndentedCode );
    }

    private void updateListContext( final String content, final boolean endsWithListMarker, final boolean blank ) {
        if( endsWithListMarker ) {
            listContext = true;
        } else if( !blank && !Character.isWhitespace( content.charAt( 0 ) ) ) {
            listContext = false;
        }
    }

    /** Expands one line, skipping inline code spans (matching backtick runs of equal length). */
    private String expandOutsideInlineCode( final String line ) {
        if( line.indexOf( '`' ) < 0 ) {
            return LiveValueExpander.expandText( line, resolve );
        }
        final StringBuilder out = new StringBuilder();
        int segStart = 0;
        int i = 0;
        while( i < line.length() ) {
            if( line.charAt( i ) != '`' ) {
                i++;
                continue;
            }
            final int runEnd = runEnd( line, i );
            final int close = findClosingRun( line, runEnd, runEnd - i );
            if( close < 0 ) {
                i = runEnd;
            } else {
                out.append( LiveValueExpander.expandText( line.substring( segStart, i ), resolve ) );
                out.append( line, i, close );
                segStart = close;
                i = close;
            }
        }
        out.append( LiveValueExpander.expandText( line.substring( segStart ), resolve ) );
        return out.toString();
    }

    /** Index just past the backtick run starting at {@code from}. */
    private static int runEnd( final String line, final int from ) {
        int e = from;
        while( e < line.length() && line.charAt( e ) == '`' ) {
            e++;
        }
        return e;
    }

    /** End index of the next backtick run of exactly {@code runLen}, or -1. */
    private static int findClosingRun( final String line, final int from, final int runLen ) {
        int k = from;
        while( k < line.length() ) {
            if( line.charAt( k ) != '`' ) {
                k++;
                continue;
            }
            final int e = runEnd( line, k );
            if( e - k == runLen ) {
                return e;
            }
            k = e;
        }
        return -1;
    }
}
