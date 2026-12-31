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

import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** MCP tool — resolves a canonical_id to the current page descriptor. */
public class GetPageByIdTool extends AbstractMcpTool {

    private static final Logger LOG = LogManager.getLogger( GetPageByIdTool.class );
    public static final String TOOL_NAME = "get_page_by_id";

    private final StructuralIndexService service;
    private final PageViewGate viewGate;
    private final Approvals approvals;

    public GetPageByIdTool( final StructuralIndexService service ) {
        this( service, PageViewGate.ALLOW_ALL );
    }

    public GetPageByIdTool( final StructuralIndexService service, final PageViewGate viewGate ) {
        this( service, viewGate, Approvals.NONE );
    }

    GetPageByIdTool( final StructuralIndexService service, final PageViewGate viewGate, final Approvals approvals ) {
        this.service = service;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
        this.approvals = approvals;
    }

    @Override public String name() { return TOOL_NAME; }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > props = new LinkedHashMap<>();
        // D13: canonical name is `id`. Accept the legacy `canonical_id` form too.
        props.put( "id", Map.of(
                "type", "string",
                "description", "26-character ULID canonical identifier for the page.",
                "examples", List.of( "01H8G3Z1K6Q5W7P9X2V4R0T8MN" )
        ) );
        props.put( "canonical_id", Map.of(
                "type", "string",
                "description", "Deprecated alias for `id`.",
                "examples", List.of( "01H8G3Z1K6Q5W7P9X2V4R0T8MN" )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "id", "01H8G3Z1K6Q5W7P9X2V4R0T8MN",
                "slug", "HybridRetrieval",
                "title", "Hybrid Retrieval",
                "type", "design",
                "cluster", "retrieval",
                "tags", List.of( "retrieval", "search" ),
                "summary", "BM25 + dense + graph-aware rerank with fail-closed BM25 fallback.",
                "updated", "2026-04-25T14:30:00Z"
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Resolve a canonical id to the current page descriptor. Returns " +
                        "{id, slug, title, type, cluster, tags, summary, updated}, plus approval {state, version, at} " +
                        "for a page with a design approval (by, item and url for a key with mcp_agent). Prefer this over " +
                        "get_page when citing sources — the canonical id is stable across renames." )
                .inputSchema( new McpSchema.JsonSchema( "object", props, List.of(), null, null, null ) )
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
        // D13: accept both `id` (canonical) and `canonical_id` (deprecated).
        final String canonicalId = McpToolUtils.getStringAny( arguments, "id", "canonical_id" );
        if ( arguments.containsKey( "canonical_id" ) && !arguments.containsKey( "id" ) ) {
            LOG.warn( "get_page_by_id called with deprecated argument 'canonical_id'; prefer 'id'" );
        }
        if ( canonicalId == null || canonicalId.isBlank() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, "id (or canonical_id) argument is required" );
        }
        final Optional< PageDescriptor > found = service.getByCanonicalId( canonicalId );
        if ( found.isEmpty() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, "no page for canonical_id " + canonicalId );
        }
        // View gate: only pages this caller may view are returned (see PageViewGate).
        if ( !viewGate.canView( found.get().slug() ) ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, "no page for canonical_id " + canonicalId );
        }
        final PageDescriptor page = found.get();
        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON, ApprovalJson.beside( page,
                approvals.summaries( List.of( page.canonicalId() ) ).get( page.canonicalId() ) ) );
    }
}
