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
package com.wikantik.citation;

import com.wikantik.api.frontmatter.FrontmatterParser;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Returns the body text under a given ATX heading-path (" > "-joined). Frontmatter is stripped
 * first. An empty heading-path returns the whole (frontmatter-stripped) body. Capture runs until
 * the next heading of equal-or-higher level. Returns empty when the path does not resolve.
 */
public final class MarkdownSectionExtractor {

    private static final Pattern ATX = Pattern.compile( "^ {0,3}(#{1,6})\\s+(.*?)(?:\\s+#+)?\\s*$" );

    private static final Pattern FENCE = Pattern.compile( "^ {0,3}(`{3,}|~{3,})([\\s\\S]*)$" );

    public Optional< String > sectionText( final String rawBody, final String headingPath ) {
        final String body = FrontmatterParser.parse( rawBody == null ? "" : rawBody ).body();
        if ( headingPath == null || headingPath.isBlank() ) { return Optional.of( body ); }
        final SectionScan scan = new SectionScan( normalizeWantPath( headingPath ) );
        final FenceTracker fence = new FenceTracker();
        for ( final String line : body.split( "\n", -1 ) ) {
            if ( fence.closes( line ) ) {
                scan.text( line );
                continue;
            }
            final Matcher m = fence.open() ? null : ATX.matcher( line );
            if ( m != null && m.matches() ) {
                if ( scan.heading( m.group( 1 ).length(), Spans.normalize( m.group( 2 ) ) ) ) {
                    return Optional.of( scan.capture.toString() );      // section ended
                }
            } else {
                scan.text( line );
            }
        }
        return scan.capture == null ? Optional.empty() : Optional.of( scan.capture.toString() );
    }

    /** Tracks whether the line being read is inside a fenced code block. */
    private static final class FenceTracker {
        private char fenceChar;   // 0 = outside a fenced code block
        private int fenceLen;

        boolean open() {
            return fenceChar != 0;
        }

        /** Notes an opener, and returns true when {@code line} is a closer: same character, at least as long, only whitespace after. */
        boolean closes( final String line ) {
            final Matcher f = FENCE.matcher( line );
            if ( !f.matches() ) {
                return false;
            }
            final String run = f.group( 1 );
            if ( fenceChar == 0 ) {
                // an opener; a backtick fence's info string may not itself contain a backtick
                if ( run.charAt( 0 ) != '`' || f.group( 2 ).indexOf( '`' ) < 0 ) {
                    fenceChar = run.charAt( 0 );
                    fenceLen = run.length();
                }
                return false;
            }
            if ( run.charAt( 0 ) == fenceChar && run.length() >= fenceLen && f.group( 2 ).isBlank() ) {
                fenceChar = 0;
                return true;
            }
            return false;
        }
    }

    /** The heading path and captured text of one pass over the body. */
    private static final class SectionScan {
        private final String[] want;
        private final Deque< String > path = new ArrayDeque<>();   // titles, shallow->deep
        private final Deque< Integer > levels = new ArrayDeque<>();
        private int captureLevel = -1;
        private StringBuilder capture;

        SectionScan( final String[] want ) {
            this.want = want;
        }

        /** Adds a heading; true when it ends the section being captured. */
        boolean heading( final int level, final String title ) {
            if ( capture != null && level <= captureLevel ) {
                return true;
            }
            closeDeeperHeadings( path, levels, level );
            levels.addLast( level );
            path.addLast( title );
            if ( capture == null && pathMatches( path, want ) ) {
                captureLevel = level;
                capture = new StringBuilder();
            }
            return false;
        }

        void text( final String line ) {
            if ( capture != null ) { capture.append( line ).append( '\n' ); }
        }
    }

    /** Splits and normalizes a " &gt; "-joined heading path into its comparable segments. */
    private static String[] normalizeWantPath( final String headingPath ) {
        final String[] want = headingPath.split( " > " );
        for ( int i = 0; i < want.length; i++ ) { want[ i ] = Spans.normalize( want[ i ] ); }
        return want;
    }

    /** Pops any tracked heading at or deeper than {@code level} off the shallow-&gt;deep path/levels stacks. */
    private static void closeDeeperHeadings( final Deque< String > path, final Deque< Integer > levels, final int level ) {
        while ( !levels.isEmpty() && levels.peekLast() >= level ) { levels.removeLast(); path.removeLast(); }
    }

    private static boolean pathMatches( final Deque< String > path, final String[] want ) {
        if ( path.size() != want.length ) { return false; }
        int i = 0;
        for ( final String seg : path ) { if ( !seg.equals( want[ i++ ] ) ) { return false; } }
        return true;
    }
}
