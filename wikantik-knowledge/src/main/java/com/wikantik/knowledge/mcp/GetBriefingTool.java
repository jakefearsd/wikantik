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

import com.wikantik.api.briefing.BriefingAssemblyService;
import com.wikantik.api.briefing.BriefingItem;
import com.wikantik.api.briefing.BriefingLogService;
import com.wikantik.api.briefing.BriefingRequest;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.briefing.ScopeMode;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.knowledge.currency.PageCurrency;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.knowledge.briefing.BriefingPages;
import com.wikantik.knowledge.briefing.BriefingAclGate;
import com.wikantik.knowledge.briefing.BriefingBudgetFitter;
import com.wikantik.knowledge.briefing.BriefingLogEntries;
import com.wikantik.knowledge.briefing.BriefingWarnings;
import com.wikantik.knowledge.briefing.MarkdownBriefingRenderer;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * MCP tool — assemble a session-start context briefing: prompt-refined wiki sections plus
 * pinned pages, cluster members and the shared pages they cite, filled into a token budget with
 * pointers for what did not fit and for relevant sections elsewhere in the wiki. Unlike {@link AssembleBundleTool} (JSON, repeated per-question calls), this tool
 * returns injection-ready <b>markdown</b> and is meant to be called once at session start
 * (ADR-0001 — never synthesizes an answer).
 */
public class GetBriefingTool extends AbstractMcpTool {
    private static final Logger LOG = LogManager.getLogger( GetBriefingTool.class );


    /** Token budget of a briefing asked for without clusters or pins, when the caller names none. */
    static final int UNSCOPED_BUDGET = 2000;

    public static final String TOOL_NAME = "get_briefing";

    private final BriefingAssemblyService service;
    /** Resolved at call time (not construction) so it survives the post-startup wiring order; may yield null. */
    private final Supplier< QueryLogService > queryLog;
    private final Supplier< BriefingLogService > briefingLog;
    private final PageViewGate viewGate;
    /** Null when no structural index is wired: the hint line then only points to list_clusters. */
    private final ClusterLookup clusterLookup;
    private final BundleAssemblyService bundleService;
    private final PageCurrency currency;
    private final Approvals approvals;

    public GetBriefingTool( final BriefingAssemblyService service,
                            final Supplier< QueryLogService > queryLog,
                            final Supplier< BriefingLogService > briefingLog,
                            final PageViewGate viewGate ) {
        this( service, queryLog, briefingLog, viewGate, null );
    }

    public GetBriefingTool( final BriefingAssemblyService service,
                            final Supplier< QueryLogService > queryLog,
                            final Supplier< BriefingLogService > briefingLog,
                            final PageViewGate viewGate,
                            final StructuralIndexService structuralIndex ) {
        this( service, queryLog, briefingLog, viewGate, structuralIndex, null );
    }

    /** @param bundleService supplies the configured coverage thresholds for a briefing the view gate thins; may be null */
    public GetBriefingTool( final BriefingAssemblyService service,
                            final Supplier< QueryLogService > queryLog,
                            final Supplier< BriefingLogService > briefingLog,
                            final PageViewGate viewGate,
                            final StructuralIndexService structuralIndex,
                            final BundleAssemblyService bundleService ) {
        this( service, queryLog, briefingLog, viewGate, structuralIndex, bundleService, PageCurrency.NONE );
    }

    /** @param currency the change notes and dates shown with the retrieved sections */
    public GetBriefingTool( final BriefingAssemblyService service,
                            final Supplier< QueryLogService > queryLog,
                            final Supplier< BriefingLogService > briefingLog,
                            final PageViewGate viewGate,
                            final StructuralIndexService structuralIndex,
                            final BundleAssemblyService bundleService,
                            final PageCurrency currency ) {
        this( service, queryLog, briefingLog, viewGate, structuralIndex, bundleService, currency, Approvals.NONE );
    }

    GetBriefingTool( final BriefingAssemblyService service, final Supplier< QueryLogService > queryLog,
                     final Supplier< BriefingLogService > briefingLog, final PageViewGate viewGate,
                     final StructuralIndexService structuralIndex, final BundleAssemblyService bundleService,
                     final PageCurrency currency, final Approvals approvals ) {
        this.approvals = approvals;
        this.currency = currency;
        this.bundleService = bundleService;
        this.clusterLookup = structuralIndex == null ? null : new ClusterLookup( structuralIndex );
        this.service = service;
        this.queryLog = queryLog;
        this.briefingLog = briefingLog;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
    }

