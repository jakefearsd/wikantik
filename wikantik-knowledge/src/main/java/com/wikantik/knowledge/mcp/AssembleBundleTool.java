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

import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleOptions;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.knowledge.currency.PageCurrency;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.wikantik.knowledge.bundle.QueryIdentifiers;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * MCP tool — assemble a RAG-as-a-Service context bundle for a natural-language query.
 * Returns a ranked, de-duplicated, version-pinned, citation-bearing set of wiki sections
 * for grounding — it does NOT synthesize an answer (ADR-0001).
 */
public class AssembleBundleTool extends AbstractMcpTool {
    private static final Logger LOG = LogManager.getLogger( AssembleBundleTool.class );


    public static final String TOOL_NAME = "assemble_bundle";

    /** The service's configured cap ({@code BundleServiceWiring.MAX_SECTIONS}: a constant, not a property). */
    static final int MAX_SECTIONS_CAP = AssembleBundleRequest.MAX_SECTIONS_CAP;
    /** With a cluster filter the tool asks for this many times the wanted sections, at least {@link #MIN_POOL}. */
    private static final int POOL_FACTOR = 4;
    private static final int MIN_POOL = 40;

    private static final String DESCRIPTION = "PRIMARY tool for answering a question from the wiki: ranked, "
            + "de-duplicated, version-pinned wiki sections to ground your answer on. Ground your answer ONLY in the "
            + "returned text and cite it as slug @ version. Does NOT synthesize an answer. Returns {query, coverage: "
            + "{confidence, topSimilarity}, pages: [{slug, version, edited, verified, approval, title, sections: [{heading, score, notes, text, truncated}]}], "
            + "nearest, hint, scope}; edited, verified, approval, title, notes, truncated, nearest, hint and scope appear only when they apply. "
            + "'approval' {state, version, at} is on a page with a design approval (by, item and url for a key with "
            + "mcp_agent): with state changed_since_approval or changed_since_built the text is not the approved text, "
            + "and 'changed' lists the requirement ids that differ, when the approved text is available. "
            + "'notes' says what has replaced (Superseded by) or partly changed (Changed by) a section since it was "
            + "written: where the two disagree, follow the note. Pages come in the "
            + "rank order of their best section; title + heading is the section's full heading path. How many "
            + "sections you get depends on coverage: strong or unknown up to 6, partial up to 3, weak none \u2014 "
            + "instead 'nearest' lists up to 3 {slug, heading} pointers (pass heading to read_pages); refine the "
            + "query, or pass includeWeak: true to see the weak sections. 'maxSections' (1 to " + MAX_SECTIONS_CAP
            + ") returns up to that many unless coverage is weak. cite: \"full\" adds canonicalId, url and citation "
            + "{version, spanSha256} to each section; spanSha256 hashes the section as stored, carriage returns and "
            + "live-value tokens included. Optional 'mode': hybrid (default), dense, or lexical; lexical is for "
            + "exact identifiers (config keys, class names) and always reports coverage unknown. In hybrid and lexical "
            + "mode a query with a record identifier (SA-92) returns first the sections whose heading starts with it, and "
            + "a query with a page name (HostDocker2) returns that page first. Optional 'clusters' "
            + "limits sections to those clusters and their sub-clusters (names from list_clusters). When coverage is "
            + "weak or partial, refine your query or escalate to sparql_query / get_ontology for exact counts and "
            + "enumerations. 'text' is everything under the section's own heading, sub-sections excluded; with "
            + "truncated: true it is only a part, and read_pages with heading returns the rest and any sub-sections.";

    private final BundleAssemblyService service;
    /** Resolved at call time (not construction) so it survives the post-startup wiring order; may yield null. */
    private final Supplier< QueryLogService > queryLog;
    private final PageViewGate viewGate;
    /** Null when no structural index is wired: a {@code clusters} argument is then refused. */
    private final ClusterLookup clusterLookup;
    /** True: {@code clusters} is applied inside retrieval; false: by over-fetching a pool and dropping afterwards. */
    private final boolean clusterPrefilter;
    private final PageCurrency currency;
    private final Approvals approvals;

