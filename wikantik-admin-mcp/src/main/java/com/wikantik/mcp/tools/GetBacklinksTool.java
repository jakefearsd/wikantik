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

import com.wikantik.mcp.AbstractMcpTool;


import io.modelcontextprotocol.spec.McpSchema;
import com.wikantik.api.managers.ReferenceManager;

import java.util.*;

/**
 * MCP tool that finds pages linking to a given page (backlinks).
 */
public class GetBacklinksTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "get_backlinks";

    @Override
    public String name() {
        return TOOL_NAME;
    }

    private final ReferenceManager referenceManager;

    public GetBacklinksTool( final ReferenceManager referenceManager ) {
        this.referenceManager = referenceManager;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", Map.of(
                "type", "string",
                "description", "Name of the page to find backlinks for",
                "examples", List.of( "HybridRetrieval" )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "properties", Map.of(
                "pageName", Map.of( "type", "string" ),
                "backlinks", Map.of( "type", "array", "items", Map.of( "type", "string" ) )
        ) );
        outputSchema.put( "examples", List.of( Map.of(
                "pageName", "HybridRetrieval",
                "backlinks", List.of( "AgentMemory", "Main", "RetrievalExperimentHarness" )
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Find pages that link to a given page (incoming edges in the Page Graph). " +
                        "Returns {pageName, backlinks: [names]} sorted alphabetically." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties, List.of( "slug" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, true, false, true, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String pageName = McpToolUtils.pageSlug( arguments );
        if ( pageName == null || pageName.isBlank() ) {
            return SlugToolSupport.blankSlugError( "slug must not be blank" );
        }

        final Set< String > referrers = referenceManager.findReferrers( pageName );
        final List< String > backlinks = new ArrayList<>( referrers );
        Collections.sort( backlinks );

        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, Map.of( "pageName", pageName, "backlinks", backlinks ) );
    }
}