    @Override public String name() { return TOOL_NAME; }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > props = new LinkedHashMap<>();
        props.put( "pins", Map.of(
                "type", "array",
                "items", Map.of( "type", "string" ),
                "description", "Page slugs to include in full, regardless of retrieval relevance."
        ) );
        props.put( "clusters", Map.of(
                "type", "array",
                "items", Map.of( "type", "string" ),
                "description", "Cluster names whose member pages should be included; names come from list_clusters. "
                        + "A call without it names the clusters the prompt matched."
        ) );
        props.put( "prompt", Map.of(
                "type", "string",
                "description", "The user's first request this session — widens the briefing with retrieval-driven sections."
        ) );
        props.put( "budget", Map.of(
                "type", "number",
                "description", "Token budget for the assembled briefing. Default: the server's full budget with "
                        + "clusters or pins, " + UNSCOPED_BUDGET + " without them."
        ) );
        props.put( "scope_mode", Map.of(
                "type", "string",
                "description", "prefer (default: out-of-scope retrieval hits become pointers under "
                        + "'Elsewhere in the wiki') or strict (out-of-scope hits are dropped)."
        ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Assemble a session-start context briefing for a project: prompt-refined wiki "
                        + "sections, the project's own pages (cluster members ranked by in-cluster links), the "
                        + "shared pages the project cites ('Contracts this project cites'), and one-line pointers "
                        + "to relevant sections elsewhere in the wiki, within a token budget. Returns "
                        + "injection-ready markdown. A page with a design approval says so on a 'Design approval' line "
                        + "before its text (state, version, date; who and in which work item for a key with mcp_agent); "
                        + "changed_since_approval or changed_since_built means the text is not the approved one. Call this ONCE at session start with your project cluster in "
                        + "`clusters` and the user's first request as `prompt`; use assemble_bundle for follow-up "
                        + "questions. Does NOT synthesize an answer." )
                .inputSchema( new McpSchema.JsonSchema( "object", props, List.of(), null, null, null ) )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final List< String > pins = stringList( McpToolUtils.firstListArg( arguments, "pins" ) );
        final List< String > clusters = stringList( McpToolUtils.firstListArg( arguments, "clusters" ) );
        final String prompt = McpToolUtils.getString( arguments, "prompt" );
        final Integer asked = arguments.get( "budget" ) instanceof Number n ? n.intValue() : null;
        // With no project (no clusters, no pins) the briefing is only prompt retrieval, most of it beside the
        // point: keep it short unless the caller asked for a size. The hint line says how to get the full one.
        final Integer budget = asked == null && pins.isEmpty() && clusters.isEmpty() ? Integer.valueOf( UNSCOPED_BUDGET ) : asked;

        final ScopeMode scopeMode;
        try {
            scopeMode = ScopeMode.fromWire( McpToolUtils.getString( arguments, "scope_mode" ) );
        } catch ( final IllegalArgumentException e ) {
            // Client-supplied scope_mode; the caller gets an error result.
            LOG.debug( "get_briefing rejected an invalid scope_mode: {}", e.getMessage() );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage() );
        }

