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

import com.google.gson.Gson;
import io.modelcontextprotocol.spec.McpSchema;
import com.wikantik.test.StubPageManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GetPageHistoryToolTest {

    private StubPageManager pm;
    private GetPageHistoryTool tool;
    private final Gson gson = new Gson();

    @BeforeEach
    void setUp() {
        pm = new StubPageManager();
        tool = new GetPageHistoryTool( pm );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testHistoryForExistingPage() {
        pm.savePage( "McpHistPage", "Version 1." );

        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "McpHistPage" ) );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        final Map< String, Object > data = gson.fromJson( json, Map.class );

        assertEquals( true, data.get( "exists" ) );
        assertEquals( "McpHistPage", data.get( "pageName" ) );
        final List< Map< String, Object > > versions = ( List< Map< String, Object > > ) data.get( "versions" );
        assertFalse( versions.isEmpty() );
        // Version should be >= 1, not -1
        assertTrue( ( ( Number ) versions.get( 0 ).get( "version" ) ).intValue() >= 1 );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testHistoryForNonexistentPage() {
        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "NoSuchPageXyz" ) );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        final Map< String, Object > data = gson.fromJson( json, Map.class );

        assertEquals( false, data.get( "exists" ) );
    }

    @Test
    void testToolDefinition() {
        final McpSchema.Tool def = tool.definition();
        assertEquals( "get_page_history", def.name() );
        assertNotNull( def.annotations() );
        assertTrue( def.annotations().readOnlyHint() );
    }

    /** E12: a blank slug is a validation error, not a page-graph NPE. */
    @Test
    void blankSlugIsAValidationError() {
        for ( final String blank : new String[] { "", " " } ) {
            final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", blank ) );
            assertTrue( Boolean.TRUE.equals( result.isError() ), "blank slug '" + blank + "'" );
            final String text = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
            assertTrue( text.contains( "slug must not be blank" ), text );
        }
    }
}
