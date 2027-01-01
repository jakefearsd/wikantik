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

import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.RetrievedPage;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP tool: fetch a single page by name for pinned-context flows. Returns
 * {name, url, score=0, summary, cluster, tags, author, lastModified} or
 * {exists:false, pageName} if the page does not exist.
 */
public class GetPageTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "get_page";

    private final ContextRetrievalService service;
    private final PageViewGate viewGate;
    private final Approvals approvals;

    public GetPageTool( final ContextRetrievalService service ) {
        this( service, PageViewGate.ALLOW_ALL );
    }

    public GetPageTool( final ContextRetrievalService service, final PageViewGate viewGate ) {
        this( service, viewGate, Approvals.NONE );
    }

    GetPageTool( final ContextRetrievalService service, final PageViewGate viewGate, final Approvals approvals ) {
        this.approvals = approvals;
        this.service = service;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        // Canonical name is `slug`. Legacy/guessable names (pageName, name, page) are still
        // accepted at execute() via McpToolUtils.pageSlug — we just don't advertise them.
        properties.put( "slug", Map.of(
            "type", "string",
            "description", "Name (slug) of the wiki page to fetch.",
            "examples", List.of( "HybridRetrieval" )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "name", "HybridRetrieval",
                "url", "https://wiki.example.com/HybridRetrieval",
                "score", 0,
                "summary", "BM25 + dense + graph-aware rerank with fail-closed BM25 fallback.",
                "cluster", "retrieval",
                "tags", List.of( "retrieval", "search" ),
                "author", "Jake Fear",
                "lastModified", "2026-04-25T14:30:00Z"
        ) ) );

        return McpSchema.Tool.builder()
            .name( TOOL_NAME )
            .description( "Fetch a single wiki page by name. Use for pinned-context flows " +
                "when you already know which page to load. Returns the page's frontmatter " +
                "metadata and a URL: metadata only, no body (use read_pages for the body). " +
                "Use retrieve_context instead when querying by topic. A page with a design approval also carries " +
                "approval {state, version, at} (by, item and url for a key with mcp_agent); changed_since_approval or " +
                "changed_since_built means the current text is not the approved one." )
            .inputSchema( new McpSchema.JsonSchema(
                "object", properties, List.of(), null, null, null ) )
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
        // Canonical key is `slug`; accept common synonyms an agent may guess so a reasonable
        // call doesn't hard-fail (the cross-surface naming-consistency ask).
        final String pageName = McpToolUtils.pageSlug( arguments );
        if ( pageName == null || pageName.isBlank() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "a page identifier is required (slug)" );
        }
        final RetrievedPage page = service.getPage( pageName );
        if ( page == null ) {
            return notFound( pageName );
        }
        // View gate: only pages this caller may view are returned (see PageViewGate).
        if ( !viewGate.canView( pageName ) ) {
            return notFound( pageName );
        }
        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON, withApproval( page ) );
    }

    /** The page as it is when it has no approval; else its JSON with `approval` before its summary. No body goes with it. */
    private Object withApproval( final RetrievedPage page ) {
        final Map< String, Object > approval =
                approvals.bySlug( List.of( page.name() ), Set.of() ).get( page.name() );
        return approval == null ? page
                : ApprovalJson.before( KnowledgeMcpUtils.GSON.toJsonTree( page ).getAsJsonObject(), "summary", approval );
    }

    /** The same answer for a page that does not exist and one the guest gate hides, so the two cannot be told apart. */
    private static McpSchema.CallToolResult notFound( final String pageName ) {
        final Map< String, Object > missing = new LinkedHashMap<>();
        missing.put( "exists", false );
        missing.put( "pageName", pageName );
        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON, missing );
    }
}
