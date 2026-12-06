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
package com.wikantik.rest;

import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.ParsedPage;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Characterizes the pure metadata and link-rewriting helpers of {@link WikiPageFormatFilter} that the decomposition
 * moves into collaborators; reached through the filter's package-private statics, which stay.
 */
class WikiPageFormatFilterPureTest {

    private static ParsedPage parsed( final Map< String, Object > meta, final String body ) {
        return new ParsedPage( meta, body );
    }

    private static Page page( final String name, final Date modified ) {
        final Page p = Mockito.mock( Page.class );
        Mockito.when( p.getName() ).thenReturn( name );
        Mockito.when( p.getLastModified() ).thenReturn( modified );
        return p;
    }

    @Test
    void titleComesFromFrontmatterElseThePageName() {
        final Page p = page( "Slug", null );
        assertEquals( "Given", WikiPageFormatFilter.extractTitle( p, parsed( Map.of( "title", "Given" ), "" ) ) );
        assertEquals( "Slug", WikiPageFormatFilter.extractTitle( p, parsed( Map.of( "title", "  " ), "" ) ) );
        assertEquals( "Slug", WikiPageFormatFilter.extractTitle( p, parsed( Map.of(), "" ) ) );
    }

    @Test
    void summaryPrefersSummaryThenDescriptionThenFirstBodyParagraph() {
        assertEquals( "S", WikiPageFormatFilter.extractSummary( parsed( Map.of( "summary", "S", "description", "D" ), "b" ) ) );
        assertEquals( "D", WikiPageFormatFilter.extractSummary( parsed( Map.of( "description", "D" ), "b" ) ) );
        assertEquals( "one two", WikiPageFormatFilter.extractSummary(
                parsed( Map.of(), "# Heading\n\none\ntwo\n\nsecond para" ) ) );
        assertEquals( "", WikiPageFormatFilter.extractSummary( parsed( Map.of(), null ) ) );
    }

    @Test
    void summaryIsTruncatedWithAnEllipsisAt300Characters() {
        final String longText = "x".repeat( 400 );
        final String out = WikiPageFormatFilter.extractSummary( parsed( Map.of( "summary", longText ), "" ) );
        assertEquals( 300, out.length() );
        assertTrue( out.endsWith( "…" ) );
        assertEquals( "y".repeat( 300 ), WikiPageFormatFilter.extractSummary( parsed( Map.of( "summary", "y".repeat( 300 ) ), "" ) ) );
    }

    @Test
    void tagsAcceptListCsvAndBlank() {
        assertEquals( List.of(), WikiPageFormatFilter.extractTags( Map.of() ) );
        final List< Object > list = new ArrayList<>();
        list.add( " a " );
        list.add( null );
        list.add( 7 );
        assertEquals( List.of( "a", "7" ), WikiPageFormatFilter.extractTags( Map.of( "tags", list ) ) );
        assertEquals( List.of( "x", "y" ), WikiPageFormatFilter.extractTags( Map.of( "tags", "x, y,, " ) ) );
        assertEquals( List.of(), WikiPageFormatFilter.extractTags( Map.of( "tags", "   " ) ) );
    }

    @Test
    void createdFallsBackFromCreatedToDateToLastModified() {
        final Date modified = new Date( 5L );
        final Page p = page( "P", modified );
        final Date d = new Date( 9L );
        assertEquals( d, WikiPageFormatFilter.extractCreated( Map.of( "created", d ), p ) );
        assertEquals( 1763078400000L, WikiPageFormatFilter.extractCreated( Map.of( "created", "2025-11-14" ), p ).getTime() );
        assertEquals( d, WikiPageFormatFilter.extractCreated( Map.of( "date", d ), p ) );
        assertEquals( modified, WikiPageFormatFilter.extractCreated( Map.of(), p ) );
        final Map< String, Object > bad = new LinkedHashMap<>();
        bad.put( "created", "not-a-date" );
        assertEquals( modified, WikiPageFormatFilter.extractCreated( bad, p ) );
        bad.put( "date", d );
        assertEquals( d, WikiPageFormatFilter.extractCreated( bad, p ) );
    }

    @Test
    void leadingH1IsStrippedOnlyWhenItEqualsTheTitle() {
        assertEquals( "rest", WikiPageFormatFilter.stripLeadingH1( "\n# T\n\nrest", "T" ) );
        assertEquals( "", WikiPageFormatFilter.stripLeadingH1( "# T", "T" ) );
        assertEquals( "# Other\nx", WikiPageFormatFilter.stripLeadingH1( "# Other\nx", "T" ) );
        assertEquals( "plain", WikiPageFormatFilter.stripLeadingH1( "plain", "T" ) );
    }

    @Test
    void wikiLinksBecomeAbsoluteMarkdownLinks() {
        final String out = WikiPageFormatFilter.rewriteWikiLinks(
                "See [[My Page|alias]], [[Other#Head]], ![[Embed]], [[#Local]], [[file.png]] and `[[code]]`.",
                "https://w.example/", "Cur",
                t -> "Other".equals( t ) ? "Other" : t,
                f -> "file.png".equals( f ) );
        assertTrue( out.contains( "[alias](https://w.example/wiki/My%20Page)" ), out );
        assertTrue( out.contains( "(https://w.example/wiki/Other#" ), out );
        assertTrue( out.contains( "[Embedded: Embed](https://w.example/wiki/Embed)" ), out );
        assertTrue( out.contains( "(https://w.example/wiki/Cur#" ), out );
        assertTrue( out.contains( "https://w.example/attach/Cur/file.png" ), out );
        assertTrue( out.contains( "`[[code]]`" ), out );
    }

    @Test
    void internalLinksGetTheBaseButImagesExternalsAndPathsDoNot() {
        final String out = WikiPageFormatFilter.rewriteInternalLinks(
                "[a](Foo) ![i](pic) [e](https://x.y) [p](a/b) [h](#frag) [u]( ) [unterminated](Foo", "https://w.example" );
        assertTrue( out.contains( "[a](https://w.example/wiki/Foo)" ), out );
        assertTrue( out.contains( "![i](pic)" ), out );
        assertTrue( out.contains( "[e](https://x.y)" ), out );
        assertTrue( out.contains( "[p](a/b)" ), out );
        assertTrue( out.contains( "[h](#frag)" ), out );
        assertTrue( out.endsWith( "[unterminated](Foo" ), out );
        assertEquals( "[a](/wiki/Foo)", WikiPageFormatFilter.rewriteInternalLinks( "[a](Foo)", null ) );
    }
}
