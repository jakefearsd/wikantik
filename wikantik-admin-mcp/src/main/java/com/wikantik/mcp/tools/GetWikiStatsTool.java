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
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.managers.SystemPageRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool that returns a quick dashboard overview of wiki health:
 * total pages, broken links, orphaned pages, and recent changes count.
 */
public class GetWikiStatsTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "get_wiki_stats";

    @Override
    public String name() {
        return TOOL_NAME;
    }

    private final PageManager pageManager;
    private final ReferenceManager referenceManager;

    private final SystemPageRegistry systemPageRegistry;

    public GetWikiStatsTool( final PageManager pageManager, final ReferenceManager referenceManager ) {
        this( pageManager, referenceManager, null );
    }

    /** @param systemPageRegistry system pages the orphan count leaves out, as {@code get_orphaned_pages} does; may be null */
    public GetWikiStatsTool( final PageManager pageManager, final ReferenceManager referenceManager,
                             final SystemPageRegistry systemPageRegistry ) {
        this.pageManager = pageManager;
        this.referenceManager = referenceManager;
        this.systemPageRegistry = systemPageRegistry;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "totalPages", 412,
                "brokenLinkCount", 7,
                "orphanedPageCount", 3,
                "recentChangesCount", 28
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Get a quick overview of wiki health and size. " +
                        "Returns {totalPages, brokenLinkCount, orphanedPageCount, recentChangesCount}. " +
                        "Use this as a starting point before diving into details with " +
                        "get_broken_links or get_orphaned_pages." )
                .inputSchema( new McpSchema.JsonSchema( "object", Map.of(), List.of(), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, true, false, true, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "totalPages", pageManager.getTotalPageCount() );
        // The same sets get_broken_links and get_orphaned_pages list, so the counts equal the lengths of those lists.
        result.put( "brokenLinkCount", referenceManager.findUncreated().stream()
                .filter( target -> !GetBrokenLinksTool.isNonWikiTarget( target ) ).count() );
        result.put( "orphanedPageCount", referenceManager.findUnreferenced().stream()
                .filter( name -> systemPageRegistry == null || !systemPageRegistry.isSystemPage( name ) ).count() );
        result.put( "recentChangesCount", pageManager.getRecentChanges().size() );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }
}
