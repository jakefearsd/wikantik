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
 * Wire-level round trip for {@code update_page} {@code edits} (A1/A2) over the admin MCP, on a page whose body
 * uses CRLF line endings like the production corpus: an {@code {old,new}} replace and an {@code {append}} keep
 * CRLF, a not-unique anchor is refused with its index and match count and saves nothing, and an edits-only call
 * needs no {@code expectedContentHash}.
 */
@TestMethodOrder( MethodOrderer.OrderAnnotation.class )
public class McpEditsIT {

    private static final String PAGE = "McpEditsItFixture";
    private static final String CONTENT = "---\r\ntype: article\r\nsummary: Fixture page for the update_page edits round trip test\r\n---\r\n"
            + "# Fixture\r\n\r\nalpha beta\r\ngamma delta\r\n\r\nrepeat\r\nrepeat\r\n";

    private static McpSyncClient adminMcp;

    @BeforeAll
    static void setUp() {
        final String base = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        final String prefix = base.endsWith( "/" ) ? base : base + "/";
        adminMcp = McpClient.sync( HttpClientStreamableHttpTransport.builder( prefix )
                        .endpoint( "wikantik-admin-mcp" ).connectTimeout( Duration.ofSeconds( 15 ) ).build() )
                .clientInfo( new McpSchema.Implementation( "wikantik-it-mcp-edits", "1.0.0" ) )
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
    void fixtureIsACrlfPage() {
        tool( "write_pages", Map.of( "pages", List.of( Map.of( "slug", PAGE, "content", CONTENT ) ) ) );
        assertTrue( raw().contains( "\r\n" ), "precondition: the stored page keeps CRLF: " + raw().replace( "\r", "\\r" ) );
    }

    @Test
    @Order( 2 )
    void replaceMatchesAcrossLfAndKeepsCrlf() {
        final JsonObject r = call( Map.of( "slug", PAGE,
                "edits", List.of( Map.of( "old", "alpha beta\ngamma delta", "new", "ALPHA\nGAMMA" ) ) ) );
        assertTrue( r.get( "updated" ).getAsBoolean(), "edit applied without a hash: " + r );
        final String after = raw();
        assertTrue( after.contains( "ALPHA\r\nGAMMA\r\n" ), "replaced, still CRLF: " + after.replace( "\r", "\\r" ) );
        assertFalse( after.replace( "\r\n", "" ).contains( "\r" ), "no stray CR" );
        assertFalse( after.contains( "alpha beta" ), after );
    }

    @Test
    @Order( 3 )
    void appendKeepsCrlf() {
        final JsonObject r = call( Map.of( "slug", PAGE, "edits", List.of( Map.of( "append", "The end." ) ) ) );
        assertTrue( r.get( "updated" ).getAsBoolean(), "append applied: " + r );
        final String after = raw();
        assertTrue( after.endsWith( "repeat\r\n\r\nThe end.\r\n" ), after.replace( "\r", "\\r" ) );
        assertFalse( after.replace( "\r\n", "" ).contains( "\n" ), "no bare LF in a CRLF page" );
    }

    @Test
    @Order( 4 )
    void aNotUniqueAnchorIsRefusedAndSavesNothing() {
        final String before = raw();
        final JsonObject r = call( Map.of( "slug", PAGE, "edits", List.of(
                Map.of( "append", "would be undone" ), Map.of( "old", "repeat", "new", "once" ) ) ) );
        assertFalse( r.get( "updated" ).getAsBoolean(), r.toString() );
        assertEquals( "edit not applied", r.get( "error" ).getAsString() );
        assertEquals( 1, r.get( "index" ).getAsInt() );
        assertEquals( 2, r.get( "matches" ).getAsInt() );
        assertEquals( before, raw(), "nothing saved, not even the edit before the failing one" );
    }

    @Test
    @Order( 5 )
    void aStaleSuppliedHashStillWins() {
        final JsonObject r = call( Map.of( "slug", PAGE, "expectedContentHash", "sha256:" + "0".repeat( 64 ),
                "edits", List.of( Map.of( "append", "x" ) ) ) );
        assertFalse( r.get( "updated" ).getAsBoolean(), r.toString() );
        assertEquals( "hash mismatch", r.get( "error" ).getAsString() );
    }

    @Test
    @Order( 6 )
    void insertAfterHeadingResolvesAUniquePrefixAndKeepsCrlf() {
        final String page = PAGE + "Prefix";
        tool( "write_pages", Map.of( "pages", List.of( Map.of( "slug", page, "content",
                "---\r\ntype: article\r\nsummary: Fixture page for the heading prefix edit round trip test\r\n---\r\n"
                + "# Log\r\n\r\n## SA-39: Blue/green: topology\r\n\r\nbody\r\n" ) ) ) );
        final JsonObject r = call( Map.of( "slug", page,
                "edits", List.of( Map.of( "insertAfterHeading", "SA-39", "text", "added" ) ) ) );
        assertTrue( r.get( "updated" ).getAsBoolean(), "prefix resolved: " + r );
        final String after = JsonParser.parseString( tool( "read_page", Map.of( "slug", page ) ) )
                .getAsJsonObject().get( "content" ).getAsString();
        assertTrue( after.endsWith( "body\r\n\r\nadded\r\n" ), after.replace( "\r", "\\r" ) );
        final JsonObject miss = call( Map.of( "slug", page,
                "edits", List.of( Map.of( "insertAfterHeading", "SA-3", "text", "no" ) ) ) );
        assertFalse( miss.get( "updated" ).getAsBoolean(), "SA-3 must not match SA-39: " + miss );
    }

    private static String raw() {
        final JsonObject read = JsonParser.parseString( tool( "read_page", Map.of( "slug", PAGE ) ) ).getAsJsonObject();
        return read.get( "content" ).getAsString();
    }

    private static JsonObject call( final Map< String, Object > args ) {
        return JsonParser.parseString( tool( "update_page", args ) ).getAsJsonObject();
    }

    private static String tool( final String name, final Map< String, Object > args ) {
        final McpSchema.CallToolResult result = adminMcp.callTool( new McpSchema.CallToolRequest( name, args ) );
        if ( result == null || result.content() == null || result.content().isEmpty() ) {
            return "";
        }
        return result.content().get( 0 ) instanceof McpSchema.TextContent tc ? tc.text() : "";
    }
}
