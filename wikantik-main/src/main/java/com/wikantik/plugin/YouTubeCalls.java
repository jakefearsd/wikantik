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
package com.wikantik.plugin;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Finds {@code [{YouTube ...}]} calls in page Markdown without rendering the page, so the
 * server-side SEO output can announce the videos. Arguments go through the plugin manager's own
 * parser ({@link DefaultPluginManager#parseArgString}) and {@link YouTubeVideo#fromParams}, so a
 * call means here exactly what it means when rendered. Calls inside fenced code blocks and inline
 * code spans are ignored; a call must sit on one line.
 */
public final class YouTubeCalls {

    private static final Logger LOG = LogManager.getLogger( YouTubeCalls.class );

    /** Longest argument text a call may carry; bounds the work per opener so a line of openers stays linear. */
    private static final int MAX_ARGS = 4096;

    private YouTubeCalls() {
    }

    /** One call found in a line of text.
     *  @param start  offset of the first character of the call
     *  @param end    offset just past the call, including any trailing {@code ()}
     *  @param video  the validated video */
    public record Call( int start, int end, YouTubeVideo video ) {
    }

    /**
     * Every valid YouTube call in {@code markdownBody}, in document order.
     *
     * @param markdownBody the page body (frontmatter already removed); may be {@code null}
     * @return the videos; malformed calls are skipped with a warning
     */
    public static List< YouTubeVideo > find( final String markdownBody ) {
        final List< YouTubeVideo > out = new ArrayList<>();
        if( markdownBody == null ) {
            return out;
        }
        boolean fenced = false;
        for( final String line : markdownBody.split( "\r?\n" ) ) {
            if( isFence( line ) ) {
                fenced = !fenced;
            } else if( !fenced ) {
                scanLine( line ).forEach( c -> out.add( c.video() ) );
            }
        }
        return out;
    }

    /** True for a line that opens or closes a fenced code block. */
    public static boolean isFence( final String line ) {
        final String t = line.stripLeading();
        return t.startsWith( "```" ) || t.startsWith( "~~~" );
    }

    /**
     * The valid calls on one line, outside inline code spans. The caller tracks fenced blocks.
     *
     * @param line a single line of Markdown
     * @return the calls with their offsets in {@code line}
     */
    public static List< Call > scanLine( final String line ) {
        final List< Call > out = new ArrayList<>();
        if( !line.contains( "[{" ) ) {
            return out;
        }
        final String masked = maskInlineCode( line );
        int from = 0;
        int open;
        while( ( open = masked.indexOf( "[{", from ) ) >= 0 ) {
            final int[] span = matchCall( masked, open );   // { argsStart, argsEnd, callEnd } or null
            if( span == null ) {
                from = open + 1;
                continue;
            }
            final YouTubeVideo video = parse( masked.substring( span[ 0 ], span[ 1 ] ) );
            if( video != null ) {
                out.add( new Call( open, span[ 2 ], video ) );
            }
            from = span[ 2 ];
        }
        return out;
    }

    /**
     * Matches {@code [{ YouTube args }]} (optional trailing {@code ()}) at {@code open}, where args are
     * quoted values (which may hold braces and backslash escapes) or any character but {@code '} and {@code }}.
     * A hand-written scanner: the equivalent regex recursed per character and overflowed the stack.
     */
    private static int[] matchCall( final String s, final int open ) {
        final int n = s.length();
        int p = open + 2;
        while( p < n && isRegexSpace( s.charAt( p ) ) ) {
            p++;
        }
        if( !s.startsWith( "YouTube", p ) ) {
            return null;
        }
        final int argsStart = p + 7;
        if( argsStart < n && ( isWordChar( s.charAt( argsStart ) ) || s.charAt( argsStart ) == '.' ) ) {
            return null;
        }
        final int limit = Math.min( n, argsStart + MAX_ARGS );
        int q = argsStart;
        while( q < limit ) {
            final char c = s.charAt( q );
            if( c == '}' ) {
                break;
            }
            if( c != '\'' ) {
                q++;
                continue;
            }
            q++;   // inside a quoted value: ends at the first unescaped quote
            boolean closed = false;
            while( q < limit ) {
                final char d = s.charAt( q );
                if( d == '\\' ) {
                    if( q + 1 >= limit || isLineTerminator( s.charAt( q + 1 ) ) ) {
                        return null;
                    }
                    q += 2;
                } else if( d == '\'' ) {
                    q++;
                    closed = true;
                    break;
                } else {
                    q++;
                }
            }
            if( !closed ) {
                return null;
            }
        }
        if( q >= limit || s.charAt( q ) != '}' || q + 1 >= n || s.charAt( q + 1 ) != ']' ) {
            return null;
        }
        int end = q + 2;
        if( s.startsWith( "()", end ) ) {
            end += 2;
        }
        return new int[] { argsStart, q, end };
    }

    private static boolean isRegexSpace( final char c ) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    private static boolean isWordChar( final char c ) {
        return c == '_' || c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean isLineTerminator( final char c ) {
        return c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029';
    }

    private static YouTubeVideo parse( final String args ) {
        try {
            final Map< String, String > params = DefaultPluginManager.parseArgString( args );
            return YouTubeVideo.fromParams( params );
        } catch( final IllegalArgumentException e ) {
            LOG.warn( "Skipping malformed YouTube call: {}", e.getMessage() );
        } catch( final IOException e ) {
            LOG.warn( "Skipping YouTube call whose arguments could not be parsed: {}", e.getMessage(), e );
        }
        return null;
    }

    /**
     * Blanks inline code spans with spaces, keeping offsets stable. A span opens at a run of k backticks
     * and closes at the start of the next run of at least k backticks (the closer takes exactly k); a
     * run with no such successor opens nothing. Near-linear in the line length, unlike the regex it replaces.
     */
    static String maskInlineCode( final String line ) {
        final int n = line.length();
        if( line.indexOf( '`' ) < 0 ) {
            return line;
        }
        final int[] runEnd = new int[ n + 1 ];     // end (exclusive) of the backtick run containing i
        final int[] runIdx = new int[ n + 1 ];     // ordinal of the run containing i
        final int[] runStart = new int[ n + 1 ];
        final int[] runLen = new int[ n + 1 ];
        for( int i = n - 1; i >= 0; i-- ) {
            if( line.charAt( i ) == '`' ) {
                runEnd[ i ] = i + 1 < n && line.charAt( i + 1 ) == '`' ? runEnd[ i + 1 ] : i + 1;
            }
        }
        int runs = 0;
        for( int i = 0; i < n; i++ ) {
            if( line.charAt( i ) == '`' ) {
                if( i == 0 || line.charAt( i - 1 ) != '`' ) {
                    runStart[ runs ] = i;
                    runLen[ runs ] = runEnd[ i ] - i;
                    runs++;
                }
                runIdx[ i ] = runs - 1;
            }
        }
        final int[] maxAfter = new int[ runs + 1 ];   // longest run strictly after run r
        for( int r = runs - 2; r >= 0; r-- ) {
            maxAfter[ r ] = Math.max( maxAfter[ r + 1 ], runLen[ r + 1 ] );
        }
        final StringBuilder sb = new StringBuilder( line );
        int i = 0;
        while( i < n ) {
            if( line.charAt( i ) != '`' ) {
                i++;
                continue;
            }
            // The opener may take fewer than the whole run (the old regex backtracked its greedy run), leaving
            // the surplus backticks as the span's first content; that needs the surplus to be shorter than k.
            final int r = runIdx[ i ];
            final int k = Math.min( runEnd[ i ] - i, maxAfter[ r ] );
            int closer = -1;
            if( k > 0 && 2 * k > runEnd[ i ] - i ) {
                for( int c = r + 1; c < runs; c++ ) {
                    if( runLen[ c ] >= k ) {
                        closer = runStart[ c ];
                        break;
                    }
                }
            }
            if( closer < 0 ) {
                i++;   // a shorter run starting inside this one may still find a closer
                continue;
            }
            final int end = closer + k;
            for( int j = i; j < end; j++ ) {
                sb.setCharAt( j, ' ' );
            }
            i = end;
        }
        return sb.toString();
    }
}
