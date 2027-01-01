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

import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationStore;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.WikiContext;
import com.wikantik.WikiSession;
import com.wikantik.api.Release;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.mcp.AuditedToolCall;
import com.wikantik.mcp.tools.ExchangeAwareMcpTool;
import com.wikantik.mcp.McpEndpointBootstrapper;
import com.wikantik.mcp.StartupPhase;
import com.wikantik.mcp.SdkSessionSweepers;
import com.wikantik.mcp.tools.McpTool;

import java.util.ArrayList;
import java.util.List;


/**
 * Bootstraps the read-only Knowledge MCP server on application startup.
 * Retrieves the shared WikiEngine from the ServletContext, obtains the
 * {@link ContextRetrievalService} and structural-index services,
 * and registers a Streamable HTTP transport servlet at {@code /knowledge-mcp}
 * with tools from whichever services are configured.
 *
 * <p>The server starts if at least one service is configured. Context retrieval
 * tools ({@code retrieve_context}, {@code get_page}, {@code list_pages},
 * {@code list_metadata_values}) are registered when
 * {@link ContextRetrievalService} is present.</p>
 *
 * <p>If no service is configured, the initializer logs an informational
 * message and returns without starting the server.</p>
 */
public class KnowledgeMcpInitializer implements ServletContextListener {

    private static final Logger LOG = LogManager.getLogger( KnowledgeMcpInitializer.class );
    static final String ATTR_KNOWLEDGE_MCP_SERVER = "com.wikantik.knowledge.mcp.McpSyncServer";

    private McpSyncServer mcpServer;

