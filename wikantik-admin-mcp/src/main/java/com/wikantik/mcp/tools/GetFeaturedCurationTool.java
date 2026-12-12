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

import com.wikantik.featured.FeaturedSelection;
import com.wikantik.mcp.AbstractMcpTool;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Read-only view of the Featured curation: the stored configuration and the list it currently selects. */
public class GetFeaturedCurationTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "get_featured_curation";

    /** Resolved per call: the service is wired after the registry may be built; null when there is no datasource. */
    private final Supplier< FeaturedSelection > service;

    public GetFeaturedCurationTool( final Supplier< FeaturedSelection > service ) {
        this.service = service;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "config", Map.of( "source", "curated_then_engagement",
                        "curated", List.of( Map.of( "id", "01H8X0000000000000000000AB", "title", "Hybrid retrieval" ) ),
                        "engagement", Map.of( "days", 28, "metric", "reading", "minVisitors", 3 ),
                        "updatedBy", "jake", "updatedAt", "2026-12-12T09:00:00Z" ),
                "selection", List.of( Map.of( "canonicalId", "01H8X0000000000000000000AB", "slug", "HybridRetrieval",
                        "title", "Hybrid retrieval", "summary", "BM25 plus dense retrieval" ) ) ) ) );
        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Read the Featured pages curation: the stored config (source, curated entries, "
                        + "engagement settings, who changed it and when) and the list it currently selects. The list "
                        + "renders through [{FeaturedPages}] on Main; curating edits no page." )
                .inputSchema( new McpSchema.JsonSchema( "object", new LinkedHashMap<>(), List.of(), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, true, false, true, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final FeaturedSelection selection = service.get();
        if ( selection == null ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "Featured curation is not available (no database)",
                    "It needs a configured datasource." );
        }
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "config", FeaturedCurationView.config( selection.config() ) );
        out.put( "selection", FeaturedCurationView.selection( selection ) );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, out );
    }
}
