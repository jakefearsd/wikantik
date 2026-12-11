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

import com.wikantik.mcp.ToolSchemas;

import com.google.gson.Gson;
import io.modelcontextprotocol.spec.McpSchema;
import com.wikantik.TestEngine;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DiffPageToolTest {

    private TestEngine engine;
    private DiffPageTool tool;
    private final Gson gson = new Gson();

    @BeforeEach
    void setUp() {
        engine = TestEngine.build();
        tool = new DiffPageTool( engine, engine.getManager( PageManager.class ),
                engine.getManager( DifferenceManager.class ) );
    }

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testDiffNonexistentPage() {
        final Map< String, Object > args = new HashMap<>();
        args.put( "slug", "NoSuchPageXyz" );
        args.put( "version1", 1 );
        args.put( "version2", 2 );

        final McpSchema.CallToolResult result = tool.execute( args );
        assertTrue( result.isError() );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertTrue( json.contains( "Page not found" ) );
    }

    @Test
    void testStripHtml() {
        assertEquals( "hello\nworld", DiffPageTool.stripHtml( "hello<br/>world" ) );
        assertEquals( "plain text", DiffPageTool.stripHtml( "<b>plain</b> <i>text</i>" ) );
        assertEquals( "a < b & c", DiffPageTool.stripHtml( "a &lt; b &amp; c" ) );
        assertEquals( "", DiffPageTool.stripHtml( "" ) );
        assertEquals( "", DiffPageTool.stripHtml( null ) );
    }

    @Test
    void testStripHtmlBlockElements() {
        // Closing block tags add \n — with existing \n, duplicates collapse to \n\n
        assertEquals( "paragraph\n\ncontent", DiffPageTool.stripHtml( "<p>paragraph</p>\ncontent" ) );
        assertEquals( "div\n\ncontent", DiffPageTool.stripHtml( "<div>div</div>\ncontent" ) );
        assertEquals( "row\n\ncell", DiffPageTool.stripHtml( "<tr>row</tr>\ncell" ) );
        assertEquals( "item\n\nnext", DiffPageTool.stripHtml( "<li>item</li>\nnext" ) );
    }

    @Test
    void testStripHtmlEntityDecoding() {
        assertEquals( "\"quoted\"", DiffPageTool.stripHtml( "&quot;quoted&quot;" ) );
        assertEquals( "it's", DiffPageTool.stripHtml( "it&#39;s" ) );
        assertEquals( "a > b < c", DiffPageTool.stripHtml( "a &gt; b &lt; c" ) );
    }

    @Test
    void testStripHtmlSelfClosingBr() {
        assertEquals( "line1\nline2", DiffPageTool.stripHtml( "line1<br>line2" ) );
        assertEquals( "line1\nline2", DiffPageTool.stripHtml( "line1<br />line2" ) );
    }

    @Test
    void testStripHtmlCollapseMultipleNewlines() {
        // 3+ consecutive newlines should be collapsed to 2
        assertEquals( "a\n\nb", DiffPageTool.stripHtml( "a\n\n\n\nb" ) );
    }

    @Test
    void testToolDefinition() {
        final McpSchema.Tool def = tool.definition();
        assertEquals( "diff_page", def.name() );
        assertNotNull( def.annotations() );
        assertTrue( def.annotations().readOnlyHint() );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "slug" ) );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "version1" ) );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "version2" ) );
    }

    @Test
    void testToolName() {
        assertEquals( "diff_page", tool.name() );
    }

    @Test
    void stripHtmlHandlesNullEmptyBlocksQuotesAndBlankLineRuns() {
        assertEquals( "", DiffPageTool.stripHtml( null ) );
        assertEquals( "", DiffPageTool.stripHtml( "" ) );
        assertEquals( "one\ntwo\nthree\nfour", DiffPageTool.stripHtml( "<p>one</p><div>two</div><tr>three</tr><li>four</li>" ) );
        assertEquals( "a\nb", DiffPageTool.stripHtml( "a<BR>b".replace( "BR", "br" ) ) );
        assertEquals( "say \"hi\" it's > 1", DiffPageTool.stripHtml( "say &quot;hi&quot; it&#39;s &gt; 1" ) );
        assertEquals( "a\n\nb", DiffPageTool.stripHtml( "a<p></p><p></p><p></p>b" ), "three or more newlines collapse to two" );
        assertEquals( "x", DiffPageTool.stripHtml( "  <p>x</p>  " ), "result is stripped" );
    }

    @Test
    void fromVersionToVersionAreRefusedNamingTheRightParameters() {
        final Map< String, Object > args = new HashMap<>();
        args.put( "slug", "Anything" );
        args.put( "fromVersion", 1 );
        args.put( "toVersion", 2 );
        final McpSchema.CallToolResult result = tool.execute( args );
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        final String t = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertTrue( t.contains( "version1" ) && t.contains( "version2" ) && t.contains( "fromVersion" ), t );
    }

    /** E11: a version that does not exist is a not-found error, never an empty page. */
    @Test
    void aNonexistentVersionIsNotFound() throws Exception {
        engine.saveText( "DiffVersionPage", "only version one" );
        final Map< String, Object > args = new HashMap<>();
        args.put( "slug", "DiffVersionPage" );
        args.put( "version1", 1 );
        args.put( "version2", 99 );
        final McpSchema.CallToolResult result = tool.execute( args );
        assertTrue( Boolean.TRUE.equals( result.isError() ), "version 99 does not exist" );
        assertTrue( ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text().contains( "version 99" ) );
        args.put( "version1", 0 );
        args.put( "version2", 1 );
        assertTrue( Boolean.TRUE.equals( tool.execute( args ).isError() ), "version 0 does not exist" );
    }

    @Test
    void blankSlugIsAValidationError() {
        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", " ", "version1", 1, "version2", 2 ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        assertTrue( ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text().contains( "slug must not be blank" ) );
    }

    @org.junit.jupiter.api.Test
    void aVersionOutsideTheIntRangeIsRefusedEchoingTheCallersValue() {
        final McpSchema.CallToolResult result = tool.execute(
                Map.of( "slug", "P", "version1", 1, "version2", 1L << 40 ) );
        org.junit.jupiter.api.Assertions.assertTrue( Boolean.TRUE.equals( result.isError() ) );
        org.junit.jupiter.api.Assertions.assertTrue( ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text()
                .contains( "1099511627776" ) );
    }
}
