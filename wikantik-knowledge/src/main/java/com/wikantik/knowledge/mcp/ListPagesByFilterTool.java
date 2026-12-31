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
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.pagegraph.StructuralFilter;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** MCP tool — filtered page listing by type, cluster, tag(s), and freshness. */
public class ListPagesByFilterTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "list_pages_by_filter";

    /** Characters kept for the answer's other fields: count, truncated and nextCursor. */
    private static final int ENVELOPE = 200;

    private final StructuralIndexService service;
    private final PageViewGate viewGate;
    private final Approvals approvals;

    public ListPagesByFilterTool( final StructuralIndexService service ) {
        this( service, PageViewGate.ALLOW_ALL );
    }

    public ListPagesByFilterTool( final StructuralIndexService service, final PageViewGate viewGate ) {
        this( service, viewGate, Approvals.NONE );
    }

    ListPagesByFilterTool( final StructuralIndexService service, final PageViewGate viewGate,
                           final Approvals approvals ) {
        this.service = service;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
        this.approvals = approvals;
    }

    @Override public String name() { return TOOL_NAME; }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > props = new LinkedHashMap<>();
        props.put( "type",           Map.of( "type", "string",
                "description", "One of hub, article, reference, runbook, design.",
                "examples", List.of( "runbook" ) ) );
        props.put( "cluster",        Map.of( "type", "string",
                "description", "Cluster name; limits results to pages with that cluster frontmatter.",
                "examples", List.of( "retrieval" ) ) );
        props.put( "tag",            Map.of( "type", "array", "items", Map.of( "type", "string" ),
                "description", "All listed tags must appear on the page (AND semantics).",
                "examples", List.of( List.of( "agents", "ops" ) ) ) );
        props.put( "updated_since",  Map.of( "type", "string",
                "description", "ISO-8601 timestamp; include pages modified on or after this instant.",
                "examples", List.of( "2026-01-01T00:00:00Z" ) ) );
        props.put( "limit",          Map.of( "type", "integer",
                "description", "Maximum number of pages (default 100, max 1000). An answer that would be too large holds fewer.",
                "examples", List.of( 50 ) ) );
        props.put( "cursor",         Map.of( "type", "string",
                "description", "nextCursor of the previous answer: continue the list after it.",
                "examples", List.of( "01H8G3Z1K6Q5W7P9X2V4R0T8MN" ) ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "pages", List.of( Map.of(
                        "id", "01H8G3Z1K6Q5W7P9X2V4R0T8MN",
                        "slug", "HandlingEmbeddingServiceOutages",
                        "title", "Handling Embedding Service Outages",
                        "type", "runbook",
                        "cluster", "retrieval",
                        "tags", List.of( "agents", "ops" ),
                        "updated", "2026-04-22T10:11:00Z"
                ) ),
                "count", 1
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "List wiki pages matching a structural filter (type, cluster, tags, freshness). " +
                        "The tags filter also matches inline #tags; descriptors carry them in inlineTags. " +
                        "type must be one of hub, article, reference, runbook, design; any other value is refused. " +
                        "A page with a design approval also carries approval {state, version, at}, by, item and url " +
                        "added for a key with mcp_agent. " +
                        "Returns {pages: [PageDescriptor], count}; count is the number returned, and truncated: true with a " +
                        "nextCursor means that more pages match: pass it as cursor and repeat until there is none. An answer stays " +
                        "below 45,000 characters (about 80 pages), whatever the limit. Prefer this over free-text retrieval for " +
                        "structural queries — it reads the canonical page index directly and does not depend " +
                        "on the retrieval pipeline." )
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
        if ( arguments.get( "type" ) instanceof String t ) {
            final PageType parsed = PageType.fromFrontmatter( t );
            if ( parsed == PageType.UNKNOWN || t.isBlank() ) {
                return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                        "type must be one of hub, article, reference, runbook, design" );
            }
        }
        final StructuralFilter filter = new StructuralFilter(
                Optional.ofNullable( (String) arguments.get( "type" ) ).map( PageType::fromFrontmatter ),
                Optional.ofNullable( (String) arguments.get( "cluster" ) ),
                coerceStringList( arguments.get( "tag" ) ),
                Optional.ofNullable( (String) arguments.get( "updated_since" ) ).map( Instant::parse ),
                arguments.get( "limit" ) instanceof Number n ? n.intValue() : 100,
                Optional.ofNullable( (String) arguments.get( "cursor" ) ) );
        final List< PageDescriptor > visible = visiblePages( filter );
        // One read for the whole listing; a descriptor without an approval stays as it was.
        final Map< String, Map< String, Object > > approved =
                approvals.summaries( visible.stream().map( PageDescriptor::canonicalId ).toList() );
        final List< Object > entries = visible.stream()
                .map( d -> ApprovalJson.beside( d, approved.get( d.canonicalId() ) ) ).toList();
        final List< Object > shown = entries.subList( 0, fitting( entries, filter.limit() ) );
        final boolean truncated = shown.size() < entries.size();
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "pages", shown );
        out.put( "count", shown.size() );
        if ( truncated ) {
            out.put( "truncated", true );
            out.put( "nextCursor", visible.get( shown.size() - 1 ).canonicalId() );
        }
        // With approvals the entries hold Gson trees, which only Gson writes correctly into structuredContent.
        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON,
                approved.isEmpty() ? out : KnowledgeMcpUtils.GSON.toJsonTree( out ) );
    }

    private static int fitting( final List< Object > pages, final int limit ) {
        int count = 0;
        int chars = ENVELOPE;
        while ( count < Math.min( limit, pages.size() ) ) {
            chars += AnswerSize.of( pages.get( count ) ) + 1;
            if ( count > 0 && chars > AnswerSize.MAX_CHARS ) {
                break;
            }
            count++;
        }
        return count;
    }

    private List< PageDescriptor > visiblePages( final StructuralFilter filter ) {
        final List< PageDescriptor > visible = new ArrayList<>();
        StructuralFilter next = filter;
        while ( visible.size() <= filter.limit() ) {
            final List< PageDescriptor > batch = service.listPagesByFilter( next );
            for ( final PageDescriptor d : batch ) {
                if ( visible.size() <= filter.limit() && viewGate.canView( d.slug() ) ) {
                    visible.add( d );
                }
            }
            if ( batch.size() < next.limit() ) {
                break;
            }
            final String last = batch.get( batch.size() - 1 ).canonicalId();
            if ( next.cursor().map( last::equals ).orElse( false ) ) {
                break;   // the index did not advance: never loop
            }
            next = new StructuralFilter( filter.type(), filter.cluster(), filter.tags(), filter.updatedSince(),
                    filter.limit(), Optional.of( last ) );
        }
        return visible;
    }

    private static List< String > coerceStringList( final Object o ) {
        if ( o == null ) return List.of();
        if ( o instanceof List< ? > list ) {
            final List< String > out = new ArrayList<>( list.size() );
            for ( final Object x : list ) if ( x != null ) out.add( x.toString() );
            return out;
        }
        return List.of( o.toString() );
    }
}
