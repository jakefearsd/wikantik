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

import com.wikantik.api.pagegraph.ClusterDetails;
import com.wikantik.api.pagegraph.ClusterSummary;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** MCP tool — returns every cluster with its hub page, article count, and freshness. */
public class ListClustersTool extends AbstractMcpTool {

    /** Default page of lean entries: large enough that one call names every cluster. */
    static final int LEAN_PAGE = 500;
    /** Default page of full hub descriptors, which are several times larger. */
    static final int DETAIL_PAGE = 50;

    public static final String TOOL_NAME = "list_clusters";

    private final StructuralIndexService service;
    private final PageViewGate viewGate;

    public ListClustersTool( final StructuralIndexService service ) {
        this( service, PageViewGate.ALLOW_ALL );
    }

    public ListClustersTool( final StructuralIndexService service, final PageViewGate viewGate ) {
        this.service = service;
        this.viewGate = viewGate != null ? viewGate : PageViewGate.ALLOW_ALL;
    }

    @Override
    public String name() { return TOOL_NAME; }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "clusters", List.of(
                        Map.of(
                                "name", "retrieval",
                                "hub", "HybridRetrieval",
                                "title", "Hybrid Retrieval",
                                "articleCount", 14,
                                "updatedAt", "2026-04-25T14:30:00Z"
                        ),
                        Map.of(
                                "name", "agents",
                                "hub", "AgentMemory",
                                "title", "Agent Memory",
                                "articleCount", 11,
                                "updatedAt", "2026-04-22T10:11:00Z"
                        )
                ),
                "count", 2
        ) ) );

        final Map< String, Object > properties = PaginationSchema.props();
        properties.put( "limit", Map.of(
                "type", "integer",
                "description", "Max items to return (default " + LEAN_PAGE + ", so normally every cluster; "
                        + DETAIL_PAGE + " with detail=true). The true total is in 'count' and 'hasMore' signals "
                        + "there are more: page with 'offset'.",
                "examples", List.of( LEAN_PAGE ) ) );
        properties.put( "detail", Map.of(
                "type", "boolean",
                "description", "Return each cluster's full hub page descriptor as hubPage (default false: only "
                        + "hub slug and title).",
                "examples", List.of( false ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "List every cluster in the wiki as {name, hub (hub page slug), title (hub page title), " +
                        "articleCount, updatedAt}; hub and title are null when the cluster has no hub page. Call this " +
                        "first when an agent needs a map of topic areas before drilling into a specific cluster. " +
                        "Pass detail=true for each hub page's full descriptor (hubPage: canonicalId, slug, title, type, " +
                        "tags, summary, ...) instead; it is several times larger." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties, List.of(), null, null, null ) )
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
        final List< ClusterSummary > clusters = service.listClusters();
        // Guest view-ACL: every figure is over the members a guest may view. A hidden hub is redacted, the count
        // and freshness come from the viewable members only, and a cluster with no viewable member is not listed
        // (its size and last-edit time would say something about content that is hidden).
        final List< ClusterSummary > visible = viewGate == PageViewGate.ALLOW_ALL
                ? clusters
                : clusters.stream().map( this::viewableSummary ).flatMap( Optional::stream ).toList();
        final boolean detail = McpToolUtils.getBoolean( arguments, "detail" );
        final List< ? > entries = detail ? visible : visible.stream().map( ListClustersTool::lean ).toList();
        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON,
                McpToolUtils.paginate( "clusters", entries, arguments, detail ? DETAIL_PAGE : LEAN_PAGE ) );
    }

    /** The default entry: just enough to name a cluster and find its hub, without the hub's full descriptor. */
    private static Map< String, Object > lean( final ClusterSummary c ) {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "name", c.name() );
        entry.put( "hub", c.hubPage() == null ? null : c.hubPage().slug() );
        entry.put( "title", c.hubPage() == null ? null : c.hubPage().title() );
        entry.put( "articleCount", c.articleCount() );
        entry.put( "updatedAt", c.updatedAt() );
        return entry;
    }

    private Optional< ClusterSummary > viewableSummary( final ClusterSummary c ) {
        final Optional< ClusterDetails > details = service.getCluster( c.name() );
        if ( details.isEmpty() ) {
            return Optional.empty();
        }
        final PageDescriptor hub = details.get().hubPage() != null && details.get().hubPage().slug() != null
                && viewGate.canView( details.get().hubPage().slug() ) ? details.get().hubPage() : null;
        final List< PageDescriptor > articles = details.get().articles().stream()
                .filter( a -> a.slug() != null && viewGate.canView( a.slug() ) ).toList();
        if ( hub == null && articles.isEmpty() ) {
            return Optional.empty();
        }
        final Instant updated = Stream.concat( Stream.ofNullable( hub ), articles.stream() )
                .map( PageDescriptor::updated ).filter( Objects::nonNull ).max( Comparator.naturalOrder() ).orElse( null );
        return Optional.of( new ClusterSummary( c.name(), hub, articles.size(), updated ) );
    }
}