        final BriefingRequest request = new BriefingRequest( pins, clusters, prompt, budget, scopeMode );
        if ( !request.hasAnySource() ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "at least one of pins, clusters, prompt is required" );
        }

        final ContextBriefing briefing = service.assemble( request );

        // View gate: only pages this caller may view are returned. Pointers are gated too — dropping a restricted page's title, not just its
        // body (404-hiding semantics, see PageViewGate). A dropped-restricted pin gets the same
        // "unknown pin" warning a nonexistent pin would, so the two are indistinguishable
        // (see BriefingAclGate).
        //
        // Unknown arguments are warned about, not rejected: the briefing above already ran with
        // defaults, so the caller sees what was ignored (a typo'd "scope" for "scope_mode").
        final ContextBriefing gated = BriefingWarnings.withUnknownArguments(
                BriefingAclGate.gate( briefing, pins, viewGate::canView,
                        bundleService == null ? null : bundleService::coverageFor ), arguments.keySet(), knownArguments() );

        final boolean promptPresent = prompt != null && !prompt.isBlank();
        final QueryLogService qlog = queryLog == null ? null : queryLog.get();
        if ( qlog != null && promptPresent ) {
            // Coverage, not just the section count -- same reason as AssembleBundleTool, and the
            // REST twin (BriefingResource) records the same pair. The AGENT_GAP rule triggers on
            // coverage in {weak, unknown}, so this must be what RETRIEVAL found (retrievalCoverage
            // and the elsewhere hits), not what the cluster scope let through as sections: a prompt
            // whose strong hits all lie outside the cluster is not a content gap. Read from the
            // PRE-gate briefing: the query log is server-side and independent of who asked, whereas
            // the gate recounts retrievalCoverage over what this caller may view.
            qlog.log( prompt, ActorType.AGENT, SourceSurface.MCP_GET_BRIEFING,
                    BriefingLogEntries.retrievalHitCount( briefing ), briefing.retrievalCoverage().confidence(), null );
        }

        final PageCurrency known = currency.snapshot();
        // One read for every page of the briefing; the fitter below renders many times over it.
        final Map< String, Map< String, Object > > marks =
                approvals.bySlug( BriefingPages.all( gated ), BriefingPages.withText( gated ) );
        final Function< ContextBriefing, String > render = b -> {
            final String md = MarkdownBriefingRenderer.render( b, known, marks );
            return clusters.isEmpty() && !matchedPages( b ).isEmpty() ? withClusterHint( md, b ) : md;
        };
        final ContextBriefing served = BriefingBudgetFitter.fit( gated, render );

        final BriefingLogService blog = briefingLog == null ? null : briefingLog.get();
        if ( blog != null ) {
            blog.log( BriefingLogEntries.of( request, served, SourceSurface.MCP_GET_BRIEFING.wire() ) );
        }

        final String markdown = render.apply( served );
        return McpSchema.CallToolResult.builder()
                .content( List.of( new McpSchema.TextContent( markdown ) ) )
                .isError( false )
                .build();
    }

    /** How many clusters the hint line names at most. */
    private static final int HINT_CLUSTERS = 5;

    /**
     * Inserts the one-line cluster hint directly after the briefing's heading and coverage line. Done here, not in
     * the renderer, so the REST briefing keeps its output.
     */
    private String withClusterHint( final String markdown, final ContextBriefing briefing ) {
        final List< String > top = topClusters( briefing );
        final String hint = top.isEmpty()
                ? "> Call `list_clusters` for the cluster names, then call again with `clusters` set for that project's pages and contracts."
                : "> No project cluster was given. Your prompt matched: "
                        + String.join( ", ", top.stream().map( c -> "`" + c + "`" ).toList() )
                        + ". Call again with the one that is your project, for example `clusters=[\"" + top.get( 0 )
                        + "\"]`, to get its pages and the contracts it cites; `list_clusters` lists all names.";
        final int firstBreak = markdown.indexOf( '\n' );
        final int secondBreak = firstBreak < 0 ? -1 : markdown.indexOf( '\n', firstBreak + 1 );
        if ( secondBreak < 0 ) {
            return markdown + "\n" + hint + "\n";
        }
        return markdown.substring( 0, secondBreak + 1 ) + hint + "\n" + markdown.substring( secondBreak + 1 );
    }

    /** The page of each hit for the prompt: the sections, or the nearest matches when coverage was weak. */
    private static List< String > matchedPages( final ContextBriefing briefing ) {
        return Stream.concat( briefing.sections().stream().map( BundleSection::slug ),
                briefing.items().stream().filter( i -> "nearest".equals( i.origin() ) ).map( BriefingItem::slug ) ).toList();
    }

    /** Up to {@link #HINT_CLUSTERS} clusters the pages the prompt matched belong to, most frequent first. */
    private List< String > topClusters( final ContextBriefing briefing ) {
        if ( clusterLookup == null ) {
            return List.of();
        }
        final Map< String, List< String > > memberships;
        try {
            memberships = clusterLookup.membershipsBySlug();
        } catch ( final RuntimeException e ) {
            LOG.warn( "get_briefing could not read cluster memberships for the hint line: {}", e.getMessage(), e );
            return List.of();
        }
        final Map< String, Integer > counts = new LinkedHashMap<>();
        for ( final String slug : matchedPages( briefing ) ) {
            for ( final String cluster : memberships.getOrDefault( slug, List.of() ) ) {
                counts.merge( cluster, 1, Integer::sum );
            }
        }
        // sorted() is stable, so ties keep the order the clusters were first met.
        return counts.entrySet().stream()
                .sorted( Map.Entry.< String, Integer >comparingByValue().reversed() )
                .limit( HINT_CLUSTERS ).map( Map.Entry::getKey ).toList();
    }

    /** The argument names this tool understands, taken from its own published schema so the two cannot drift. */
    private Set< String > knownArguments() {
        final Object properties = definition().inputSchema().get( "properties" );
        if ( !( properties instanceof Map< ?, ? > map ) ) {
            return Set.of();
        }
        final Set< String > names = new HashSet<>();
        for ( final Object key : map.keySet() ) {
            names.add( String.valueOf( key ) );
        }
        return names;
    }

    private static List< String > stringList( final List< ? > raw ) {
        if ( raw == null || raw.isEmpty() ) {
            return List.of();
        }
        final List< String > out = new ArrayList<>( raw.size() );
        for ( final Object o : raw ) {
            if ( o != null ) {
                final String s = o.toString().trim();
                if ( !s.isEmpty() ) out.add( s );
            }
        }
        return out;
    }
}
