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
package com.wikantik.its.mcp;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Protocol-level integration tests: handshake, tool discovery, schema validation.
 */
public class McpProtocolIT extends WithMcpTestSetup {

    /**
     * The tool's {@code required} parameter names, or an empty list when the schema
     * omits them. mcp-sdk 2.0.0 returns the input schema as a plain
     * {@code Map<String, Object>} rather than the former typed {@code JsonSchema}.
     */
    @SuppressWarnings( "unchecked" )
    private static List< String > requiredOf( final McpSchema.Tool tool ) {
        final Object required = tool.inputSchema() == null ? null : tool.inputSchema().get( "required" );
        return required instanceof List ? ( List< String > ) required : List.of();
    }

    private static final Set< String > EXPECTED_TOOLS = Set.of(
            // Admin read/query (still on /wikantik-admin-mcp)
            "get_backlinks", "get_page_history", "diff_page",
            "get_outbound_links", "get_broken_links", "get_orphaned_pages",
            "get_wiki_stats", "verify_pages", "preview_structured_data",
            "ping_search_engines",
            // Admin write surface (per-page CRUD replaces the old filesystem import/export)
            "write_pages", "read_page", "update_page", "delete_pages", "rename_page",
            // ClusterDeclarationDesign phase 4 — bulk cluster-path curation
            "rename_cluster",
            // Agent-grade content phase 1 — verification stamping
            "mark_page_verified",
            // Page attachments (images)
            "upload_attachment", "list_attachments", "delete_attachment", "rename_attachment",
            // Query-log read surface — retrieval query history across all four agent surfaces
            "list_retrieval_queries",
            // Content intelligence — the ranked opportunity backlog and its decline path
            "list_content_opportunities", "snooze_opportunity",
            // Reader analytics — per-page engagement from the Umami rollups
            "list_reader_engagement",
            // Agent activity transparency — the field reports agents file through the knowledge endpoint
            "list_agent_reports",
            // Agent comment feedback loop — answer reader comment threads
            "list_comment_threads", "respond_to_comment_thread",
            // Featured pages curation
            "get_featured_curation", "set_featured_curation"
    );

    @Test
    public void clientCanInitializeAndPing() {
        Assertions.assertTrue( mcp.rawClient().isInitialized(), "Client should be initialized" );
        Assertions.assertDoesNotThrow( () -> mcp.ping(), "Ping should succeed" );
    }

    @Test
    public void listToolsReturnsAllTools() {
        final McpSchema.ListToolsResult result = mcp.listTools();
        final Set< String > toolNames = result.tools().stream()
                .map( McpSchema.Tool::name )
                .collect( Collectors.toSet() );

        Assertions.assertEquals( EXPECTED_TOOLS, toolNames,
                "Server should expose exactly " + EXPECTED_TOOLS.size() + " tools" );
    }

    @Test
    public void listToolsContainsCorrectSchemas() {
        final McpSchema.ListToolsResult result = mcp.listTools();

        for ( final McpSchema.Tool tool : result.tools() ) {
            Assertions.assertNotNull( tool.description(), tool.name() + " should have a description" );
            Assertions.assertNotNull( tool.inputSchema(), tool.name() + " should have an input schema" );

            final Map< String, Object > schema = tool.inputSchema();
            Assertions.assertEquals( "object", schema.get( "type" ), tool.name() + " schema type should be 'object'" );
        }

        // Verify required params for key tools
        final Map< String, List< String > > toolRequiredParams = result.tools().stream()
                .collect( Collectors.toMap( McpSchema.Tool::name, McpProtocolIT::requiredOf ) );

        // Page-identifier params converged on slug/slugs (legacy pageName kept only as an
        // accepted alias at execute() time, no longer advertised as required).
        Assertions.assertTrue( toolRequiredParams.get( "get_backlinks" ).contains( "slug" ) );
        Assertions.assertTrue( toolRequiredParams.get( "write_pages" ).contains( "pages" ) );
        Assertions.assertTrue( toolRequiredParams.get( "update_page" ).contains( "slug" ) );
        // expectedContentHash is OPTIONAL in the schema since update_page took `edits` (an edits-only call is locked
        // by its anchors and the save-time hash pin); the tool still refuses content or metadata-only calls without it.
        Assertions.assertFalse( toolRequiredParams.get( "update_page" ).contains( "expectedContentHash" ),
                "update_page expectedContentHash is checked at execute() time, not advertised as required" );
        // content is OPTIONAL since the merge-safe update_page fix (metadata-only edits leave the
        // body untouched), so it must NOT be advertised as required.
        Assertions.assertFalse( toolRequiredParams.get( "update_page" ).contains( "content" ),
                "update_page content is optional (frontmatter-merge fix); must not be required" );
    }

    @Test
    public void callNonExistentToolReturnsError() {
        Assertions.assertThrows( Exception.class, () ->
                mcp.callTool( "nonexistent_tool", Map.of() ),
                "Calling a non-existent tool should throw" );
    }
}
