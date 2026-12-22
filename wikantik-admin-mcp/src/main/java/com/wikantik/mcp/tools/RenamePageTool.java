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

import com.wikantik.util.WikiPageNameValidator;


import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.spi.Wiki;
import com.wikantik.content.PageRenamer;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.managers.PageManager;
import com.wikantik.mcp.AbstractMcpTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool that renames a wiki page, optionally updating all pages that reference it.
 * Delegates to the JSPWiki {@link PageRenamer} which handles page moves, attachment
 * migration, and referrer updates atomically.
 */
public class RenamePageTool extends AbstractMcpTool implements AuthorConfigurable {

    private static final Logger LOG = LogManager.getLogger( RenamePageTool.class );
    public static final String TOOL_NAME = "rename_page";

    @Override
    public String name() {
        return TOOL_NAME;
    }

    private final Engine engine;
    private final PageManager pageManager;
    private final PageRenamer pageRenamer;
    private final SystemPageRegistry systemPageRegistry;

    public RenamePageTool( final Engine engine, final PageManager pageManager,
                           final PageRenamer pageRenamer, final SystemPageRegistry systemPageRegistry ) {
        this.engine = engine;
        this.pageManager = pageManager;
        this.pageRenamer = pageRenamer;
        this.systemPageRegistry = systemPageRegistry;
    }

    @Override
    public void setDefaultAuthor( final String defaultAuthor ) {
        // RenamePageTool does not use a default author — the rename operation
        // uses the WikiContext principal rather than an explicit author string.
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "oldName", Map.of(
                "type", "string",
                "description", "Current name of the page to rename",
                "examples", List.of( "OldRunbookName" )
        ) );
        properties.put( "newName", Map.of(
                "type", "string",
                "description", "New name for the page (CamelCase)",
                "examples", List.of( "HandlingEmbeddingServiceOutages" )
        ) );
        properties.put( "updateLinks", Map.of(
                "type", "boolean",
                "description", "If true (default), update all pages that reference the old name to point to the new name",
                "examples", List.of( true )
        ) );
        properties.put( "confirm", Map.of(
                "type", "boolean",
                "description", "Must be set to true to confirm the rename. This is a safety guard.",
                "examples", List.of( true )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "success", true,
                "oldName", "OldRunbookName",
                "newName", "HandlingEmbeddingServiceOutages",
                "finalName", "HandlingEmbeddingServiceOutages"
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Rename a wiki page, moving its content and optionally updating all referencing pages. " +
                        "Requires confirm=true as a safety guard. System pages cannot be renamed. " +
                        "newName must not contain spaces or other whitespace. " +
                        "Returns {success, oldName, newName, finalName}." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "oldName", "newName", "confirm" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, false, true, false, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String oldName = McpToolUtils.getString( arguments, "oldName" );
        final String newName = McpToolUtils.getString( arguments, "newName" );
        final boolean updateLinks = arguments.containsKey( "updateLinks" )
                ? McpToolUtils.getBoolean( arguments, "updateLinks" )
                : true;
        final boolean confirm = McpToolUtils.getBoolean( arguments, "confirm" );

        try {
            WikiPageNameValidator.requireValid( oldName, "oldName" );
            NewPageName.requireCreatable( newName, "newName" );
        } catch ( final IllegalArgumentException iae ) {
            // Client-supplied names; the caller gets an error result.
            LOG.debug( "rename_page rejected invalid page name(s) oldName='{}' newName='{}': {}", oldName, newName, iae.getMessage() );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, iae.getMessage() );
        }

        if ( !confirm ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "Rename not confirmed",
                    "Set confirm=true to confirm you want to rename '" + oldName + "' to '" + newName + "'." );
        }

        if ( systemPageRegistry != null && systemPageRegistry.isSystemPage( oldName ) ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "Cannot rename system page: " + oldName,
                    "System/template pages are managed by JSPWiki and should not be renamed." );
        }

        if ( systemPageRegistry != null && systemPageRegistry.isSystemPage( newName ) ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "Cannot rename to system page name: " + newName,
                    "The target name conflicts with a system/template page." );
        }

        try {
            final Page page = pageManager.getPage( oldName );
            if ( page == null ) {
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                        "Page not found: " + oldName,
                        "Use list_pages to find existing pages." );
            }

            final Context context = Wiki.context().create( engine, page );

            final String finalName = pageRenamer.renamePage( context, oldName, newName, updateLinks );

            McpAudit.logWrite( TOOL_NAME, "renamed", oldName + "->" + finalName, CallerIdentity.authorOrDefault() );

            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "success", true );
            result.put( "oldName", oldName );
            result.put( "newName", newName );
            result.put( "finalName", finalName );
            result.put( "linksUpdated", updateLinks );
            return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
        } catch ( final WikiException e ) {
            // WikiException covers caller-driven failures: "No such page", "Page
            // already exists", "Cannot rename to itself", etc. These are 4xx-class
            // — return the message to the caller and log a single WARN line.
            LOG.warn( "rename_page rejected {} -> {}: {}", oldName, newName, e.getMessage() );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage() );
        }
    }
}
