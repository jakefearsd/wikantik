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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Windowing for {@code read_page}: outline, one section, or a character window of the raw page text. */
final class PageWindow {

    /** Most headings listed when a requested section is unknown. */
    static final int MAX_LISTED_HEADINGS = 20;

    /** The selected text, its absolute start in the page, and whether it is less than the whole page. */
    record Slice( String content, int offset, boolean truncated ) {
    }

    private PageWindow() {
    }

    /** Null when the windowing arguments are usable, else why not. */
    static String badArguments( final Map< String, Object > arguments ) {
        for ( final String key : List.of( "offset", "limit" ) ) {
            final Object v = arguments.get( key );
            if ( v == null ) {
                continue;
            }
            // Infinity is "whole" to rint but no number; finite huge values saturate (agents pass a big limit for "to the end").
            if ( !( v instanceof Number n ) || n.doubleValue() != Math.rint( n.doubleValue() )
                    || !Double.isFinite( n.doubleValue() ) ) {
                return key + " must be an integer number of characters";
            }
            if ( "offset".equals( key ) && n.doubleValue() < 0 ) {
                return "offset must not be negative";
            }
            if ( "limit".equals( key ) && n.doubleValue() < 1 ) {
                return "limit must be at least 1";
            }
        }
        if ( Boolean.TRUE.equals( arguments.get( "outline" ) ) ) {
            for ( final String key : List.of( "section", "offset", "limit" ) ) {
                if ( arguments.get( key ) != null ) {
                    return "outline returns the headings only: drop " + key + ", or drop outline";
                }
            }
        }
        return null;
    }

    /** One {@code {level, text, offset}} per heading outside code fences. */
    static List< Map< String, Object > > outline( final String text ) {
        final int shift = bodyStart( text );
        final String body = text.substring( shift );
        final List< Map< String, Object > > out = new ArrayList<>();
        for ( final MarkdownHeadings.Heading hd : MarkdownHeadings.scan( body ) ) {
            final Map< String, Object > row = new LinkedHashMap<>();
            row.put( "level", hd.level() );
            row.put( "text", hd.text( body ) );
            row.put( "offset", shift + hd.lineStart() );
            out.add( row );
        }
        return out;
    }

    /** Offset where the body starts: after a leading {@code ---} frontmatter block, else 0 (so YAML never reads as a heading). */
    static int bodyStart( final String text ) {
        if ( !text.startsWith( "---\n" ) && !text.startsWith( "---\r\n" ) ) {
            return 0;
        }
        int lineStart = text.indexOf( '\n' ) + 1;
        while ( lineStart < text.length() ) {
            int lineEnd = text.indexOf( '\n', lineStart );
            if ( lineEnd < 0 ) {
                lineEnd = text.length();
            }
            if ( text.substring( lineStart, lineEnd ).strip().equals( "---" ) ) {
                return Math.min( text.length(), lineEnd + 1 );
            }
            lineStart = lineEnd + 1;
        }
        return 0;
    }

    /** The heading text as {@code insertAfterHeading} compares it: leading hashes dropped, stripped. */
    static String wantedHeading( final String raw ) {
        return raw.replaceFirst( "^\\s*#+", "" ).strip();
    }

    /**
     * The section under the heading named {@code section} (with its subsections), or null when the name matches
     * none or several headings; {@link #sectionRefusal} explains which.
     */
    static Slice section( final String page, final String section ) {
        final int shift = bodyStart( page );
        final String text = page.substring( shift );
        final List< MarkdownHeadings.Heading > headings = MarkdownHeadings.scan( text );
        final String wanted = wantedHeading( section );
        final List< MarkdownHeadings.Heading > hits = HeadingLookup.find( text, headings, wanted );
        if ( hits.size() != 1 ) {
            return null;
        }
        final MarkdownHeadings.Heading hit = hits.get( 0 );
        int end = text.length();
        for ( final MarkdownHeadings.Heading hd : headings ) {
            if ( hd.lineStart() > hit.lineStart() && hd.level() <= hit.level() ) {
                end = hd.lineStart();
                break;
            }
        }
        return new Slice( text.substring( hit.lineStart(), end ), shift + hit.lineStart(), true );
    }

    /** The refusal text for a section that is unknown or ambiguous, listing up to 20 headings. */
    static String sectionRefusal( final String page, final String section ) {
        final String text = page.substring( bodyStart( page ) );
        final String wanted = wantedHeading( section );
        final List< MarkdownHeadings.Heading > headings = MarkdownHeadings.scan( text );
        final List< MarkdownHeadings.Heading > hits = HeadingLookup.find( text, headings, wanted );
        if ( hits.size() > 1 ) {
            final boolean exact = hits.stream().allMatch( hd -> hd.text( text ).equals( wanted.strip() ) );
            final String why = exact
                ? "section '" + wanted + "' matches " + hits.size() + " headings; read it with offset/limit (see outline)"
                : "section '" + wanted + "' is the start of " + hits.size() + " headings; give more of the text";
            return why + ". Matching headings (up to " + MAX_LISTED_HEADINGS + "): " + listed( text, hits );
        }
        return "no heading '" + wanted + "' in the page. Available headings (up to " + MAX_LISTED_HEADINGS + "): "
            + listed( text, headings );
    }

    /** Full text of the heading that {@code section} resolves to, or null when it resolves to none or several. */
    static String sectionHeading( final String page, final String section ) {
        final String text = page.substring( bodyStart( page ) );
        final List< MarkdownHeadings.Heading > hits =
            HeadingLookup.find( text, MarkdownHeadings.scan( text ), wantedHeading( section ) );
        return hits.size() == 1 ? hits.get( 0 ).text( text ) : null;
    }

    /** Up to {@link #MAX_LISTED_HEADINGS} headings as {@code ## Text}, joined by {@code |}. */
    static String listed( final String text, final List< MarkdownHeadings.Heading > headings ) {
        final List< String > names = new ArrayList<>();
        for ( final MarkdownHeadings.Heading hd : headings ) {
            if ( names.size() < MAX_LISTED_HEADINGS ) {
                names.add( "#".repeat( hd.level() ) + " " + hd.text( text ) );
            }
        }
        return String.join( " | ", names );
    }

    /** A window of {@code base} (clamped to its bounds); {@code limit} null means to the end. */
    static Slice window( final String base, final int baseOffset, final int offset, final Integer limit,
                         final int totalChars ) {
        final int from = Math.max( 0, Math.min( offset, base.length() ) );
        final int to = limit == null ? base.length() : (int) Math.min( base.length(), (long) from + Math.max( 0, limit ) );
        return new Slice( base.substring( from, to ), baseOffset + from, to - from < totalChars );
    }
}
