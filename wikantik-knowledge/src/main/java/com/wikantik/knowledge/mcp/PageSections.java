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
package com.wikantik.knowledge.mcp;

import com.vladsch.flexmark.ast.Heading;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Document;
import com.vladsch.flexmark.util.ast.Node;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.export.HeadingSlugs;
import com.wikantik.parser.markdown.FlexmarkParsers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Cuts one section out of a page's Markdown for {@code read_pages}: the heading line through the line before the next
 * heading of the same or a higher level, so its sub-sections come with it. The page is parsed as Markdown, so a
 * {@code ## } line inside a fenced code block is not a heading. A heading is found by its text (case-insensitive,
 * ignoring emphasis and backticks) or by the anchor the page view gives it ({@link HeadingSlugs}), the fragment of
 * a section URL; failing both, by its start when only one heading starts that way ({@code SA-92}).
 */
final class PageSections {

    /** How many heading titles a not-found answer lists, so the caller can pick one. */
    static final int MAX_LISTED_HEADINGS = 60;

    private static final Parser PARSER = FlexmarkParsers.builder().build();
    private static final Pattern EMPHASIS = Pattern.compile( "[*_~`]" );
    private static final Pattern WHITESPACE = Pattern.compile( "\\s+" );

    private PageSections() { }

    /**
     * The section a heading query selects.
     *
     * @param title the matched heading's text as written (emphasis and backticks kept)
     * @param markdown the section, from its heading line to just before the next same-or-higher heading
     * @param matches how many headings matched the query; the first one is returned
     */
    record Section( String title, String markdown, int matches ) { }

    /**
     * One heading of an outline.
     *
     * @param heading what {@link #find} takes to return exactly this section: the heading's text, or its anchor when
     *                another heading comes first for that text
     * @param level   1 to 6
     * @param chars   the length of the section, sub-sections included
     */
    record Entry( String heading, int level, int chars ) { }

    /**
     * @param entries the headings {@link #find} can select, in document order. A repeated heading without an anchor of
     *                its own (the page view numbers only h2 and h3) is left out; its text comes with the section above it.
     * @param total   how many headings there are, the ones left out included
     */
    record Outline( List< Entry > entries, int total ) { }

    /** The section's match, or {@code null} when no heading matches. Frontmatter is never part of the result. */
    static Section find( final String pageText, final String query ) {
        final String body = pageText.substring( FrontmatterParser.bodyOffset( pageText ) );
        final Document doc = parse( body );
        final List< Heading > headings = headings( doc );
        final Match match = match( headings, HeadingSlugs.viewAnchors( doc ), query );
        return match == null ? null : new Section( match.heading().getText().toString().strip(),
                section( body, headings, match.heading() ), match.count() );
    }

    /** The page's headings, or with {@code within} only those inside the section that query selects; in document order. */
    static Outline outline( final String pageText, final String within ) {
        final String body = pageText.substring( FrontmatterParser.bodyOffset( pageText ) );
        final Document doc = parse( body );
        final List< Heading > headings = headings( doc );
        final Map< Heading, String > anchors = HeadingSlugs.viewAnchors( doc );
        List< Heading > shown = headings;
        if ( within != null ) {
            final Match match = match( headings, anchors, within );
            if ( match == null ) {
                return new Outline( List.of(), 0 );
            }
            final int from = headings.indexOf( match.heading() ) + 1;
            shown = headings.subList( from, from + below( headings, match.heading() ) );
        }
        final Map< String, Heading > selected = new HashMap<>();
        for ( final Heading h : headings ) {
            selected.putIfAbsent( normalize( h.getText().toString() ), h );
            if ( anchors.get( h ) != null ) {
                selected.putIfAbsent( anchors.get( h ), h );
            }
        }
        final List< Entry > entries = new ArrayList<>();
        for ( final Heading h : shown ) {
            final String title = h.getText().toString().strip();
            // A query loses a leading '#', so a title that starts with one cannot select its heading.
            final boolean byTitle = !title.startsWith( "#" ) && selected.get( normalize( title ) ) == h;
            final String name = byTitle ? title : anchors.get( h );
            if ( name != null && !name.isBlank() && selected.get( normalize( name ) ) == h ) {
                entries.add( new Entry( name, h.getLevel(), section( body, headings, h ).length() ) );
            }
        }
        return new Outline( entries, shown.size() );
    }

    /** How many headings directly after {@code heading} are below it. */
    private static int below( final List< Heading > headings, final Heading heading ) {
        int n = 0;
        for ( int i = headings.indexOf( heading ) + 1; i < headings.size() && headings.get( i ).getLevel() > heading.getLevel(); i++ ) {
            n++;
        }
        return n;
    }

    /** From the heading's line to just before the next heading that is not below it. */
    private static String section( final String body, final List< Heading > headings, final Heading heading ) {
        final int next = headings.indexOf( heading ) + 1 + below( headings, heading );
        final int end = next < headings.size() ? headings.get( next ).getStartOffset() : body.length();
        return body.substring( heading.getStartOffset(), end ).stripTrailing();
    }

    /** The heading a query selects and how many matched. */
    private record Match( Heading heading, int count ) { }

    private static Match match( final List< Heading > headings, final Map< Heading, String > anchors, final String query ) {
        final String wanted = normalize( query.startsWith( "#" ) ? query.substring( 1 ) : query );
        Heading first = null;
        int matches = 0;
        for ( final Heading h : headings ) {
            final String anchor = anchors.get( h );
            if ( normalize( h.getText().toString() ).equals( wanted ) || anchor != null && anchor.equals( wanted ) ) {
                matches++;
                if ( first == null ) {
                    first = h;
                }
            }
        }
        if ( first == null ) {
            first = uniqueStart( headings, wanted );
            matches = 1;
        }
        return first == null ? null : new Match( first, matches );
    }

    /**
     * The only heading that starts with {@code wanted} and does not continue its last word or number ({@code SA-9} is
     * not {@code SA-92: ...}), or null when there is none or more than one.
     */
    private static Heading uniqueStart( final List< Heading > headings, final String wanted ) {
        if ( wanted.isEmpty() ) {
            return null;
        }
        final List< Heading > starts = headings.stream().filter( h -> {
            final String title = normalize( h.getText().toString() );
            return title.startsWith( wanted ) && title.length() > wanted.length()
                    && !Character.isLetterOrDigit( title.charAt( wanted.length() ) );
        } ).toList();
        return starts.size() == 1 ? starts.get( 0 ) : null;
    }

    /** Heading titles in document order, at most {@link #MAX_LISTED_HEADINGS}. */
    static List< String > titles( final String pageText ) {
        final String body = pageText.substring( FrontmatterParser.bodyOffset( pageText ) );
        return headings( parse( body ) ).stream().map( h -> h.getText().toString().strip() )
                .limit( MAX_LISTED_HEADINGS ).toList();
    }

    private static Document parse( final String body ) {
        return FlexmarkParsers.parseBounded( PARSER, body, "read_pages heading" );
    }

    private static List< Heading > headings( final Document doc ) {
        final List< Heading > out = new ArrayList<>();
        for ( final Node n : doc.getDescendants() ) {
            if ( n instanceof Heading h ) {
                out.add( h );
            }
        }
        return out;
    }

    private static String normalize( final String text ) {
        return WHITESPACE.matcher( EMPHASIS.matcher( text ).replaceAll( "" ) ).replaceAll( " " )
                .strip().toLowerCase( Locale.ROOT );
    }
}
