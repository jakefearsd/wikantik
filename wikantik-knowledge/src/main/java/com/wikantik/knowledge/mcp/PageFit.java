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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fits the pages of one {@code read_pages} answer into {@link AnswerSize#MAX_CHARS}. The smallest come whole; a page
 * that does not fit is replaced by its beginning and an outline of its headings, from which the caller picks a section.
 */
final class PageFit {

    /** Most characters a page that was cut takes; less when many pages share the answer. */
    private static final int CUT_PAGE = 20_000;
    /** What is kept free for each larger page while the smaller ones are taken whole; a cut page may get more. */
    private static final int RESERVE = 6_000;
    /** How much of its beginning a page shows next to its outline: the frontmatter and what the page is about. */
    private static final int OPENING = 4_000;
    /** Room for the parts of an answer that hold no page: the hint, the flags and the brackets. */
    private static final int ENVELOPE = 600;

    /** Room for the fields of an entry besides its text and its headings. */
    private static final int ENTRY = 200;

    static final String HINT = "The pages marked truncated did not fit: their content is only the beginning. Read a section by "
            + "passing a heading from its outline as heading, or read the page on its own. full: true gives the whole text "
            + "of one page asked for alone.";

    /**
     * A page as read.
     *
     * @param entry   its entry in the answer; has no {@code content} when the read failed
     * @param text    the whole page, or null when the read failed
     * @param heading the heading whose section {@code content} holds, or null for the whole page
     */
    record Read( Map< String, Object > entry, String text, String heading ) {
        private String content() {
            return entry.get( "content" ) instanceof String s ? s : null;
        }
    }

    private PageFit() { }

    /** Cuts the entries of the largest pages until all of them fit. Returns whether any was cut. */
    static boolean fit( final List< Read > reads ) {
        if ( AnswerSize.of( Map.of( "pages", reads.stream().map( Read::entry ).toList() ) ) <= AnswerSize.MAX_CHARS ) {
            return false;
        }
        final List< Read > failed = reads.stream().filter( r -> r.content() == null ).toList();
        failed.forEach( r -> trimHeadings( r.entry(), AnswerSize.MAX_CHARS / 2 / failed.size() ) );
        final List< Read > pages = new ArrayList<>( reads.stream().filter( r -> r.content() != null ).toList() );
        pages.sort( Comparator.comparingInt( r -> AnswerSize.of( r.entry() ) ) );
        int left = AnswerSize.MAX_CHARS - ENVELOPE - failed.stream().mapToInt( r -> AnswerSize.of( r.entry() ) + 1 ).sum();
        for ( int i = 0; i < pages.size(); i++ ) {
            final int later = pages.size() - i - 1;
            final int size = AnswerSize.of( pages.get( i ).entry() ) + 1;
            if ( size > left - later * Math.min( RESERVE, left / ( later + 1 ) ) ) {
                final int share = Math.max( 0, Math.min( CUT_PAGE, left / ( later + 1 ) ) );
                pages.subList( i, pages.size() ).forEach( r -> cut( r, share ) );
                return true;
            }
            left -= size;
        }
        return false;
    }

    /** Shortens the heading list of a {@code heading_not_found} entry to {@code max} characters and counts what it left out. */
    private static void trimHeadings( final Map< String, Object > entry, final int max ) {
        if ( entry.get( "headings" ) instanceof List< ? > headings && AnswerSize.of( entry ) > max ) {
            final int kept = fitting( headings, max - ENTRY );
            entry.put( "headings", headings.subList( 0, kept ) );
            entry.put( "headingsOmitted", headings.size() - kept );
        }
    }

    /** Replaces the content of one page by its beginning and its outline, together at most about {@code max} characters. */
    private static void cut( final Read read, final int max ) {
        final String content = read.content();
        final Map< String, Object > entry = read.entry();
        entry.put( "truncated", true );
        entry.put( "totalChars", content.length() );
        final PageSections.Outline outline = PageSections.outline( read.text(), read.heading() );
        // One heading says little about what follows, so such a page shows a longer beginning instead.
        final int opening = outline.entries().size() > 1 ? Math.min( OPENING, max / 4 ) : max / 2;
        putOutline( entry, outline, max - opening );
        entry.put( "content", "" );
        final int room = max - AnswerSize.of( entry );
        entry.put( "content", beginning( content, outline.entries().size() > 1 ? Math.min( opening, room ) : room ) );
    }

    /** Lists as many heading levels, from the top, as fit into {@code max} characters, and counts the headings left out. */
    private static void putOutline( final Map< String, Object > entry, final PageSections.Outline outline, final int max ) {
        final int room = max - ENTRY - entry.get( "slug" ).toString().length();
        List< PageSections.Entry > shown = outline.entries();
        while ( shown.size() > 1 && AnswerSize.of( rows( shown ) ) > room ) {
            final int deepest = shown.stream().mapToInt( PageSections.Entry::level ).max().orElse( 0 );
            final List< PageSections.Entry > fewer = shown.stream().filter( e -> e.level() < deepest ).toList();
            shown = fewer.size() > 1 ? fewer : shown.subList( 0, Math.min( shown.size() - 1, fitting( rows( shown ), room ) ) );
        }
        if ( !shown.isEmpty() ) {
            entry.put( "outline", rows( shown ) );
        }
        if ( shown.size() < outline.total() ) {
            entry.put( "outlineOmitted", outline.total() - shown.size() );
        }
    }

    /** How many of the first {@code items} fit into {@code room} characters as a JSON list. */
    private static int fitting( final List< ? > items, final int room ) {
        int used = 2;
        int n = 0;
        while ( n < items.size() ) {
            used += AnswerSize.of( items.get( n ) ) + 1;
            if ( used > room ) {
                break;
            }
            n++;
        }
        return n;
    }

    private static List< Map< String, Object > > rows( final List< PageSections.Entry > entries ) {
        return entries.stream().map( PageFit::row ).toList();
    }

    private static Map< String, Object > row( final PageSections.Entry e ) {
        final Map< String, Object > row = new LinkedHashMap<>();
        row.put( "heading", e.heading() );
        row.put( "level", e.level() );
        row.put( "chars", e.chars() );
        return row;
    }

    /** The beginning of {@code text}, to the end of a line where possible, that takes at most {@code max} characters of JSON. */
    private static String beginning( final String text, final int max ) {
        int end = Math.min( text.length(), Math.max( 0, max ) );
        int size = AnswerSize.of( text.substring( 0, end ) );
        while ( size > max && end > 0 ) {
            end = Math.min( end - 1, (int) ( (long) end * max / size ) );
            size = AnswerSize.of( text.substring( 0, Math.max( 0, end ) ) );
        }
        end = Math.max( 0, end );
        final int line = text.lastIndexOf( '\n', end - 1 ) + 1;
        if ( line > end / 2 ) {
            end = line;
        } else if ( end > 0 && Character.isHighSurrogate( text.charAt( end - 1 ) ) ) {
            end--;
        }
        return text.substring( 0, end );
    }
}
