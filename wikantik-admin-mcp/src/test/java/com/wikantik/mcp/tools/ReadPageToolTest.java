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

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ReadPageToolTest {

    private PageManager pageManager;
    private ReadPageTool tool;

    @BeforeEach
    void setUp() {
        pageManager = mock( PageManager.class );
        tool = new ReadPageTool( pageManager );
    }

    private static Page pageStub( final int version ) {
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( version );
        when( page.getLastModified() ).thenReturn( new Date( 0L ) );
        return page;
    }

    private static String text( final McpSchema.CallToolResult result ) {
        return ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
    }

    @Test
    void toolNameAndDefinition() {
        assertEquals( "read_page", tool.name() );
        assertNotNull( tool.definition() );
        assertNotNull( tool.definition().inputSchema() );
    }

    @Test
    void blankPageNameIsAnError() {
        assertTrue( Boolean.TRUE.equals( tool.execute( Map.of( "slug", "  " ) ).isError() ) );
    }

    @Test
    void aVersionOutsideTheIntRangeIsRefusedEchoingTheCallersValue() {
        for ( final long v : new long[] { -( 1L << 40 ), 1L << 40, 4294967297L } ) {
            final var result = tool.execute( Map.of( "slug", "PageA", "version", v ) );
            assertTrue( Boolean.TRUE.equals( result.isError() ), "version " + v );
            assertTrue( text( result ).contains( String.valueOf( v ) ), text( result ) );
        }
    }

    @Test
    void missingPageReportsExistsFalse() {
        final var result = tool.execute( Map.of( "slug", "NoSuchPage" ) );

        assertFalse( Boolean.TRUE.equals( result.isError() ) );
        final String json = text( result );
        assertTrue( json.contains( "\"exists\"" ) && json.contains( "false" ) );
    }

    @Test
    void happyPath_returnsBodyVersionAndHash() {
        final Page page = pageStub( 7 );
        when( pageManager.getPageWithoutMetadata( eq( "PageA" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "PageA" ), anyInt() ) ).thenReturn( "body of A" );

        final String json = text( tool.execute( Map.of( "slug", "PageA" ) ) );

        assertTrue( json.contains( "body of A" ), "body must be returned" );
        assertTrue( json.contains( "\"version\"" ) && json.contains( "7" ), "version must be returned" );
        assertTrue( json.contains( "contentHash" ), "update_page's optimistic-lock hash must be returned" );
    }

    @Test
    void usesMetadataFreeAccessor_neverTriggersAFullMarkupParse() {
        // read_page needs existence, version and lastModified — all of which come straight off the
        // provider's page info. getPage() additionally runs CachingProvider's refreshMetadata(),
        // parsing the whole page through the markup pipeline to populate variables this tool never
        // reads. The body it does return comes from getPureText(), not from that parse.
        final Page page = pageStub( 1 );
        when( pageManager.getPageWithoutMetadata( eq( "PageA" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "PageA" ), anyInt() ) ).thenReturn( "body" );

        tool.execute( Map.of( "slug", "PageA" ) );

        verify( pageManager ).getPageWithoutMetadata( eq( "PageA" ), anyInt() );
        verify( pageManager, never() ).getPage( eq( "PageA" ), anyInt() );
    }

    @Test
    void readPageToolReturnsRawToken() {
        // read_page is the authoring read: an editor must see (and save back) the token, never its value.
        final Page page = pageStub( 2 );
        when( pageManager.getPageWithoutMetadata( eq( "PageA" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "PageA" ), anyInt() ) )
                .thenReturn( "---\nsummary: Over {{wiki:articles|round=100}}\n---\nWe hold {{wiki:articles}} pages" );

        final String json = text( tool.execute( Map.of( "slug", "PageA" ) ) );

        assertTrue( json.contains( "{{wiki:articles|round" ), json );
        assertTrue( json.contains( "{{wiki:articles}}" ), json );
    }

    @Test
    void aBlankSlugIsRefusedWithoutTouchingThePageManager() {
        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "  " ) );
        assertTrue( result.isError() );
        verifyNoInteractions( pageManager );
    }

    @Test
    void aPageWithNoTextReadsAsEmptyWithTheEmptyHash() {
        final Page hollow = pageStub( 3 );
        when( pageManager.getPageWithoutMetadata( eq( "Hollow" ), anyInt() ) ).thenReturn( hollow );
        when( pageManager.getPureText( eq( "Hollow" ), anyInt() ) ).thenReturn( null );

        final var json = com.google.gson.JsonParser.parseString( text( tool.execute( Map.of( "slug", "Hollow" ) ) ) )
            .getAsJsonObject();

        assertEquals( "", json.get( "content" ).getAsString() );
        assertEquals( McpToolUtils.computeContentHash( "" ), json.get( "contentHash" ).getAsString() );
        assertEquals( 3, json.get( "version" ).getAsInt() );
    }

    @Test
    void theContentHashIsTheOneUpdatePageExpects() {
        final Page stub = pageStub( 1 );
        when( pageManager.getPageWithoutMetadata( eq( "P" ), anyInt() ) ).thenReturn( stub );
        when( pageManager.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "body text" );

        final var json = com.google.gson.JsonParser.parseString( text( tool.execute( Map.of( "slug", "P" ) ) ) )
            .getAsJsonObject();

        assertEquals( McpToolUtils.computeContentHash( "body text" ), json.get( "contentHash" ).getAsString() );
        assertEquals( "1970-01-01T00:00:00Z", json.get( "lastModified" ).getAsString() );
    }

    private static final String HEADED = "---\ntitle: T\n---\n# Top\nintro\n## Alpha\nalpha body\n### Deep\ndeep body\n## Beta\nbeta body\n";

    private com.google.gson.JsonObject readJson( final Map< String, Object > args ) {
        final Page page = pageStub( 4 );
        when( pageManager.getPageWithoutMetadata( eq( "Doc" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( HEADED );
        final java.util.Map< String, Object > all = new java.util.HashMap<>( args );
        all.put( "slug", "Doc" );
        return com.google.gson.JsonParser.parseString( text( tool.execute( all ) ) ).getAsJsonObject();
    }

    @Test
    void defaultReadHasNoWindowingFields() {
        final var json = readJson( Map.of() );
        assertFalse( json.has( "totalChars" ) || json.has( "truncated" ) );
        assertEquals( HEADED, json.get( "content" ).getAsString() );
    }

    @Test
    void outlineListsHeadingsWithOffsetsAndNoBody() {
        final var json = readJson( Map.of( "outline", true ) );
        assertFalse( json.has( "content" ) );
        final var outline = json.getAsJsonArray( "outline" );
        assertEquals( 4, outline.size() );
        final var second = outline.get( 1 ).getAsJsonObject();
        assertEquals( 2, second.get( "level" ).getAsInt() );
        assertEquals( "Alpha", second.get( "text" ).getAsString() );
        assertEquals( HEADED.indexOf( "## Alpha" ), second.get( "offset" ).getAsInt() );
        assertEquals( HEADED.length(), json.get( "totalChars" ).getAsInt() );
        assertEquals( McpToolUtils.computeContentHash( HEADED ), json.get( "contentHash" ).getAsString() );
    }

    @Test
    void sectionReturnsThatSectionWithItsSubsectionsAndTheWholePageHash() {
        final var json = readJson( Map.of( "section", "Alpha" ) );
        assertEquals( "## Alpha\nalpha body\n### Deep\ndeep body\n", json.get( "content" ).getAsString() );
        assertTrue( json.get( "truncated" ).getAsBoolean() );
        assertEquals( HEADED.length(), json.get( "totalChars" ).getAsInt() );
        assertEquals( HEADED.indexOf( "## Alpha" ), json.get( "offset" ).getAsInt() );
        assertEquals( McpToolUtils.computeContentHash( HEADED ), json.get( "contentHash" ).getAsString() );
    }

    @Test
    void sectionMatchesWithOrWithoutTheHashMarks() {
        assertEquals( "### Deep\ndeep body\n", readJson( Map.of( "section", "### Deep" ) ).get( "content" ).getAsString() );
    }

    @Test
    void anUnknownSectionIsRefusedListingTheHeadings() {
        final Page page = pageStub( 4 );
        when( pageManager.getPageWithoutMetadata( eq( "Doc" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( HEADED );
        final var result = tool.execute( Map.of( "slug", "Doc", "section", "Nope" ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        final String t = text( result );
        assertTrue( t.contains( "Alpha" ) && t.contains( "Beta" ) && t.contains( "Deep" ), t );
    }

    @Test
    void offsetAndLimitWindowTheRawText() {
        final var json = readJson( Map.of( "offset", 4, "limit", 10 ) );
        assertEquals( HEADED.substring( 4, 14 ), json.get( "content" ).getAsString() );
        assertTrue( json.get( "truncated" ).getAsBoolean() );
        assertEquals( HEADED.length(), json.get( "totalChars" ).getAsInt() );
        assertEquals( 4, json.get( "offset" ).getAsInt() );
    }

    @Test
    void aWindowCoveringTheWholePageIsNotTruncated() {
        final var json = readJson( Map.of( "offset", 0, "limit", 100000 ) );
        assertFalse( json.get( "truncated" ).getAsBoolean() );
        assertEquals( HEADED, json.get( "content" ).getAsString() );
    }

    @Test
    void definitionDocumentsWindowingAndTheHashIsBareHex() {
        final String schema = tool.definition().inputSchema().toString();
        assertTrue( schema.contains( "section" ) && schema.contains( "offset" ) && schema.contains( "limit" )
                && schema.contains( "outline" ) );
        final String all = tool.definition().toString();
        assertFalse( all.contains( "sha256:" ), all );
        assertTrue( all.contains( "WHOLE page" ) );
    }

    @Test
    void aBundledSystemPageSaysSo() {
        final com.wikantik.api.managers.SystemPageRegistry reg = mock( com.wikantik.api.managers.SystemPageRegistry.class );
        when( reg.isSystemPage( "Doc" ) ).thenReturn( true );
        when( reg.isMcpEditable( "Doc" ) ).thenReturn( false );
        final ReadPageTool withReg = new ReadPageTool( pageManager, reg );
        final Page page = pageStub( 4 );
        when( pageManager.getPageWithoutMetadata( eq( "Doc" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( "x" );
        final var json = com.google.gson.JsonParser.parseString( text( withReg.execute( Map.of( "slug", "Doc" ) ) ) ).getAsJsonObject();
        assertTrue( json.get( "systemPage" ).getAsBoolean() );
        assertTrue( json.has( "hint" ) );
    }

    @Test
    void anMcpEditableSystemPageIsNotFlagged() {
        final com.wikantik.api.managers.SystemPageRegistry reg = mock( com.wikantik.api.managers.SystemPageRegistry.class );
        when( reg.isSystemPage( "Doc" ) ).thenReturn( true );
        when( reg.isMcpEditable( "Doc" ) ).thenReturn( true );
        final ReadPageTool withReg = new ReadPageTool( pageManager, reg );
        final Page page = pageStub( 4 );
        when( pageManager.getPageWithoutMetadata( eq( "Doc" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( "x" );
        final var json = com.google.gson.JsonParser.parseString( text( withReg.execute( Map.of( "slug", "Doc" ) ) ) ).getAsJsonObject();
        assertFalse( json.has( "systemPage" ) || json.has( "hint" ) );
    }

    @Test
    void anOrdinaryPageCarriesNoSystemPageField() {
        assertFalse( readJson( Map.of() ).has( "systemPage" ) );
    }

    private String refusal( final Map< String, Object > extra ) {
        final Page page = pageStub( 4 );
        when( pageManager.getPageWithoutMetadata( eq( "Doc" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( HEADED );
        final java.util.Map< String, Object > all = new java.util.HashMap<>( extra );
        all.put( "slug", "Doc" );
        final var result = tool.execute( all );
        assertTrue( Boolean.TRUE.equals( result.isError() ), extra.toString() );
        return text( result );
    }

    @Test
    void aHugeFiniteLimitStillMeansToTheEnd() {
        org.junit.jupiter.api.Assertions.assertNull( PageWindow.badArguments( Map.of( "limit", 1e10 ) ) );
        org.junit.jupiter.api.Assertions.assertNull( PageWindow.badArguments( Map.of( "limit", 9999999999L ) ) );
    }

    @Test
    void badWindowsAreRefused() {
        assertTrue( refusal( Map.of( "limit", 0 ) ).contains( "limit must be at least 1" ) );
        assertTrue( refusal( Map.of( "limit", -5 ) ).contains( "limit" ) );
        assertTrue( refusal( Map.of( "offset", -1 ) ).contains( "offset must not be negative" ) );
        assertTrue( refusal( Map.of( "offset", "10" ) ).contains( "offset must be an integer" ) );
        assertTrue( refusal( Map.of( "limit", 2.5 ) ).contains( "limit must be an integer" ) );
        assertTrue( refusal( Map.of( "limit", Double.POSITIVE_INFINITY ) ).contains( "limit must be an integer" ) );
        assertTrue( refusal( Map.of( "offset", Double.NaN ) ).contains( "offset must be an integer" ) );
        assertTrue( refusal( Map.of( "outline", true, "section", "Alpha" ) ).contains( "drop section" ) );
        assertTrue( refusal( Map.of( "outline", true, "offset", 3 ) ).contains( "drop offset" ) );
        assertTrue( refusal( Map.of( "outline", true, "limit", 3 ) ).contains( "drop limit" ) );
    }

    @Test
    void anOffsetPastTheEndReturnsEmptyTruncatedWithTheClampedOffset() {
        final var json = readJson( Map.of( "offset", 100000 ) );
        assertEquals( "", json.get( "content" ).getAsString() );
        assertTrue( json.get( "truncated" ).getAsBoolean() );
        assertEquals( HEADED.length(), json.get( "offset" ).getAsInt() );
    }

    @Test
    void anAmbiguousSectionIsRefused() {
        final Page page = pageStub( 4 );
        final String twice = "# A\nx\n## Dup\ny\n## Dup\nz\n";
        when( pageManager.getPageWithoutMetadata( eq( "Dup" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Dup" ), anyInt() ) ).thenReturn( twice );
        final var result = tool.execute( Map.of( "slug", "Dup", "section", "Dup" ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        assertTrue( text( result ).contains( "matches 2 headings" ), text( result ) );
    }

    @Test
    void sectionPlusOffsetAndLimitWindowWithinTheSection() {
        final var json = readJson( Map.of( "section", "Alpha", "offset", 3, "limit", 5 ) );
        final int start = HEADED.indexOf( "## Alpha" );
        assertEquals( HEADED.substring( start + 3, start + 8 ), json.get( "content" ).getAsString() );
        assertEquals( start + 3, json.get( "offset" ).getAsInt() );
        assertTrue( json.get( "truncated" ).getAsBoolean() );
    }

    @Test
    void outlineOffsetsPointAtTheHeadingLineInACrlfPageWithFrontmatter() {
        final String crlf = "---\r\ntitle: T\r\n---\r\n# Top\r\ntext\r\n## Sub\r\nmore\r\n";
        final Page page = pageStub( 1 );
        when( pageManager.getPageWithoutMetadata( eq( "Crlf" ), anyInt() ) ).thenReturn( page );
        when( pageManager.getPureText( eq( "Crlf" ), anyInt() ) ).thenReturn( crlf );
        final var json = com.google.gson.JsonParser.parseString(
                text( tool.execute( Map.of( "slug", "Crlf", "outline", true ) ) ) ).getAsJsonObject();
        final var rows = json.getAsJsonArray( "outline" );
        assertEquals( 2, rows.size(), json.toString() );
        for ( final var row : rows ) {
            final int off = row.getAsJsonObject().get( "offset" ).getAsInt();
            assertTrue( crlf.startsWith( "#", off ), "offset " + off + " must be a heading line start" );
        }
        assertEquals( "Sub", rows.get( 1 ).getAsJsonObject().get( "text" ).getAsString() );
        final var sec = com.google.gson.JsonParser.parseString(
                text( tool.execute( Map.of( "slug", "Crlf", "section", "Sub" ) ) ) ).getAsJsonObject();
        assertEquals( "## Sub\r\nmore\r\n", sec.get( "content" ).getAsString() );
    }

    private com.google.gson.JsonObject readSection( final String page, final String section ) {
        final Page stub = pageStub( 1 );
        when( pageManager.getPageWithoutMetadata( eq( "P" ), anyInt() ) ).thenReturn( stub );
        when( pageManager.getPureText( eq( "P" ), anyInt() ) ).thenReturn( page );
        final var result = tool.execute( Map.of( "slug", "P", "section", section ) );
        return com.google.gson.JsonParser.parseString( text( result ) ).getAsJsonObject();
    }

    private static final String LOG = "# Log\n## SA-3: three\nt\n## SA-39: Blue/green: topology\nb\n## Setup\ns\n## Setup on Linux\nl\n";

    @Test
    void sectionResolvesByUniquePrefixAndReportsTheFullHeading() {
        final var json = readSection( LOG, "SA-39" );
        assertEquals( "## SA-39: Blue/green: topology\nb\n", json.get( "content" ).getAsString() );
        assertEquals( "SA-39: Blue/green: topology", json.get( "heading" ).getAsString() );
        assertEquals( "SA-39: Blue/green: topology", readSection( LOG, "## sa-39 " ).get( "heading" ).getAsString() );
    }

    @Test
    void prefixMatchesWhenTheNextCharacterIsPunctuation() {
        assertEquals( "SA-3: three", readSection( LOG, "SA-3" ).get( "heading" ).getAsString() );
    }

    @Test
    void prefixBoundaryRefusesSa3AgainstOnlySa39() {
        final Page stub = pageStub( 1 );
        when( pageManager.getPageWithoutMetadata( eq( "P" ), anyInt() ) ).thenReturn( stub );
        when( pageManager.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "## SA-39: x\nb\n" );
        final var result = tool.execute( Map.of( "slug", "P", "section", "SA-3" ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        assertTrue( text( result ).contains( "no heading" ) && text( result ).contains( "SA-3" ), text( result ) );
    }

    @Test
    void anAmbiguousPrefixIsRefusedListingTheCandidates() {
        final Page stub = pageStub( 1 );
        when( pageManager.getPageWithoutMetadata( eq( "P" ), anyInt() ) ).thenReturn( stub );
        when( pageManager.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "## Setup a\nx\n## Setup b\ny\n## Other\n" );
        final var result = tool.execute( Map.of( "slug", "P", "section", "Setup" ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        final String t = text( result );
        assertTrue( t.contains( "start of 2 headings" ) && t.contains( "Setup a" ) && t.contains( "Setup b" )
            && !t.contains( "Other" ), t );
    }

    @Test
    void anExactHeadingBeatsAPrefixMatch() {
        final var json = readSection( LOG, "Setup" );
        assertEquals( "Setup", json.get( "heading" ).getAsString() );
        assertEquals( "## Setup\ns\n", json.get( "content" ).getAsString() );
    }

    @Test
    void prefixResolvesOnACrlfPage() {
        final var json = readSection( "# T\r\n## SA-39: x\r\nb\r\n## Z\r\n", "SA-39" );
        assertEquals( "SA-39: x", json.get( "heading" ).getAsString() );
        assertEquals( "## SA-39: x\r\nb\r\n", json.get( "content" ).getAsString() );
    }

    @Test
    void anUnterminatedFrontmatterBlockIsAllBodyAsThePageParserTreatsIt() {
        assertEquals( 0, PageWindow.bodyStart( "---\ntitle: T\n# not closed\n" ) );
        assertEquals( 4 + "title: T\n".length() + 4, PageWindow.bodyStart( "---\ntitle: T\n---\n# H\n" ) );
    }

    @Test
    void defaultReadKeepsExactlyThePreChangeKeys() {
        assertEquals( java.util.Set.of( "pageName", "exists", "content", "contentHash", "version", "lastModified" ),
                readJson( Map.of() ).keySet() );
    }
}
