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

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.mcp.AbstractMcpTool;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool: read the raw Markdown+frontmatter body of a page, along with the
 * content hash and version needed by {@code update_page}'s optimistic-locking
 * check. The existing {@code get_page} on the knowledge endpoint returns a
 * retrieval-shaped summary; this tool exists for edit workflows.
 *
 * <p>Reads any page, private clusters included: the admin endpoint is outside the private-cluster gate by
 * design, and its API keys carry the full admin scope.</p>
 */
public class ReadPageTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "read_page";

    private final PageManager pageManager;

    private final SystemPageRegistry systemPageRegistry;

    public ReadPageTool( final PageManager pageManager ) {
        this( pageManager, null );
    }

    public ReadPageTool( final PageManager pageManager, final SystemPageRegistry systemPageRegistry ) {
        this.pageManager = pageManager;
        this.systemPageRegistry = systemPageRegistry;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", Map.of(
                "type", "string",
                "description", "Name of the page to read (no .md extension).",
                "examples", List.of( "HybridRetrieval" )
        ) );
        properties.put( "version", Map.of(
                "type", "integer",
                "description", "Optional version number. Omit for latest.",
                "examples", List.of( 7 )
        ) );
        properties.put( "section", Map.of(
                "type", "string",
                "description", "Optional heading text (with or without the leading #'s, matched as update_page's " +
                        "insertAfterHeading does: exact text wins, else a unique heading starting with it, e.g. 'SA-39'). " +
                        "Returns only that section, its subsections included, and the full heading as 'heading'. Refused when no " +
                        "heading, or more than one, matches; the refusal lists up to 20 headings.",
                "examples", List.of( "Configuration" )
        ) );
        properties.put( "offset", Map.of(
                "type", "integer",
                "description", "Optional start, in characters (not negative), of a window on the raw page text (frontmatter included). " +
                        "With section, relative to the section's start.",
                "examples", List.of( 0 )
        ) );
        properties.put( "limit", Map.of(
                "type", "integer",
                "description", "Optional window length in characters, from offset; at least 1. An offset past the end " +
                        "returns empty content with truncated:true and the clamped offset.",
                "examples", List.of( 20000 )
        ) );
        properties.put( "outline", Map.of(
                "type", "boolean",
                "description", "When true, return the headings as outline [{level, text, offset}] and no body; " +
                        "not combined with section, offset or limit. " +
                        "Use it first on a large page, then section.",
                "examples", List.of( true )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "pageName", "HybridRetrieval",
                "exists", true,
                "content", "---\ntitle: Hybrid Retrieval\nsummary: BM25 + dense + graph-aware rerank.\n---\n\n# Hybrid Retrieval\n\n...",
                "contentHash", "9c3f8a1d4b6e7c2a5f8e1d3b7a9c0e2d4f6a8b1c3e5d7f9a0b2c4d6e8f0a2b4d",
                "version", 7,
                "lastModified", "2026-04-25T14:30:00Z"
        ) ) );

        return SlugToolSupport.singleSlugToolDefinition( TOOL_NAME, properties,
                "Read the raw Markdown body (including YAML frontmatter) of a page. " +
                        "Returns {exists, pageName, content, contentHash, version, lastModified}. " +
                        "Pass the contentHash back to update_page as expectedContentHash to edit the page. " +
                        "contentHash is bare lowercase hex and always the hash of the WHOLE page, even when a window " +
                        "or section is returned. For a large page, call with outline:true, then section=<heading> " +
                        "(or offset/limit); those answers add totalChars and truncated (true when less than the " +
                        "whole page was returned). A bundled system page that MCP will refuse to edit answers systemPage:true.",
                outputSchema );
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String pageName = McpToolUtils.pageSlug( arguments );
        if ( pageName == null || pageName.isBlank() ) {
            return SlugToolSupport.blankSlugError( "slug must not be blank" );
        }
        final String badWindow = PageWindow.badArguments( arguments );
        if ( badWindow != null ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, badWindow );
        }
        final McpSchema.CallToolResult badVersion =
                McpToolUtils.refuseIfNotAnInt( McpToolUtils.SHARED_GSON, arguments, "version" );
        if ( badVersion != null ) {
            return badVersion;
        }
        final int version = McpToolUtils.getInt( arguments, "version", PageProvider.LATEST_VERSION );

        // getPageWithoutMetadata, not getPage: only getVersion()/getLastModified() are read below,
        // and both come straight off the provider's page info. getPage() would also run the
        // provider's refreshMetadata(), parsing the page through the markup pipeline for variables
        // this tool never touches; the returned body comes from getPureText().
        final Page page = pageManager.getPageWithoutMetadata( pageName, version );
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "pageName", pageName );
        if ( page == null ) {
            result.put( "exists", false );
            return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
        }

        final String text = pageManager.getPureText( pageName, version );
        final String body = text == null ? "" : text;
        result.put( "exists", true );
        final String refusal = addBody( result, arguments, body );
        if ( refusal != null ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, refusal );
        }
        result.put( "contentHash", McpToolUtils.computeContentHash( body ) );
        result.put( "version", McpToolUtils.normalizeVersion( page.getVersion() ) );
        result.put( "lastModified", McpToolUtils.formatTimestamp( page.getLastModified() ) );
        if ( isProtectedSystemPage( pageName ) ) {
            result.put( "systemPage", true );
            result.put( "hint", UpdatePageAnswers.SYSTEM_PAGE_HINT );
        }
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }

    private boolean isProtectedSystemPage( final String pageName ) {
        return systemPageRegistry != null && systemPageRegistry.isSystemPage( pageName )
                && !systemPageRegistry.isMcpEditable( pageName );
    }

    /**
     * Puts the body, outline or window the arguments ask for on {@code result} (plus totalChars and truncated for
     * the last two); returns a refusal message when the section is unknown or ambiguous, else null.
     */
    private static String addBody( final Map< String, Object > result, final Map< String, Object > arguments,
                                   final String body ) {
        if ( Boolean.TRUE.equals( arguments.get( "outline" ) ) ) {
            result.put( "outline", PageWindow.outline( body ) );
            result.put( "totalChars", body.length() );
            result.put( "truncated", false );
        } else if ( arguments.get( "section" ) != null || arguments.get( "offset" ) != null
                || arguments.get( "limit" ) != null ) {
            final PageWindow.Slice slice = slice( arguments, body );
            if ( slice == null ) {
                return PageWindow.sectionRefusal( body, String.valueOf( arguments.get( "section" ) ) );
            }
            if ( arguments.get( "section" ) != null ) {
                result.put( "heading", PageWindow.sectionHeading( body, String.valueOf( arguments.get( "section" ) ) ) );
            }
            result.put( "content", slice.content() );
            result.put( "offset", slice.offset() );
            result.put( "totalChars", body.length() );
            result.put( "truncated", slice.truncated() );
        } else {
            result.put( "content", body );
        }
        return null;
    }

    /** The section and/or window the arguments ask for, or null when the section is unknown or ambiguous. */
    private static PageWindow.Slice slice( final Map< String, Object > arguments, final String body ) {
        PageWindow.Slice base = new PageWindow.Slice( body, 0, false );
        if ( arguments.get( "section" ) != null ) {
            base = PageWindow.section( body, String.valueOf( arguments.get( "section" ) ) );
            if ( base == null ) {
                return null;
            }
        }
        final Integer limit = arguments.get( "limit" ) == null ? null : McpToolUtils.getInt( arguments, "limit", 0 );
        return PageWindow.window( base.content(), base.offset(), McpToolUtils.getInt( arguments, "offset", 0 ),
                limit, body.length() );
    }
}
