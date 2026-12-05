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
package com.wikantik.its.rest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wire-level round trip for {@code read_page} windowing (A3) over the admin MCP: {@code outline} lists the headings
 * with no body, {@code section} returns one section, and both carry the hash of the WHOLE page, equal to the full
 * read's. Also {@code diff_page} refusing {@code fromVersion}/{@code toVersion} (A5) and {@code write_pages} not
 * warning {@code related.unresolved} for a page created in the same batch (A6).
 */
@TestMethodOrder( MethodOrderer.OrderAnnotation.class )
public class McpReadWindowIT {

    private static final String PAGE = "McpReadWindowItFixture";
    private static final String CONTENT = "---\ntype: article\nsummary: Fixture page for the read_page windowing round trip test\n---\n"
            + "# Fixture\n\nintro\n\n## Alpha\n\nalpha text\n\n### Deep\n\ndeep text\n\n## Beta\n\nbeta text\n";

    private static McpSyncClient adminMcp;

    @BeforeAll
    static void setUp() {
        final String base = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        final String prefix = base.endsWith( "/" ) ? base : base + "/";
        adminMcp = McpClient.sync( HttpClientStreamableHttpTransport.builder( prefix )
                        .endpoint( "wikantik-admin-mcp" ).connectTimeout( Duration.ofSeconds( 15 ) ).build() )
                .clientInfo( new McpSchema.Implementation( "wikantik-it-mcp-read-window", "1.0.0" ) )
                .requestTimeout( Duration.ofSeconds( 30 ) )
                .initializationTimeout( Duration.ofSeconds( 30 ) )
                .build();
        adminMcp.initialize();
    }

    @AfterAll
    static void tearDown() {
        if ( adminMcp != null ) {
            adminMcp.close();
        }
    }

    @Test
    @Order( 1 )
    void outlineThenSectionCarryTheWholePageHash() {
        tool( "write_pages", Map.of( "pages", List.of( Map.of( "slug", PAGE, "content", CONTENT ) ) ) );
        final JsonObject full = read( Map.of( "slug", PAGE ) );

        final JsonObject outline = read( Map.of( "slug", PAGE, "outline", true ) );
        assertFalse( outline.has( "content" ), "outline carries no body: " + outline );
        final JsonArray rows = outline.getAsJsonArray( "outline" );
        assertEquals( 4, rows.size(), outline.toString() );
        final JsonObject alpha = rows.get( 1 ).getAsJsonObject();
        assertEquals( "Alpha", alpha.get( "text" ).getAsString() );
        assertEquals( 2, alpha.get( "level" ).getAsInt() );
        assertEquals( full.get( "contentHash" ).getAsString(), outline.get( "contentHash" ).getAsString() );
        assertEquals( full.get( "content" ).getAsString().length(), outline.get( "totalChars" ).getAsInt() );

        final JsonObject section = read( Map.of( "slug", PAGE, "section", "Alpha" ) );
        final String text = section.get( "content" ).getAsString();
        assertTrue( text.startsWith( "## Alpha" ) && text.contains( "### Deep" ) && !text.contains( "## Beta" ), text );
        assertTrue( section.get( "truncated" ).getAsBoolean() );
        assertEquals( alpha.get( "offset" ).getAsInt(), section.get( "offset" ).getAsInt() );
        assertEquals( full.get( "contentHash" ).getAsString(), section.get( "contentHash" ).getAsString(),
                "the hash is of the whole page, not of the section" );
        assertFalse( full.get( "contentHash" ).getAsString().startsWith( "sha256:" ) );
    }

    @Test
    @Order( 2 )
    void aUniqueHeadingPrefixResolvesAndNamesTheHeading() {
        final String page = PAGE + "Prefix";
        tool( "write_pages", Map.of( "pages", List.of( Map.of( "slug", page, "content",
                "---\ntype: article\nsummary: Fixture page for the heading prefix lookup round trip test\n---\n"
                + "# Log\n\n## SA-39: Blue/green: topology\n\nbody 39\n\n## SA-4: other\n\nbody 4\n" ) ) ) );
        final JsonObject section = read( Map.of( "slug", page, "section", "SA-39" ) );
        assertEquals( "SA-39: Blue/green: topology", section.get( "heading" ).getAsString(), section.toString() );
        assertTrue( section.get( "content" ).getAsString().contains( "body 39" ), section.toString() );
        assertFalse( section.get( "content" ).getAsString().contains( "body 4" ), section.toString() );
        final McpSchema.CallToolResult refused = adminMcp.callTool(
                new McpSchema.CallToolRequest( "read_page", Map.of( "slug", page, "section", "SA-3" ) ) );
        assertTrue( Boolean.TRUE.equals( refused.isError() ), "SA-3 must not match SA-39" );
    }

    @Test
    @Order( 2 )
    void anUnknownSectionIsRefusedListingTheHeadings() {
        final McpSchema.CallToolResult r = adminMcp.callTool(
                new McpSchema.CallToolRequest( "read_page", Map.of( "slug", PAGE, "section", "Nope" ) ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ), "refused" );
        final String t = ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text();
        assertTrue( t.contains( "Alpha" ) && t.contains( "Beta" ), t );
    }

    @Test
    @Order( 3 )
    void diffPageRefusesFromVersionToVersion() {
        final McpSchema.CallToolResult r = adminMcp.callTool( new McpSchema.CallToolRequest( "diff_page",
                Map.of( "slug", PAGE, "fromVersion", 1, "toVersion", 2 ) ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ), "refused" );
        final String t = ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text();
        assertTrue( t.contains( "version1" ) && t.contains( "version2" ), t );
    }

    @Test
    @Order( 4 )
    void aRelatedEntryInTheSameBatchRaisesNoUnresolvedWarning() {
        final String a = "McpReadWindowItRelA";
        final String b = "McpReadWindowItRelB";
        final String summary = "Fixture page for the related warning round trip test";
        final String out = tool( "write_pages", Map.of( "pages", List.of(
                Map.of( "slug", a, "content", "a body", "metadata", Map.of( "type", "article", "summary", summary,
                        "related", List.of( b ) ) ),
                Map.of( "slug", b, "content", "b body", "metadata", Map.of( "type", "article", "summary", summary,
                        "related", List.of( a ) ) ) ) ) );
        assertFalse( out.contains( "related.unresolved" ), out );
        assertEquals( 2, JsonParser.parseString( out ).getAsJsonObject().getAsJsonObject( "summary" )
                .get( "createdCount" ).getAsInt(), out );
    }

    private static JsonObject read( final Map< String, Object > args ) {
        return JsonParser.parseString( tool( "read_page", args ) ).getAsJsonObject();
    }

    private static String tool( final String name, final Map< String, Object > args ) {
        final McpSchema.CallToolResult result = adminMcp.callTool( new McpSchema.CallToolRequest( name, args ) );
        if ( result == null || result.content() == null || result.content().isEmpty() ) {
            return "";
        }
        return result.content().get( 0 ) instanceof McpSchema.TextContent tc ? tc.text() : "";
    }
}
