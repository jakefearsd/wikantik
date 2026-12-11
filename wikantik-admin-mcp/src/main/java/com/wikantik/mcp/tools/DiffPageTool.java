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


import io.modelcontextprotocol.spec.McpSchema;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.mcp.AbstractMcpTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool that returns a diff between two versions of a wiki page.
 */
public class DiffPageTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "diff_page";

    @Override
    public String name() {
        return TOOL_NAME;
    }

    private final Engine engine;
    private final PageManager pageManager;
    private final DifferenceManager differenceManager;

    public DiffPageTool( final Engine engine, final PageManager pageManager,
                         final DifferenceManager differenceManager ) {
        this.engine = engine;
        this.pageManager = pageManager;
        this.differenceManager = differenceManager;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", Map.of(
                "type", "string",
                "description", "Name of the wiki page",
                "examples", List.of( "HybridRetrieval" )
        ) );
        properties.put( "version1", Map.of(
                "type", "integer",
                "description", "First (older) version number",
                "examples", List.of( 6 )
        ) );
        properties.put( "version2", Map.of(
                "type", "integer",
                "description", "Second (newer) version number",
                "examples", List.of( 7 )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "pageName", "HybridRetrieval",
                "version1", 6,
                "version2", 7,
                "diff", "- BM25 fallback is engaged when the embedding service is reachable.\n+ BM25 fallback is engaged when the embedding service is unreachable."
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Get a diff between two versions of a wiki page. " +
                        "Returns {pageName, version1, version2, diff} where diff is the textual difference. " +
                        "Use get_page_history first to find available version numbers." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "slug", "version1", "version2" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, true, false, true, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        if ( arguments.containsKey( "fromVersion" ) || arguments.containsKey( "toVersion" ) ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "unknown argument(s): fromVersion/toVersion. The parameters are version1 (older) and version2 (newer).",
                    "Call get_page_history for the version numbers, then pass version1 and version2." );
        }
        final String pageName = McpToolUtils.pageSlug( arguments );
        if ( pageName == null || pageName.isBlank() ) {
            return SlugToolSupport.blankSlugError( "slug must not be blank" );
        }
        for ( final String key : new String[] { "version1", "version2" } ) {
            final McpSchema.CallToolResult bad =
                    McpToolUtils.refuseIfNotAnInt( McpToolUtils.SHARED_GSON, arguments, key );
            if ( bad != null ) {
                return bad;
            }
        }
        final int version1 = McpToolUtils.getInt( arguments, "version1", 1 );
        final int version2 = McpToolUtils.getInt( arguments, "version2", 1 );

        final Page page = pageManager.getPage( pageName );
        if ( page == null ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "Page not found: " + pageName,
                    "Use list_pages to find existing pages." );
        }

        for ( final int v : new int[] { version1, version2 } ) {
            if ( v != PageProvider.LATEST_VERSION && pageManager.getPageWithoutMetadata( pageName, v ) == null ) {
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                        "Page version not found: " + pageName + " version " + v,
                        "Use get_page_history to find available version numbers." );
            }
        }

        final String text1 = pageManager.getPureText( pageName, version1 );
        final String text2 = pageManager.getPureText( pageName, version2 );

        final Page contextPage = Wiki.contents().page( engine, pageName );
        final Context context = Wiki.context().create( engine, contextPage );
        final String htmlDiff = differenceManager.makeDiff( context, text1, text2 );

        // Strip HTML tags to return a plain-text diff suitable for AI consumption
        final String plainDiff = stripHtml( htmlDiff );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "pageName", pageName );
        result.put( "version1", version1 );
        result.put( "version2", version2 );
        result.put( "diff", plainDiff );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }

    static String stripHtml( final String html ) {
        if ( html == null || html.isEmpty() ) {
            return "";
        }
        // Replace <br/> and block elements with newlines, then strip remaining tags
        return html
                .replaceAll( "<br\\s*/?>", "\n" )
                .replaceAll( "</(p|div|tr|li)>", "\n" )
                .replaceAll( "<[^>]+>", "" )
                .replaceAll( "&lt;", "<" )
                .replaceAll( "&gt;", ">" )
                .replaceAll( "&amp;", "&" )
                .replaceAll( "&quot;", "\"" )
                .replaceAll( "&#39;", "'" )
                .replaceAll( "\n{3,}", "\n\n" )
                .strip();
    }
}
