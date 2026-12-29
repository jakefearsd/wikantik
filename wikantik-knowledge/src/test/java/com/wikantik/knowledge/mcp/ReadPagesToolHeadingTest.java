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
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The {@code heading} parameter of read_pages: one section instead of the whole page. */
class ReadPagesToolHeadingTest {

    private static final String PAGE = "---\ntitle: Doc\ntags: [a]\n---\n# Doc\nIntro text.\n\n"
            + "## Hybrid Search (`search_wiki`)\nHybrid body.\n\n### Sub part\nSub body.\n\n"
            + "## Other\nOther body.\n\n```\n## Not a heading\n```\n\n## Other\nSecond other.\n";

    private PageManager pageManager;
    private ReadPagesTool tool;

    @BeforeEach
    void setUp() throws Exception {
        pageManager = mock( PageManager.class );
        tool = new ReadPagesTool( pageManager, null );
        when( pageManager.getPageWithoutMetadata( eq( "Doc" ), anyInt() ) ).thenReturn( mock( Page.class ) );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( PAGE );
    }

    private JsonObject entry( final Map< String, Object > args ) {
        final McpSchema.CallToolResult r = tool.execute( args );
        assertFalse( Boolean.TRUE.equals( r.isError() ), r.toString() );
        final JsonArray pages = JsonParser.parseString( ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text() )
                .getAsJsonObject().getAsJsonArray( "pages" );
        return pages.get( 0 ).getAsJsonObject();
    }

    private JsonObject read( final String heading ) {
        return entry( Map.of( "slugs", List.of( "Doc" ), "heading", heading ) );
    }

    @Test
    void schemaAdvertisesHeading() {
        assertTrue( ToolSchemas.properties( tool.definition().inputSchema() ).containsKey( "heading" ) );
    }

    @Test
    void sectionIncludesSubsectionsStopsAtNextSameLevelAndDropsFrontmatter() {
        final JsonObject e = read( "Hybrid Search (`search_wiki`)" );
        final String content = e.get( "content" ).getAsString();
        assertTrue( content.startsWith( "## Hybrid Search (`search_wiki`)" ), content );
        assertTrue( content.contains( "Hybrid body." ) && content.contains( "### Sub part" )
                && content.contains( "Sub body." ), content );
        assertFalse( content.contains( "Other body." ), content );
        assertFalse( content.contains( "title: Doc" ), content );
        assertEquals( "Hybrid Search (`search_wiki`)", e.get( "heading" ).getAsString() );
        assertFalse( e.has( "headingMatches" ) );
    }

    @Test
    void matchingIsCaseInsensitiveAndIgnoresEmphasisAndBackticks() {
        assertTrue( read( "  HYBRID SEARCH (search_wiki)  " ).get( "content" ).getAsString().contains( "Hybrid body." ) );
    }

    @Test
    void anchorFormIsAccepted() {
        assertTrue( read( "hybrid-search-searchwiki" ).get( "content" ).getAsString().contains( "Hybrid body." ) );
        assertTrue( read( "#sub-part" ).get( "content" ).getAsString().startsWith( "### Sub part" ) );
    }

    @Test
    void severalMatchesReturnTheFirstAndCountThem() {
        final JsonObject e = read( "other" );
        assertTrue( e.get( "content" ).getAsString().contains( "Other body." ) );
        assertFalse( e.get( "content" ).getAsString().contains( "Second other." ) );
        assertEquals( 2, e.get( "headingMatches" ).getAsInt() );
    }

    @Test
    void headingInsideAFencedCodeBlockIsNotAHeading() {
        final JsonObject e = read( "Not a heading" );
        assertEquals( "heading_not_found", e.get( "error" ).getAsString() );
    }

    @Test
    void unknownHeadingIsPerPageDataListingTheHeadings() {
        final JsonObject e = read( "nope" );
        assertEquals( "Doc", e.get( "slug" ).getAsString() );
        assertEquals( "heading_not_found", e.get( "error" ).getAsString() );
        assertFalse( e.has( "content" ) );
        final JsonArray headings = e.getAsJsonArray( "headings" );
        assertEquals( "Doc", headings.get( 0 ).getAsString() );
        assertEquals( "Hybrid Search (`search_wiki`)", headings.get( 1 ).getAsString() );
        assertEquals( "Sub part", headings.get( 2 ).getAsString() );
        assertEquals( 5, headings.size(), headings.toString() );
    }

    @Test
    void headingListIsCappedAtSixty() throws Exception {
        final StringBuilder sb = new StringBuilder();
        for ( int i = 0; i < 80; i++ ) sb.append( "## H" ).append( i ).append( "\ntext\n\n" );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( sb.toString() );
        assertEquals( 60, read( "zzz" ).getAsJsonArray( "headings" ).size() );
    }

    @Test
    void withoutHeadingTheWholePageIsReturned() {
        final String content = entry( Map.of( "slugs", List.of( "Doc" ) ) ).get( "content" ).getAsString();
        assertTrue( content.contains( "title: Doc" ) && content.contains( "Second other." ) );
    }

    @Test
    void aRestrictedPageStaysNotFoundWhenAHeadingIsGiven() throws Exception {
        final ReadPagesTool gated = new ReadPagesTool( pageManager, null, slug -> false );
        final JsonObject e = JsonParser.parseString( ( ( McpSchema.TextContent ) gated.execute(
                Map.of( "slugs", List.of( "Doc" ), "heading", "Other" ) ).content().get( 0 ) ).text() )
                .getAsJsonObject().getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject();
        assertEquals( "not_found", e.get( "error" ).getAsString() );
        assertFalse( e.has( "headings" ) );
    }

    @Test
    void aUniqueHeadingStartIsAcceptedWhenNoHeadingMatchesExactly() throws Exception {
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn(
                "# Log\n\n## SA-9: Nine\nnine\n\n## SA-92: Agents\nninety-two\n\n## SA-92\nexact\n" );
        assertEquals( "SA-9: Nine", read( "sa-9" ).get( "heading" ).getAsString(), "not SA-92" );
        assertEquals( "exact", read( "SA-92" ).get( "content" ).getAsString().lines().skip( 1 ).findFirst().orElse( "" ),
                "exact text wins over a longer heading" );
    }

    @Test
    void anAmbiguousHeadingStartIsNotFoundAndListsTheHeadings() throws Exception {
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn(
                "## Step one\na\n\n## Step two\nb\n" );
        final JsonObject e = read( "Step" );
        assertEquals( "heading_not_found", e.get( "error" ).getAsString() );
        assertEquals( 2, e.getAsJsonArray( "headings" ).size() );
    }
}
