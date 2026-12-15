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
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleOptions;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.knowledge.bundle.BundleServiceWiring;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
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
    static final int MAX_SECTIONS_CAP = BundleServiceWiring.MAX_SECTIONS;
    /** With a cluster filter the tool asks for this many times the wanted sections, at least {@link #MIN_POOL}. */
    private static final int POOL_FACTOR = 4;
    private static final int MIN_POOL = 40;

    private final BundleAssemblyService service;
    /** Resolved at call time (not construction) so it survives the post-startup wiring order; may yield null. */
    private final Supplier< QueryLogService > queryLog;
    private final PageViewGate viewGate;
    /** Null when no structural index is wired: a {@code clusters} argument is then refused. */
    private final ClusterLookup clusterLookup;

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
                "description", "Most sections to return, 1 to " + MAX_SECTIONS_CAP + " (default " + MAX_SECTIONS_CAP + ")."
        ) );
        props.put( "clusters", Map.of(
                "type", "array",
                "items", Map.of( "type", "string" ),
                "description", "Only return sections from pages in these clusters or their sub-clusters; names come "
                        + "from list_clusters. The response gains a 'scope' block counting what was dropped."
        ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "PRIMARY tool for answering a question from the wiki. Returns a ranked, de-duplicated, "
                        + "version-pinned, citation-bearing set of section texts to ground your answer on. Prefer this "
                        + "for how/why/what questions. Ground your answer ONLY in the returned sections and cite them; "
                        + "each section carries slug, canonicalId, headingPath, text, score, url (links straight to that "
                        + "section) and citation {version, spanSha256}; citation.span is present only when it differs "
                        + "from text. Optional 'mode': hybrid (default), dense, or lexical. Optional 'maxSections' "
                        + "(1 to " + MAX_SECTIONS_CAP + ") and 'clusters' (limit to those clusters and their "
                        + "sub-clusters; names from list_clusters). Does NOT synthesize an answer. "
                        + "The response includes a 'coverage' block (confidence: strong|partial|weak|unknown);"
                        + " when confidence is weak or partial, refine your query or escalate to sparql_query /"
                        + " get_ontology for exact counts and enumerations. A returned section can be one part of what sits under"
                        + " its heading; read_pages with heading returns the whole section." )
                .inputSchema( new McpSchema.JsonSchema( "object", props, List.of( "query" ), null, null, null ) )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    /** The validated arguments of one call; {@code maxSections} is null when the caller gave none. */
    private record Request( String query, RetrievalMode mode, Integer maxSections, List< String > clusters ) {
        int wanted() {
            return maxSections == null ? MAX_SECTIONS_CAP : maxSections;
        }
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final Request req;
        try {
            req = parseRequest( arguments );
        } catch ( final IllegalArgumentException e ) {
            // Client-supplied arguments; the caller gets an error result.
            LOG.debug( "assemble_bundle rejected an argument: {}", e.getMessage() );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage() );
        }
        final ContextBundle bundle = assemble( req );
        // Guest view-ACL: the MCP surface has no caller identity, so only publicly-viewable pages are returned (see PageViewGate).
        final List< BundleSection > viewable = bundle.sections().stream()
                .filter( s -> viewGate.canView( s.slug() ) )
                .collect( Collectors.toList() );
        final List< BundleSection > inScope = req.clusters().isEmpty() ? viewable
                : clusterLookup.scopeTo( viewable, req.clusters() );
        final int outOfScopeDropped = viewable.size() - inScope.size();
        final List< BundleSection > kept = ( req.maxSections() != null || !req.clusters().isEmpty() )
                && inScope.size() > req.wanted() ? new ArrayList<>( inScope.subList( 0, req.wanted() ) ) : inScope;
        final ContextBundle gated = new ContextBundle( bundle.query(), kept, coverageOf( req, bundle, kept ) );
        logQuery( req, gated );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, AssembleBundleWire.compact( gated, req.clusters(), outOfScopeDropped ) );
    }

    private Request parseRequest( final Map< String, Object > arguments ) {
        final String query = McpToolUtils.getString( arguments, "query" );
        if ( query == null || query.isBlank() ) {
            throw new IllegalArgumentException( "query argument is required" );
        }
        final RetrievalMode mode = RetrievalMode.fromWire( McpToolUtils.getString( arguments, "mode" ) );
        final Integer maxSections = parseMaxSections( arguments.get( "maxSections" ) );
        final List< String > clusters = ClusterLookup.names( McpToolUtils.firstListArg( arguments, "clusters" ) );
        final String clusterError = clusterError( clusters );
        if ( clusterError != null ) {
            throw new IllegalArgumentException( clusterError );
        }
        return new Request( query, mode, maxSections, clusters );
    }

    private ContextBundle assemble( final Request req ) {
        if ( !req.clusters().isEmpty() ) {
            return service.assemble( req.query(),
                    new BundleOptions( req.mode(), Math.max( MIN_POOL, POOL_FACTOR * req.wanted() ) ) );
        }
        if ( req.maxSections() != null ) {
            return service.assemble( req.query(), new BundleOptions( req.mode(), req.maxSections() ) );
        }
        return service.assemble( req.query(), req.mode() );
    }

    /**
     * Coverage of the sections actually returned, so the confidence and top similarity describe only what the
     * caller can see; a cluster scope or the view gate changes which sections those are.
     */
    private BundleCoverage coverageOf( final Request req, final ContextBundle bundle, final List< BundleSection > kept ) {
        return req.clusters().isEmpty()
                ? service.coverageFor( bundle.coverage(), kept, req.maxSections() == null ? Integer.MAX_VALUE : req.maxSections() )
                : service.coverageFor( bundle.coverage(), kept );
    }

    /** Why {@code clusters} cannot be applied, or null when it is empty or every name is known. */
    private String clusterError( final List< String > clusters ) {
        if ( clusters.isEmpty() ) {
            return null;
        }
        return clusterLookup == null ? "cluster filtering is not available on this server" : clusterLookup.error( clusters );
    }

    private void logQuery( final Request req, final ContextBundle gated ) {
        final QueryLogService qlog = queryLog == null ? null : queryLog.get();
        if ( qlog != null ) {
            // Record the POST-GATE coverage, not just the section count: the AGENT_GAP rule triggers on "zero
            // sections OR coverage in {weak, unknown}". A lexical bundle has no dense signal, so its confidence is
            // always unknown; logging that would read every identifier lookup as a content gap, so it is left
            // null (the zero-result signal still works). Session hash is null by construction; MCP callers
            // have no browser session (design D8).
            final String confidence = req.mode() == RetrievalMode.LEXICAL || gated.coverage() == null
                    ? null : gated.coverage().confidence();
            qlog.log( req.query(), ActorType.AGENT, SourceSurface.MCP_ASSEMBLE_BUNDLE, gated.sections().size(),
                    confidence, null );
        }
    }

    /** Parses {@code maxSections}: null when absent; a whole number in 1..cap, else an IllegalArgumentException naming the range. */
    private static Integer parseMaxSections( final Object raw ) {
        if ( raw == null ) {
            return null;
        }
        final String range = "maxSections must be an integer from 1 to " + MAX_SECTIONS_CAP;
        final double value;
        if ( raw instanceof Number n ) {
            value = n.doubleValue();
        } else {
            try {
                value = Double.parseDouble( raw.toString().trim() );
            } catch ( final NumberFormatException e ) {
                throw new IllegalArgumentException( range + ", got '" + raw + "'", e );
            }
        }
        if ( value != Math.rint( value ) || value < 1 || value > MAX_SECTIONS_CAP ) {
            throw new IllegalArgumentException( range + ", got " + raw );
        }
        return (int) value;
    }
}
