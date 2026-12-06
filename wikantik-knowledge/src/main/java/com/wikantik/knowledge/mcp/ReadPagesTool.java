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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.livevalues.LiveFrontmatter;

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.parser.markdown.ReaderText;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * MCP tool: batched raw-markdown reads for up to 20 pages per call. Per-page
 * failures (not_found, internal_error) come back as data on a 200 response;
 * the call only fails on input validation (empty slugs, over cap).
 *
 * <p>Mirrors the single-page {@code read_page} tool on /wikantik-admin-mcp,
 * but lives on /knowledge-mcp as part of the agent-grade content surface.</p>
 */
public class ReadPagesTool extends AbstractMcpTool {

    private static final Logger LOG = LogManager.getLogger( ReadPagesTool.class );
    public static final String TOOL_NAME = "read_pages";
    private static final int MAX_SLUGS = 20;

    private final PageManager pageManager;
    private final ReadPagesMetrics metrics;
    private final PageViewGate viewGate;

    private final java.util.function.Supplier< LiveValues > liveValues;

    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics ) {
        this( pageManager, metrics, PageViewGate.ALLOW_ALL );
    }

    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics,
                          final PageViewGate viewGate ) {
        this( pageManager, metrics, viewGate, () -> null );
    }

    /** As above; {@code liveValues} is resolved per call (it registers after boot) and null means tokens stay verbatim. */
    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics,
                          final PageViewGate viewGate, final java.util.function.Supplier< LiveValues > liveValues ) {
        this.liveValues = liveValues;
        this.pageManager = pageManager;
        this.metrics = metrics;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > slugsProp = new LinkedHashMap<>();
        slugsProp.put( "type", "array" );
        slugsProp.put( "items", Map.of( "type", "string" ) );
        slugsProp.put( "minItems", 1 );
        slugsProp.put( "maxItems", MAX_SLUGS );
        slugsProp.put( "description", "Page slugs to read in one batch (max " + MAX_SLUGS + ")." );
        slugsProp.put( "examples", List.of( List.of( "HybridRetrieval", "AgentGradeContentDesign" ) ) );

        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slugs", slugsProp );

        final Map< String, Object > missingEntry = new LinkedHashMap<>();
        missingEntry.put( "slug", "Missing" );
        missingEntry.put( "content", null );
        missingEntry.put( "error", "not_found" );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "pages", List.of(
                        Map.of( "slug", "HybridRetrieval", "content", "---\ntitle: Hybrid Retrieval\n---\n# Hybrid Retrieval\n…" ),
                        missingEntry
                ) ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Batched raw-markdown read for up to " + MAX_SLUGS + " pages. " +
                              "Per-page failures (not_found, internal_error) are returned as data on " +
                              "a 200 response; the call only fails on input validation. Use " +
                              "get_page for a single-page metadata fetch when you only need the summary." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "slugs" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        // Input validation. Canonical key is `slugs`; accept synonyms an agent may carry over from
        // other tools (e.g. admin MCP `pageNames`) so a reasonable call doesn't hard-fail.
        final List< ? > rawList = McpToolUtils.pageSlugs( arguments );
        if ( rawList == null || rawList.isEmpty() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "a page-id list is required and must contain at least one entry (slugs)" );
        }
        if ( rawList.size() > MAX_SLUGS ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "slugs exceeds cap of " + MAX_SLUGS + " entries" );
        }

        final LinkedHashSet< String > slugs = dedupeSlugs( rawList );
        if ( slugs.isEmpty() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "slugs is required and must contain at least one entry" );
        }

        final List< Map< String, Object > > out = new ArrayList<>( slugs.size() );
        for ( final String slug : slugs ) {
            out.add( readOne( slug ) );
        }

        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON, Map.of( "pages", out ) );
    }

    /** Trims, drops nulls and blanks, and removes duplicates while keeping the caller's order. */
    private static LinkedHashSet< String > dedupeSlugs( final List< ? > rawList ) {
        final LinkedHashSet< String > slugs = new LinkedHashSet<>();
        for ( final Object o : rawList ) {
            if ( o == null ) continue;
            final String s = o.toString().trim();
            if ( !s.isEmpty() ) slugs.add( s );
        }
        return slugs;
    }

    /**
     * Reads one page into its result entry. A failure for one slug is data, never an exception: the
     * batch must still return the other pages. The entry key order (slug, content, error) is the
     * wire order clients see.
     */
    private Map< String, Object > readOne( final String slug ) {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "slug", slug );
        // Guest view-ACL: a restricted page is hidden as not_found — indistinguishable from a
        // missing page — and its body is never read. The MCP surface has no caller identity, so
        // it can only return publicly-viewable content (see PageViewGate).
        if ( !viewGate.canView( slug ) ) {
            return failed( entry, "not_found" );
        }
        try {
            // getPageWithoutMetadata, not getPage: this is an existence check only — the body
            // comes from getPureText below. getPage() would additionally run the provider's
            // refreshMetadata(), parsing each page through the markup pipeline to populate
            // variables nothing here reads — up to 20 wasted parses per call.
            final Page page = pageManager.getPageWithoutMetadata( slug, PageProvider.LATEST_VERSION );
            if ( page == null ) {
                return failed( entry, "not_found" );
            }
            // Every caller here is a guest (see PageViewGate), so access-rule directives — which name people
            // by login — are never returned, nor are comments (read-only keys never write the text back).
            final String text = LiveFrontmatter.expandRawText( ReaderText.withoutComments(
                    AclDirectiveText.strip( pageManager.getPureText( slug, PageProvider.LATEST_VERSION ) ) ),
                    liveValues.get() );
            entry.put( "content", text == null ? "" : text );
        } catch ( final Exception e ) {
            LOG.warn( "read_pages: lookup failed for {}: {}", slug, e.getMessage() );
            return failed( entry, "internal_error" );
        }
        return entry;
    }

    /** Marks {@code entry} as a per-page failure (null content plus the error code) and counts it. */
    private Map< String, Object > failed( final Map< String, Object > entry, final String error ) {
        entry.put( "content", null );
        entry.put( "error", error );
        if ( metrics != null ) metrics.recordPartialFailure( error );
        return entry;
    }
}
