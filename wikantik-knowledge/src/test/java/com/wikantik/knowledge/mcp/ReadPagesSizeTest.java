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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@code read_pages} keeps its answer below the size an agent's client takes, and says what it left out. */
class ReadPagesSizeTest {

    private final PageManager pageManager = mock( PageManager.class );
    private final ReadPagesTool tool = new ReadPagesTool( pageManager, null );

    private void page( final String slug, final String text ) {
        when( pageManager.getPageWithoutMetadata( eq( slug ), anyInt() ) ).thenReturn( mock( Page.class ) );
        when( pageManager.getPureText( eq( slug ), anyInt() ) ).thenReturn( text );
    }

    private String read( final Map< String, Object > arguments ) {
        final McpSchema.CallToolResult result = tool.execute( arguments );
        assertFalse( Boolean.TRUE.equals( result.isError() ), result.content().toString() );
        return ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
    }

    private static JsonObject json( final String text ) {
        return JsonParser.parseString( text ).getAsJsonObject();
    }

    private static JsonObject entry( final JsonObject answer, final int i ) {
        return answer.getAsJsonArray( "pages" ).get( i ).getAsJsonObject();
    }

    private static List< String > headings( final JsonArray outline ) {
        return outline.asList().stream().map( e -> e.getAsJsonObject().get( "heading" ).getAsString() ).toList();
    }

    /** {@code n} records of about {@code chars} characters, each with a "Why" sub-section. */
    private static String log( final int n, final int chars ) {
        final StringBuilder sb = new StringBuilder( "---\ntitle: Log\n---\n# Log\n\nHow to use it.\n\n## Entries\n\n" );
        for ( int i = 1; i <= n; i++ ) {
            sb.append( "### SA-" ).append( i ).append( ": decision number " ).append( i ).append( "\n\n" )
                .append( "line of \"text\"\n".repeat( chars / 15 ) ).append( "\n#### Why\n\nBecause of " ).append( i ).append( ".\n\n" );
        }
        return sb.toString();
    }

    @Test
    void anAnswerThatFitsIsUnchanged() {
        page( "A", "# A\n\n" + "a".repeat( 20_000 ) );
        page( "B", "# B\n\n" + "b".repeat( 20_000 ) );
        final JsonObject answer = json( read( Map.of( "slugs", List.of( "A", "B" ) ) ) );
        assertEquals( java.util.Set.of( "pages" ), answer.keySet() );
        assertEquals( java.util.Set.of( "slug", "content" ), entry( answer, 0 ).keySet() );
        assertEquals( 20_005, entry( answer, 1 ).get( "content" ).getAsString().length() );
    }