    public AssembleBundleTool( final BundleAssemblyService service,
                               final Supplier< QueryLogService > queryLog ) {
        this( service, queryLog, PageViewGate.ALLOW_ALL );
    }

    public AssembleBundleTool( final BundleAssemblyService service,
                               final Supplier< QueryLogService > queryLog,
                               final PageViewGate viewGate ) {
        this( service, queryLog, viewGate, null );
    }

    public AssembleBundleTool( final BundleAssemblyService service,
                               final Supplier< QueryLogService > queryLog,
                               final PageViewGate viewGate,
                               final StructuralIndexService structuralIndex ) {
        this( service, queryLog, viewGate, structuralIndex, false );
    }

    public AssembleBundleTool( final BundleAssemblyService service,
                               final Supplier< QueryLogService > queryLog,
                               final PageViewGate viewGate,
                               final StructuralIndexService structuralIndex,
                               final boolean clusterPrefilter ) {
        this( service, queryLog, viewGate, structuralIndex, clusterPrefilter, PageCurrency.NONE );
    }

    /** @param currency the change notes and dates shown with what is returned */
    public AssembleBundleTool( final BundleAssemblyService service,
                               final Supplier< QueryLogService > queryLog,
                               final PageViewGate viewGate,
                               final StructuralIndexService structuralIndex,
                               final boolean clusterPrefilter,
                               final PageCurrency currency ) {
        this( service, queryLog, viewGate, structuralIndex, clusterPrefilter, currency, Approvals.NONE );
    }

    AssembleBundleTool( final BundleAssemblyService service,
                        final Supplier< QueryLogService > queryLog,
                        final PageViewGate viewGate,
                        final StructuralIndexService structuralIndex,
                        final boolean clusterPrefilter,
                        final PageCurrency currency,
                        final Approvals approvals ) {
        this.approvals = approvals;
        this.currency = currency;
        this.clusterPrefilter = clusterPrefilter;
        this.service = service;
        this.queryLog = queryLog;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
        this.clusterLookup = structuralIndex == null ? null : new ClusterLookup( structuralIndex );
    }

    @Override public String name() { return TOOL_NAME; }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > props = new LinkedHashMap<>();
        props.put( "query", Map.of(
                "type", "string",
                "description", "Natural-language query to assemble a ranked, cited context bundle for."
        ) );
        props.put( "mode", Map.of(
                "type", "string",
                "description", "Retrieval mode: hybrid (default), dense, or lexical."
        ) );
        props.put( "maxSections", Map.of(
                "type", "integer",
                "description", "Most sections to return, 1 to " + MAX_SECTIONS_CAP
                        + " (default: 6 at strong coverage, 3 at partial)."
        ) );
        props.put( "clusters", Map.of(
                "type", "array",
                "items", Map.of( "type", "string" ),
                "description", "Only return sections from pages in these clusters or their sub-clusters; names come "
                        + "from list_clusters. The response gains a 'scope' block counting what was dropped."
        ) );
        props.put( "includeWeak", Map.of(
                "type", "boolean",
                "description", "When coverage is weak, return the weak sections instead of 'nearest' pointers."
        ) );
        props.put( "cite", Map.of(
                "type", "string",
                "enum", List.of( "full" ),
                "description", "\"full\" adds canonicalId, url and citation {version, spanSha256} to each section."
        ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( DESCRIPTION )
                .inputSchema( new McpSchema.JsonSchema( "object", props, List.of( "query" ), null, null, null ) )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final AssembleBundleRequest req;
        try {
            req = validated( arguments );
        } catch ( final IllegalArgumentException e ) {
            // Client-supplied arguments; the caller gets an error result.
            LOG.debug( "assemble_bundle rejected an argument: {}", e.getMessage() );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage() );
        }
        final ContextBundle bundle = assemble( req );
        // View gate: only pages this caller may view are returned (see PageViewGate).
        final List< BundleSection > viewable = bundle.sections().stream()
                .filter( s -> viewGate.canView( s.slug() ) )
                .collect( Collectors.toList() );
        final List< BundleSection > inScope = inScope( req, viewable );
        final BundleGate.Outcome outcome = BundleGate.keepNamed( BundleGate.apply( inScope, bundle.coverage(),
                req.maxSections(), req.includeWeak(), req.requestedMax(), service::coverageFor ), inScope,
                s -> QueryIdentifiers.namesSection( req.query(), s.headingPath() )
                        || QueryIdentifiers.namesPage( req.query(), s.slug() ), req.maxSections() );
        logQuery( req, outcome );
        return McpToolUtils.jsonTextResult( McpToolUtils.SHARED_GSON, AssembleBundleWire.grouped( bundle.query(),
                outcome, req.citeFull(), req.clusters(), droppedCount( req, viewable, inScope ),
                currency.snapshot(), approvals.withText(
                        outcome.sections().stream().map( BundleSection::slug ).distinct().toList() ) ) );
    }

