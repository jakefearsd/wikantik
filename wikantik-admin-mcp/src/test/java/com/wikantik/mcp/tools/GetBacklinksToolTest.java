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
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.test.StubReferenceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class GetBacklinksToolTest {

    private StubReferenceManager refMgr;
    private GetBacklinksTool tool;
    private final Gson gson = new Gson();

    @BeforeEach
    void setUp() {
        refMgr = new StubReferenceManager();
        tool = new GetBacklinksTool( refMgr );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testBacklinksReturnedSortedAlphabetically() {
        // PageC and PageA both link to TargetPage
        refMgr.addReferences( "PageC", Set.of( "TargetPage" ) );
        refMgr.addReferences( "PageA", Set.of( "TargetPage" ) );

        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "TargetPage" ) );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        final Map< String, Object > data = gson.fromJson( json, Map.class );

        assertEquals( "TargetPage", data.get( "pageName" ) );
        final List< String > backlinks = ( List< String > ) data.get( "backlinks" );
        assertEquals( 2, backlinks.size() );
        // Should be sorted alphabetically
        assertEquals( "PageA", backlinks.get( 0 ) );
        assertEquals( "PageC", backlinks.get( 1 ) );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testNoBacklinksReturnsEmptyArray() {
        // Page exists in references but nothing links to it
        refMgr.addReferences( "LonelyPage", Set.of( "SomeOtherPage" ) );

        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "NonexistentTarget" ) );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        final Map< String, Object > data = gson.fromJson( json, Map.class );

        assertEquals( "NonexistentTarget", data.get( "pageName" ) );
        final List< String > backlinks = ( List< String > ) data.get( "backlinks" );
        assertNotNull( backlinks );
        assertTrue( backlinks.isEmpty() );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testSingleBacklink() {
        refMgr.addReferences( "SourcePage", Set.of( "MyPage" ) );

        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "MyPage" ) );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        final Map< String, Object > data = gson.fromJson( json, Map.class );

        final List< String > backlinks = ( List< String > ) data.get( "backlinks" );
        assertEquals( 1, backlinks.size() );
        assertEquals( "SourcePage", backlinks.get( 0 ) );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    void testToolDefinition() {
        final McpSchema.Tool def = tool.definition();
        assertEquals( "get_backlinks", def.name() );
        assertNotNull( def.description() );
        assertTrue( def.description().contains( "backlinks" ) );
        assertNotNull( def.inputSchema() );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "slug" ) );
        // Phase 6: per-property examples present on input schema.
        final Map< String, Object > props = ToolSchemas.properties( def.inputSchema() );
        final Map< String, Object > pageNameProp = ( Map< String, Object > ) props.get( "slug" );
        assertTrue( pageNameProp.containsKey( "examples" ),
                "input schema property 'pageName' should advertise examples for agent first-call success" );
        assertFalse( ( ( List< ? > ) pageNameProp.get( "examples" ) ).isEmpty() );
        // Phase 6: top-level examples on output schema.
        assertNotNull( def.outputSchema(), "outputSchema should be populated for Phase 6" );
        assertTrue( def.outputSchema().containsKey( "examples" ) );
        assertFalse( ( ( List< ? > ) def.outputSchema().get( "examples" ) ).isEmpty() );
    }

    @Test
    void testToolName() {
        assertEquals( "get_backlinks", tool.name() );
    }

    @Test
    void testResultIsNotError() {
        refMgr.addReferences( "A", Set.of( "B" ) );
        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "B" ) );
        assertNotEquals( Boolean.TRUE, result.isError() );
    }

    /**
     * execute() had NO outer try/catch: an unexpected RuntimeException from
     * ReferenceManager used to propagate straight out of the tool instead of coming
     * back as the structured {error, suggestion} envelope every other admin-mcp tool
     * produces.
     */
    @Test
    void executeReturnsErrorEnvelopeOnUnexpectedException() {
        final ReferenceManager mockRefMgr = Mockito.mock( ReferenceManager.class );
        when( mockRefMgr.findReferrers( "Boom" ) ).thenThrow( new RuntimeException( "DB offline" ) );
        final GetBacklinksTool failingTool = new GetBacklinksTool( mockRefMgr );

        final McpSchema.CallToolResult result = failingTool.execute( Map.of( "slug", "Boom" ) );

        assertEquals( Boolean.TRUE, result.isError() );
        final String json = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertTrue( json.contains( "DB offline" ), "expected error envelope to surface the failure message: " + json );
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