    @Test
    void aPageThatIsTooLargeComesAsItsBeginningAndAnOutline() {
        final String text = log( 60, 3_000 );
        page( "Log", text );
        final String raw = read( Map.of( "slugs", List.of( "Log" ) ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );

        final JsonObject answer = json( raw );
        assertTrue( answer.get( "truncated" ).getAsBoolean() );
        assertTrue( answer.get( "hint" ).getAsString().contains( "full" ) );
        final JsonObject log = entry( answer, 0 );
        assertTrue( log.get( "truncated" ).getAsBoolean() );
        assertEquals( text.length(), log.get( "totalChars" ).getAsInt() );
        final String content = log.get( "content" ).getAsString();
        assertTrue( text.startsWith( content ) && content.contains( "How to use it." ), content );
        final List< String > headings = headings( log.getAsJsonArray( "outline" ) );
        assertEquals( "Log", headings.get( 0 ) );
        assertTrue( headings.contains( "SA-1: decision number 1" ) && headings.contains( "SA-60: decision number 60" ), headings.toString() );
    }

    @Test
    void everyOutlineEntryReadsItsOwnSection() {
        page( "Log", log( 20, 3_000 ) + "## Notes\n\nFirst notes.\n\n## Notes\n\nSecond notes.\n" );
        final JsonObject log = entry( json( read( Map.of( "slugs", List.of( "Log" ) ) ) ), 0 );
        final JsonArray outline = log.getAsJsonArray( "outline" );
        assertEquals( 25, outline.size(), "Log, Entries, 20 records, the first Why and both Notes" );
        assertEquals( "notes-2", headings( outline ).get( 24 ), "the second one goes by its anchor" );
        assertEquals( 19, log.get( "outlineOmitted" ).getAsInt(), "the other Whys have no name of their own" );
        final List< String > seen = new ArrayList<>();
        for ( final JsonElement e : outline ) {
            final JsonObject row = e.getAsJsonObject();
            final JsonObject section = entry( json( read( Map.of( "slugs", List.of( "Log" ), "full", true,
                    "heading", row.get( "heading" ).getAsString() ) ) ), 0 );
            final String content = section.get( "content" ).getAsString();
            assertEquals( row.get( "chars" ).getAsInt(), content.length(), row.toString() );
            seen.add( content );
        }
        assertEquals( outline.size(), seen.stream().distinct().count(), "no two entries read the same section" );
    }

    @Test
    void aSectionThatIsTooLargeOutlinesItsOwnSubSections() {
        page( "Log", log( 60, 3_000 ) + "## Other\n\nOther text.\n" );
        final JsonObject entries = entry( json( read( Map.of( "slugs", List.of( "Log" ), "heading", "Entries" ) ) ), 0 );
        assertEquals( "Entries", entries.get( "heading" ).getAsString() );
        assertTrue( entries.get( "truncated" ).getAsBoolean() );
        assertTrue( entries.get( "content" ).getAsString().startsWith( "## Entries" ) );
        final List< String > headings = headings( entries.getAsJsonArray( "outline" ) );
        assertEquals( "SA-1: decision number 1", headings.get( 0 ) );
        assertFalse( headings.contains( "Other" ), "only headings below the section" );
    }

    @Test
    void fullReturnsTheWholeTextWhateverItsSize() {
        final String text = log( 60, 3_000 );
        page( "Log", text );
        final JsonObject answer = json( read( Map.of( "slugs", List.of( "Log" ), "full", true ) ) );
        assertEquals( text, entry( answer, 0 ).get( "content" ).getAsString() );
        assertFalse( answer.has( "truncated" ) );
    }

    /** Every {@code full} answer a client could not show had been a batch, so it lifts the limit for one page only. */
    @Test
    void fullDoesNotLiftTheLimitForABatch() {
        page( "Big", log( 60, 3_000 ) );
        page( "Small", "# Small\n\n" + "a".repeat( 9_000 ) );
        final String raw = read( Map.of( "slugs", List.of( "Big", "Small" ), "full", true ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );
        final JsonObject answer = json( raw );
        assertTrue( answer.get( "truncated" ).getAsBoolean() );
        assertTrue( entry( answer, 0 ).get( "truncated" ).getAsBoolean() );
        assertFalse( entry( answer, 1 ).has( "truncated" ) );
        assertTrue( answer.get( "hint" ).getAsString().contains( "one page" ), answer.get( "hint" ).getAsString() );
    }

    @Test
    void fullCountsThePagesAskedForNotTheirRepeats() {
        final String text = log( 60, 3_000 );
        page( "Log", text );
        final JsonObject answer = json( read( Map.of( "slugs", List.of( "Log", " Log ", "" ), "full", true ) ) );
        assertEquals( text, entry( answer, 0 ).get( "content" ).getAsString() );
    }

    @Test
    void inABatchTheSmallPagesComeWholeAndInTheOrderAsked() {
        final String big = log( 60, 3_000 );
        page( "Big", big );
        page( "SmallOne", "# One\n\n" + "a".repeat( 9_000 ) );
        page( "SmallTwo", "# Two\n\n" + "b".repeat( 9_000 ) );
        final String raw = read( Map.of( "slugs", List.of( "Big", "SmallOne", "SmallTwo", "Gone" ) ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );
        final JsonObject answer = json( raw );
        assertTrue( entry( answer, 0 ).get( "truncated" ).getAsBoolean() );
        assertEquals( 9_007, entry( answer, 1 ).get( "content" ).getAsString().length() );
        assertEquals( 9_007, entry( answer, 2 ).get( "content" ).getAsString().length() );
        assertFalse( entry( answer, 1 ).has( "truncated" ) );
        assertEquals( "not_found", entry( answer, 3 ).get( "error" ).getAsString() );
    }

    /** Sizes of a real batch (stack hub, roadmap, agent coordination): only the largest has to be cut. */
    @Test
    void aBatchCutsNoMorePagesThanItMust() {
        page( "Hub", "# Hub\n\n## One\n\n" + "h".repeat( 16_700 ) + "\n\n## Two\n\nEnd.\n" );
        page( "Roadmap", "# Roadmap\n\n## One\n\n" + "r".repeat( 19_800 ) + "\n\n## Two\n\nEnd.\n" );
        page( "Coordination", "# Coordination\n\n## One\n\n" + "c".repeat( 27_500 ) + "\n\n## Two\n\nEnd.\n" );
        final String raw = read( Map.of( "slugs", List.of( "Hub", "Roadmap", "Coordination" ) ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );
        final JsonObject answer = json( raw );
        assertFalse( entry( answer, 0 ).has( "truncated" ) );
        assertFalse( entry( answer, 1 ).has( "truncated" ) );
        assertTrue( entry( answer, 2 ).get( "truncated" ).getAsBoolean() );
    }

    @Test
    void twentyLargePagesStillFit() {
        final List< String > slugs = new ArrayList<>();
        for ( int i = 0; i < 20; i++ ) {
            page( "Log" + i, log( 60, 3_000 ) );
            slugs.add( "Log" + i );
        }
        final String raw = read( Map.of( "slugs", slugs ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );
        final JsonObject answer = json( raw );
        assertEquals( 20, answer.getAsJsonArray( "pages" ).size() );
        final JsonObject last = entry( answer, 19 );
        assertFalse( last.get( "content" ).getAsString().isBlank() );
        assertEquals( "Entries", headings( last.getAsJsonArray( "outline" ) ).get( 1 ) );
        assertEquals( 122, last.getAsJsonArray( "outline" ).size() + last.get( "outlineOmitted" ).getAsInt(),
                "headings left out of the outline are counted" );
    }

    @Test
    void aLargePageWithoutHeadingsComesAsALongerBeginning() {
        page( "Transcript", "one line of \"talk\"\n".repeat( 5_000 ) );
        final String raw = read( Map.of( "slugs", List.of( "Transcript" ) ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );
        final JsonObject page = entry( json( raw ), 0 );
        assertTrue( page.get( "content" ).getAsString().length() > 10_000 );
        assertFalse( page.has( "outline" ) );
        assertTrue( page.get( "truncated" ).getAsBoolean() );
    }

    @Test
    void anAnswerJustBelowTheLimitIsNotCut() {
        page( "A", "a".repeat( AnswerSize.MAX_CHARS - 40 ) );
        final String raw = read( Map.of( "slugs", List.of( "A" ) ) );
        assertFalse( raw.contains( "truncated" ), "answer of " + raw.length() );
        assertTrue( raw.length() > AnswerSize.MAX_CHARS - 40 && raw.length() <= AnswerSize.MAX_CHARS );
    }

    /** The errors of a batch leave no room for the one page that has to be cut. */
    @Test
    void errorsThatFillTheAnswerDoNotHangTheCut() {
        page( "Log", log( 60, 3_000 ) );
        final Map< String, Object > arguments = Map.of( "slugs", List.of( "x".repeat( AnswerSize.MAX_CHARS ), "Log" ) );
        final JsonObject answer = assertTimeoutPreemptively( java.time.Duration.ofSeconds( 10 ), () -> json( read( arguments ) ) );
        assertTrue( entry( answer, 1 ).get( "truncated" ).getAsBoolean() );
    }

    @Test
    void theHeadingListsOfManyMissesFitToo() {
        final List< String > slugs = new ArrayList<>();
        for ( int i = 0; i < 20; i++ ) {
            page( "Log" + i, java.util.stream.IntStream.range( 0, 60 )
                .mapToObj( n -> "## A heading that takes up some room, number " + n + "\n\ntext\n\n" )
                .collect( java.util.stream.Collectors.joining() ) );
            slugs.add( "Log" + i );
        }
        page( "Log7", "## Only here\n\n" + "text ".repeat( 10_000 ) + "\n\n### Part one\n\nEnd.\n\n### Part two\n\nEnd.\n" );
        final String raw = assertTimeoutPreemptively( java.time.Duration.ofSeconds( 10 ),
                () -> read( Map.of( "slugs", slugs, "heading", "Only here" ) ) );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );
        final JsonObject miss = entry( json( raw ), 19 );
        assertEquals( "heading_not_found", miss.get( "error" ).getAsString() );
        assertEquals( 60, miss.getAsJsonArray( "headings" ).size() + miss.get( "headingsOmitted" ).getAsInt() );
        assertTrue( entry( json( raw ), 7 ).get( "content" ).getAsString().startsWith( "## Only here" ) );
    }

    @Test
    void aHeadingThatStartsWithAHashGoesByItsAnchor() {
        page( "A", "# A\n\n" + "a".repeat( 50_000 ) + "\n\n### #1 priority\n\nFirst things.\n\n#### #2 priority\n\nNext.\n" );
        final JsonObject a = entry( json( read( Map.of( "slugs", List.of( "A" ) ) ) ), 0 );
        assertEquals( List.of( "A", "1-priority" ), headings( a.getAsJsonArray( "outline" ) ) );
        assertEquals( 1, a.get( "outlineOmitted" ).getAsInt(), "an h4 has no anchor" );
        assertTrue( entry( json( read( Map.of( "slugs", List.of( "A" ), "heading", "1-priority" ) ) ), 0 )
                .get( "content" ).getAsString().contains( "First things." ) );
    }

    @Test
    void theOnlySubSectionIsListed() {
        page( "A", "# A\n\n" + "a\n".repeat( 25_000 ) + "\n## Far down\n\nEnd.\n" );
        final JsonObject a = entry( json( read( Map.of( "slugs", List.of( "A" ), "heading", "A" ) ) ), 0 );
        assertEquals( List.of( "Far down" ), headings( a.getAsJsonArray( "outline" ) ) );
    }

    @Test
    void aFullThatIsNoBooleanIsRefused() {
        page( "A", "text" );
        final Map< String, Object > arguments = new HashMap<>( Map.of( "slugs", List.of( "A" ), "full", "yes" ) );
        assertTrue( Boolean.TRUE.equals( tool.execute( arguments ).isError() ) );
    }
}