    @Override
    public void contextInitialized( final ServletContextEvent sce ) {
        final ServletContext servletContext = sce.getServletContext();

        // Obtain the WikiEngine (already initialized by WikiBootstrapServletContextListener).
        final Engine engine;
        try {
            engine = Wiki.engine().find( servletContext, null );
        } catch ( final Exception e ) {
            LOG.warn( "WikiEngine could not be created — Knowledge MCP server not started: {}", e.getMessage() );
            return;
        }

        // Retrieval services come from the typed KnowledgeSubsystem.Services bundle.
        final com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services kg =
            com.wikantik.knowledge.subsystem.KnowledgeSubsystemBridge.fromLegacyEngine( engine );
        final ContextRetrievalService ctxService = kg.contextRetrievalService();
        final StructuralIndexService structuralIndex = PageGraphSubsystemBridge.fromLegacyEngine( engine ).structuralIndexService();
        final ForAgentProjectionService forAgent = kg.forAgentProjectionService();
        final PageManager pageManager = PageSubsystemBridge.fromLegacyEngine( engine ).pages();

        if ( ctxService == null && structuralIndex == null ) {
            LOG.info( "Neither ContextRetrievalService nor StructuralIndexService configured — " +
                "Knowledge MCP server not started" );
            return;
        }

        final McpEndpointBootstrapper bootstrapper = McpEndpointBootstrapper.builder()
                .logTag( "Knowledge MCP" )
                .endpointPath( "/knowledge-mcp" )
                .filterName( "KnowledgeMcpAccessFilter" )
                .requiredScope( com.wikantik.auth.apikeys.ApiKeyService.Scope.MCP_READ )
                .servletName( "KnowledgeMcpTransportServlet" )
                .loadOnStartup( 3 )
                .engine( engine )
                .build();

        // Phase 1: register the access-control filter so /knowledge-mcp requires
        // the same bearer-token / API-key auth as /wikantik-admin-mcp.
        if ( !StartupPhase.run( LOG,
                "Knowledge MCP startup failed during access-filter setup — /knowledge-mcp will be unavailable: {}",
                () -> bootstrapper.registerAccessFilter( servletContext ) ) ) {
            return;
        }

        // Phase 2: create and register the streamable HTTP transport as a servlet.
        final HttpServletStreamableServerTransportProvider transportProvider = StartupPhase.call( LOG,
                "Knowledge MCP startup failed during transport servlet registration — " +
                        "access filter was registered but endpoint has no servlet: {}",
                () -> bootstrapper.registerTransport( servletContext, FileAgentReportTool::extract ) );
        if ( transportProvider == null ) {
            return;
        }

        // Phase 3: assemble the tool list from whichever services are configured.
        final ToolViews tools = StartupPhase.call( LOG,
                "Knowledge MCP startup failed while assembling tools — transport servlet is registered " +
                        "but the server will have no tools to dispatch: {}", () -> {
            // Ontology tools (read-only): present only when the ontology runtime is wired.
            final com.wikantik.ontology.runtime.OntologyRebuildCoordinator ontoCoord =
                PageGraphSubsystemBridge.fromLegacyEngine( engine ).ontologyRebuildCoordinator();
            final com.wikantik.ontology.OntologyModelManager ontoMgr =
                ontoCoord == null ? null : ontoCoord.modelManager();
            final com.wikantik.citation.CitationRepository citationRepo =
                PageGraphSubsystemBridge.fromLegacyEngine( engine ).citationRepository();
            final KnowledgeToolDeps.Builder deps = KnowledgeToolDeps.builder()
                .ctxService( ctxService )
                .pageManager( pageManager )
                .structuralIndex( structuralIndex )
                .forAgent( forAgent )
                .approvalViews( () -> approvalViews( engine, pageManager ) )
                .bundleService( kg.bundleAssemblyService() )
                .briefingService( kg.briefingAssemblyService() )
                .ontoMgr( ontoMgr )
                .citationRepo( citationRepo )
                .queryLog( () -> engine instanceof com.wikantik.WikiEngine we ? we.queryLogService() : null )
                .briefingLog( () -> engine instanceof com.wikantik.WikiEngine we ? we.briefingLogService() : null )
                .draftActive( page -> com.wikantik.collab.adapter.CollabEngineAccess.draftActive( engine, page ) )
                .publicIdentity( () -> AuthSubsystemBridge.fromLegacyEngine( engine ).publicIdentity() )
                .referenceManager( () -> PageSubsystemBridge.fromLegacyEngine( engine ).referenceManager() )
                .liveValues( () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) )
                .currency( com.wikantik.knowledge.currency.PageCurrency.of( pageManager, structuralIndex,
                    () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) ) )
                .agentReports( () -> agentReportService( engine ) )
                // Registered at boot only while wikantik.attestation.enabled is on (AttestationWiring).
                .attestations( () -> engine instanceof com.wikantik.WikiEngine we
                        ? we.getManager( com.wikantik.attestation.AttestationStore.class ) : null )
                .coverageThresholds(
                    com.wikantik.util.TextUtil.getDoubleProperty( engine.getWikiProperties(),
                        "wikantik.bundle.coverage.strong_similarity", com.wikantik.api.bundle.BundleCoverage.DEFAULT_STRONG_SIMILARITY ),
                    com.wikantik.util.TextUtil.getDoubleProperty( engine.getWikiProperties(),
                        "wikantik.bundle.coverage.partial_similarity", com.wikantik.api.bundle.BundleCoverage.DEFAULT_PARTIAL_SIMILARITY ) )
                .clusterPrefilter( clusterPrefilterEnabled( engine.getWikiProperties() ) );
            return toolViews( engine, pageManager, deps );
        } );
        if ( tools == null ) {
            return;
        }

        // Phase 4: build the MCP sync server and wire it to the transport.
        StartupPhase.run( LOG, "Knowledge MCP startup failed during server build — transport servlet is registered " +
                "but will return protocol errors: {}", () -> {
            final var serverImpl = new McpSchema.Implementation(
                    "wikantik-knowledge", SERVER_DISPLAY_NAME, Release.getVersionString() );

            final var builder = McpServer.sync( transportProvider )
                    .serverInfo( serverImpl )
                    .instructions( serverInstructions() )
                    .capabilities( ServerCapabilities.builder()
                            .tools( true )
                            .build() );

            for ( final McpTool advertised : tools.guest() ) {
                builder.toolCall( advertised.definition(), ( exchange, request ) -> {
                    final McpTool tool = tools.pick( advertised.name(), CallerView.of( exchange ) );
                    return AuditedToolCall.run( "Knowledge MCP", "knowledge", tool, exchange, null,
                            () -> invoke( tool, request.arguments(), exchange ) );
                } );
            }

            mcpServer = builder.build();
            publishToolCount( engine, tools.guest() );
            servletContext.setAttribute( ATTR_KNOWLEDGE_MCP_SERVER, mcpServer );
            LOG.info( "Knowledge MCP server started successfully with {} tools at /knowledge-mcp", tools.guest().size() );
        } );
    }

    /** Runs a tool; one that needs the session exchange (identity, key owner) gets it, every other does not. */
    static McpSchema.CallToolResult invoke( final McpTool tool, final java.util.Map< String, Object > arguments,
                                            final io.modelcontextprotocol.server.McpSyncServerExchange exchange ) {
        return tool instanceof ExchangeAwareMcpTool aware ? aware.execute( arguments, exchange ) : tool.execute( arguments );
    }

    private static com.wikantik.agentreports.AgentReportService agentReportService( final Engine engine ) {
        return engine instanceof com.wikantik.WikiEngine we ? we.agentReportService() : null;
    }

    /** The approval reads, or null while the feature is off: then the engine holds no attestation store. */
    static ApprovalViews approvalViews( final Engine engine, final PageManager pageManager ) {
        final AttestationStore store = engine instanceof com.wikantik.WikiEngine we
                ? we.getManager( AttestationStore.class ) : null;
        return store == null ? null : new ApprovalViews( store, pageManager );
    }

    /** Publishes the registered tool count as the {@code tools.knowledge} live value. */
    static void publishToolCount( final Engine engine, final List< McpTool > tools ) {
        com.wikantik.livevalues.ToolCountLiveValue.register( engine, "tools.knowledge", tools.size() );
    }

    /** Server display name advertised in the MCP {@code initialize} response. */
    static final String SERVER_DISPLAY_NAME = "Wikantik Knowledge";

    /** The server-level instruction string advertised in the MCP {@code initialize} response. */
    static String serverInstructions() {
        return "Agent-facing MCP endpoint. For wiki structure (fastest, " +
            "no full-text search) use list_clusters, list_tags, list_pages_by_filter, " +
            "or get_page_by_id; get_page_neighbors lists a page's wikilinks in and out " +
            "plus its cluster siblings. Where a page has a design approval, list_pages_by_filter, get_page_by_id, " +
            "get_page_for_agent, assemble_bundle, read_pages, get_page, retrieve_context, get_page_neighbors and " +
            "list_clusters (detail: true) carry approval {state, version, at}, and get_briefing says it on a 'Design " +
            "approval' line; changed_since_approval or " +
            "changed_since_built means the text is not the approved one (changed: the requirement ids that differ). " +
            "For wiki content use assemble_bundle " +
            "(primary answer-grounding tool: up to 6 sections by coverage, pointers only when coverage is weak; optional maxSections, clusters, includeWeak and cite: \"full\"), retrieve_context (page/section discovery), " +
            "get_page (pinned fetch), read_pages (batched markdown fetch, max 20; approved: true gives each page's " +
            "approved text instead of the current one), " +
            "get_briefing (session-start briefing: your project's pages and the contracts it cites), " +
            "list_pages (browse), or list_metadata_values (discovery). " +
            "file_agent_report is this endpoint's only write: when you finish a piece of work, file one short field " +
            "report (kind_of_work, task, outcome, plus what context helped or was missing and where tools got in " +
            "your way); the agent-field-report skill describes when and how. It stores to the agent-report store, " +
            "never to pages. Limits, none truncated (an over-limit report is refused with the field named): task " +
            "300 characters, context_missing 1000, friction[].what 500, notes 2000, workspace 100, context_used[].ref " +
            "500, products/skills/friction[].product/friction[].tool entries 100, at most 50 entries per list. " +
            "Every attempt the tool receives, refused or not, counts toward the hourly limit per key owner (60 by default). " +
            "In page text, [{Name ...}]() is a plugin call, not prose; [{YouTube id='...' title='...'}]() (or url='...') is a " +
            "video at https://www.youtube.com/watch?v=<id>.";
    }

    /**
     * Assembles the read-only tool list from whichever collaborators are present.
     * Pure function of its inputs (no engine, no servlet context) so the tool
     * surface is unit-testable.
     */
    static List< McpTool > assembleTools( final KnowledgeToolDeps deps ) {
        final List< McpTool > tools = new ArrayList<>();
        addRetrievalTools( tools, deps );
        addStructuralSpineTools( tools, deps );
        addProjectionAndBundleTools( tools, deps );
        addOntologyAndCitationTools( tools, deps );
        // The endpoint's one write; always registered, it answers "report store unavailable" while unwired.
        tools.add( new FileAgentReportTool( deps.agentReports() ) );
        return tools;
    }

    /** {@code wikantik.bundle.cluster_prefilter.enabled}: scope {@code assemble_bundle} inside retrieval; default false. */
    static boolean clusterPrefilterEnabled( final java.util.Properties props ) {
        final String key = "wikantik.bundle.cluster_prefilter.enabled";
        final String raw = props.getProperty( key );
        if ( raw == null || raw.isBlank() ) return false;
        final String v = raw.trim();
        if ( !"true".equalsIgnoreCase( v ) && !"false".equalsIgnoreCase( v ) ) {
            LOG.warn( "{} must be true or false, got '{}'; the cluster pre-filter stays off", key, raw );
            return false;
        }
        return Boolean.parseBoolean( v );
    }

    private static void addRetrievalTools( final List< McpTool > tools, final KnowledgeToolDeps deps ) {
        final ContextRetrievalService ctxService = deps.ctxService();
        if ( ctxService == null ) {
            return;
        }
        final PageViewGate viewGate = deps.viewGate();
        tools.add( new RetrieveContextTool( ctxService, viewGate, deps.strongSimilarity(), deps.partialSimilarity(),
                deps.searchContext(), deps.approvals() ) );
        tools.add( new GetPageTool( ctxService, viewGate, deps.approvals() ) );
        tools.add( new ListPagesTool( ctxService, viewGate ) );
        tools.add( new ListMetadataValuesTool( ctxService, viewGate ) );
        tools.add( new ReadPagesTool( deps.pageManager(), ReadPagesMetrics.resolveAndBind(), viewGate,
                deps.liveValues(), deps.attestations(), deps.approvals() ) );
    }

    private static void addStructuralSpineTools( final List< McpTool > tools, final KnowledgeToolDeps deps ) {
        final StructuralIndexService structuralIndex = deps.structuralIndex();
        if ( structuralIndex == null ) {
            return;
        }
        final PageViewGate viewGate = deps.viewGate();
        tools.add( new ListClustersTool( structuralIndex, viewGate, deps.approvals() ) );
        tools.add( new ListTagsTool( structuralIndex, viewGate ) );
        tools.add( new ListPagesByFilterTool( structuralIndex, viewGate, deps.approvals() ) );
        tools.add( new GetPageByIdTool( structuralIndex, viewGate, deps.approvals() ) );
        tools.add( new GetPageNeighborsTool( structuralIndex, deps.referenceManager(), viewGate,
                deps.approvals() ) );
    }

    private static void addProjectionAndBundleTools( final List< McpTool > tools, final KnowledgeToolDeps deps ) {
        final PageViewGate viewGate = deps.viewGate();
        if ( deps.forAgent() != null ) {
            tools.add( new GetPageForAgentTool( deps.forAgent(), viewGate, deps.publicIdentity(), deps.draftActive(),
                    deps.approvals() ) );
        }
        if ( deps.bundleService() != null ) {
            // Resolve the query log lazily (the service is set during engine startup; resolving
            // at call time avoids any startup-ordering coupling). Agent-by-construction surface.
            tools.add( new AssembleBundleTool( deps.bundleService(), deps.queryLog(), viewGate, deps.structuralIndex(),
                    deps.clusterPrefilter(), deps.currency(), deps.approvals() ) );
        }
        if ( deps.briefingService() != null ) {
            tools.add( new GetBriefingTool( deps.briefingService(), deps.queryLog(), deps.briefingLog(), viewGate,
                    deps.structuralIndex(), deps.bundleService(), deps.currency(), deps.approvals() ) );
        }
    }

    private static void addOntologyAndCitationTools( final List< McpTool > tools, final KnowledgeToolDeps deps ) {
        if ( deps.ontoMgr() != null ) {
            tools.add( new GetOntologyTool( deps.ontoMgr() ) );
            tools.add( new SparqlQueryTool( deps.ontoMgr() ) );
        }
        if ( deps.citationRepo() != null ) {
            tools.add( new ListStaleCitationsTool( deps.citationRepo(), deps.structuralIndex(), deps.viewGate() ) );
        }
    }

    /**
     * The tools for each {@link CallerView}, over the services already set on {@code deps}. If the agent session cannot
     * be built, the agent set is empty and agents read as guests; the error log says why.
     */
    static ToolViews toolViews( final Engine engine, final PageManager pageManager, final KnowledgeToolDeps.Builder deps ) {
        final List< McpTool > guest = assembleTools( deps.viewGate( guestViewGate( engine ) ).approvalPeople( false ).searchContext( () -> null ).build() );
        try {
            final Session agent = WikiSession.agentReaderSession( engine );
            return new ToolViews( guest, assembleTools( deps.viewGate( viewGateOf( engine, agent ) ).approvalPeople( true )
                    .searchContext( () -> searchContext( engine, pageManager, agent ) ).build() ) );
        } catch ( final RuntimeException e ) {
            LOG.error( "Knowledge MCP: could not build the agent view, so keys that may read private clusters see "
                    + "public pages only until the wiki is restarted: {}", e.getMessage(), e );
            return new ToolViews( guest, List.of() );
        }
    }

    /** The context an agent's keyword search runs under, or null (a guest search) when the wiki has no Main page. */
    private static Context searchContext( final Engine engine, final PageManager pageManager, final Session session ) {
        final Page anchor = pageManager.getPage( "Main" );
        return anchor == null ? null : WikiContext.forSession( engine, anchor, session );
    }

    /**
     * Builds the guest {@link PageViewGate}: a request-free guest session judged by
     * {@code PermissionFilter.canAccessQuietly}, the pattern the public RDF/ontology surface uses, so only
     * anonymously-viewable pages are returned.
     *
     * <p>If the guest session cannot be built, nothing can tell a public page from a restricted one, so
     * the gate is {@link PageViewGate#DENY_ALL}: the endpoint shows no page until the wiki is restarted,
     * and the error log says why.
     */
    static PageViewGate guestViewGate( final Engine engine ) {
        try {
            return viewGateOf( engine, WikiSession.guestSession( engine ) );
        } catch ( final RuntimeException e ) {
            LOG.error( "Knowledge MCP: could not build the guest view-gate, so every page is hidden from "
                    + "/knowledge-mcp until the wiki is restarted: {}", e.getMessage(), e );
            return PageViewGate.DENY_ALL;
        }
    }

    private static PageViewGate viewGateOf( final Engine engine, final Session session ) {
        final var permFilter = new com.wikantik.auth.permissions.PermissionFilter( engine );
        return slug -> slug != null && !slug.isBlank() && permFilter.canAccessQuietly( session, slug, "view" );
    }

    @Override
    public void contextDestroyed( final ServletContextEvent sce ) {
        if ( mcpServer != null ) {
            try {
                mcpServer.close();
                LOG.info( "Knowledge MCP server shut down" );
            } catch ( final Exception e ) {
                LOG.warn( "Error shutting down Knowledge MCP server: {}", e.getMessage() );
            }
        }
        // Closing the server leaves the SDK's non-daemon session sweeper running; see SdkSessionSweepers.
        SdkSessionSweepers.disposeAll();
    }
}