    private AssembleBundleRequest validated( final Map< String, Object > arguments ) {
        final AssembleBundleRequest req = AssembleBundleRequest.parse( arguments );
        final String clusterError = clusterError( req.clusters() );
        if ( clusterError != null ) {
            throw new IllegalArgumentException( clusterError );
        }
        return req;
    }

    /** The viewable sections inside the requested clusters; with a pre-filter this is a guard, not the scoping. */
    private List< BundleSection > inScope( final AssembleBundleRequest req, final List< BundleSection > viewable ) {
        return req.clusters().isEmpty() ? viewable : clusterLookup.scopeTo( viewable, req.clusters() );
    }

    /** What the post-filter dropped, or null when retrieval did the scoping and there is nothing to count. */
    private Integer droppedCount( final AssembleBundleRequest req, final List< BundleSection > viewable,
                                  final List< BundleSection > inScope ) {
        return clusterPrefilter ? null : viewable.size() - inScope.size();
    }

    private ContextBundle assemble( final AssembleBundleRequest req ) {
        if ( !req.clusters().isEmpty() && clusterPrefilter ) {
            return service.assemble( req.query(), new BundleOptions( req.mode(), req.maxSections(),
                    clusterLookup.scopePredicate( req.clusters() ) ) );
        }
        if ( !req.clusters().isEmpty() ) {
            return service.assemble( req.query(),
                    new BundleOptions( req.mode(), Math.max( MIN_POOL, POOL_FACTOR * req.wanted() ) ) );
        }
        if ( req.maxSections() != null ) {
            return service.assemble( req.query(), new BundleOptions( req.mode(), req.maxSections() ) );
        }
        return service.assemble( req.query(), req.mode() );
    }

    /** Why {@code clusters} cannot be applied, or null when it is empty or every name is known. */
    private String clusterError( final List< String > clusters ) {
        if ( clusters.isEmpty() ) {
            return null;
        }
        return clusterLookup == null ? "cluster filtering is not available on this server" : clusterLookup.error( clusters );
    }

    private void logQuery( final AssembleBundleRequest req, final BundleGate.Outcome outcome ) {
        final QueryLogService qlog = queryLog == null ? null : queryLog.get();
        if ( qlog != null ) {
            // Record the POST-GATE coverage, not just the section count: the AGENT_GAP rule triggers on "zero
            // sections OR coverage in {weak, unknown}". A lexical bundle has no dense signal, so its confidence is
            // always unknown; logging that would read every identifier lookup as a content gap, so it is left
            // null (the zero-result signal still works). Session hash is null by construction; MCP callers
            // have no browser session (design D8).
            final String confidence = req.mode() == RetrievalMode.LEXICAL || outcome.coverage() == null
                    ? null : outcome.coverage().confidence();
            qlog.log( req.query(), ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, outcome.sections().size(),
                    confidence, null );
        }
    }
}
