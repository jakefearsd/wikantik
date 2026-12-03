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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds {@code [{YouTube ...}]} calls in page Markdown without rendering the page, so the
 * server-side SEO output can announce the videos. Arguments go through the plugin manager's own
 * parser ({@link DefaultPluginManager#parseArgString}) and {@link YouTubeVideo#fromParams}, so a
 * call means here exactly what it means when rendered. Calls inside fenced code blocks and inline
 * code spans are ignored; a call must sit on one line.
 */
public final class YouTubeCalls {

    private static final Logger LOG = LogManager.getLogger( YouTubeCalls.class );

    /** {@code [{YouTube args}]} with an optional trailing {@code ()}; quoted values may contain braces. */
    private static final Pattern CALL = Pattern.compile(
            "\\[\\{\\s*YouTube(?![\\w.])((?:'(?:\\\\.|[^'\\\\])*'|[^'}])*)\\}\\](?:\\(\\))?" );
    private static final Pattern INLINE_CODE = Pattern.compile( "(`+)(?:(?!\\1).)+?\\1" );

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
        final Matcher m = CALL.matcher( maskInlineCode( line ) );
        while( m.find() ) {
            final YouTubeVideo video = parse( m.group( 1 ) );
            if( video != null ) {
                out.add( new Call( m.start(), m.end(), video ) );
            }
        }
        return out;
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

    /** Blanks inline code spans with spaces, keeping offsets stable. */
    private static String maskInlineCode( final String line ) {
        final Matcher m = INLINE_CODE.matcher( line );
        final StringBuilder sb = new StringBuilder( line );
        while( m.find() ) {
            for( int i = m.start(); i < m.end(); i++ ) {
                sb.setCharAt( i, ' ' );
            }
        }
        return sb.toString();
    }
}
