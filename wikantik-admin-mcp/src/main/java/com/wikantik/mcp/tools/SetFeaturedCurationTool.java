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

import com.wikantik.featured.CurationConfig;
import com.wikantik.featured.CurationUpdate;
import com.wikantik.featured.FeaturedSelection;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Changes the Featured curation. Every argument is optional; an omitted one keeps its current value. */
public class SetFeaturedCurationTool extends DefaultAuthorTool {

    public static final String TOOL_NAME = "set_featured_curation";
    private static final Logger LOG = LogManager.getLogger( SetFeaturedCurationTool.class );

    /** Resolved per call: the service is wired after the registry may be built; null when there is no datasource. */
    private final Supplier< FeaturedSelection > service;

    public SetFeaturedCurationTool( final Supplier< FeaturedSelection > service ) {
        this.service = service;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > curatedItem = new LinkedHashMap<>();
        curatedItem.put( "type", "object" );
        curatedItem.put( "properties", Map.of(
                "id", Map.of( "type", "string", "description", "Canonical id of the page" ),
                "slug", Map.of( "type", "string", "description", "Page name; resolved to its canonical id when no id is given" ),
                "title", Map.of( "type", "string", "description", "Optional title override" ),
                "summary", Map.of( "type", "string", "description", "Optional summary override" ) ) );

        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "source", Map.of( "type", "string",
                "enum", List.of( "curated", "engagement", "curated_then_engagement" ),
                "description", "Where featured pages come from. Omit to keep." ) );
        properties.put( "curated", Map.of( "type", "array", "items", curatedItem,
                "description", "The whole curated list, in order (replaces the current one; an empty array clears it). "
                        + "Each entry needs an id or a slug. Omit to keep." ) );
        properties.put( "engagement", Map.of( "type", "object",
                "description", "Engagement settings: days (1-90), metric (reading or visitors), minVisitors (0 or more). "
                        + "Members you omit keep their current value. Omit the object to keep all.",
                "properties", Map.of(
                        "days", Map.of( "type", "integer" ),
                        "metric", Map.of( "type", "string", "enum", List.of( "reading", "visitors" ) ),
                        "minVisitors", Map.of( "type", "integer" ) ) ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "config", Map.of( "source", "curated", "curated", List.of( Map.of( "id", "01H8X0000000000000000000AB" ) ),
                        "engagement", Map.of( "days", 28, "metric", "reading", "minVisitors", 3 ),
                        "updatedBy", "agent", "updatedAt", "2026-12-12T09:00:00Z" ),
                "warnings", List.of(),
                "selection", List.of( Map.of( "canonicalId", "01H8X0000000000000000000AB", "slug", "HybridRetrieval",
                        "title", "Hybrid retrieval", "summary", "BM25 plus dense retrieval" ) ) ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Change which pages the Featured list shows. The list renders through [{FeaturedPages}] "
                        + "on Main; curating edits no page. All arguments are optional and an omitted one keeps its "
                        + "current value. An unknown id or slug, or out-of-range engagement settings, is refused and "
                        + "nothing is saved; a page that exists but is not eligible is kept and reported in warnings. "
                        + "Returns the new config, warnings and the resulting selection." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties, List.of(), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, false, false, true, null, null ) )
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
        final String author = getDefaultAuthor();   // read once: the shared default can change under a concurrent call
        final FeaturedSelection.UpdateResult result;
        try {
            final CurationUpdate update = FeaturedCurationView.update( arguments, selection );
            result = selection.update( update, author, "mcp" );
        } catch ( final IllegalArgumentException e ) {
            LOG.warn( "set_featured_curation refused: {}", e.getMessage() );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage(),
                    "Fix the argument and call again; nothing was saved." );
        } catch ( final RuntimeException e ) {
            LOG.warn( "set_featured_curation failed: {}", e.getMessage(), e );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, "Failed to update featured pages",
                    "Check that the database is reachable." );
        }
        McpAudit.logWrite( TOOL_NAME, "updated", "featured_curation", author );
        final CurationConfig config = result.config();
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "config", FeaturedCurationView.config( config ) );
        out.put( "warnings", result.warnings() );
        out.put( "selection", FeaturedCurationView.selection( selection ) );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, out );
    }
}
