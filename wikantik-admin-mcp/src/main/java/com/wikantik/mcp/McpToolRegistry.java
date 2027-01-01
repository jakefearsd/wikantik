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
package com.wikantik.mcp;

import com.wikantik.api.core.Engine;
import com.wikantik.attachment.AttachmentWriteService;
import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.comments.CommentStore;
import com.wikantik.comments.mentions.MentionService;
import com.wikantik.content.PageRenamer;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.insights.runtime.ContentOpportunityService;
import com.wikantik.render.subsystem.RenderingSubsystemBridge;
import com.wikantik.mcp.tools.*;
import com.wikantik.api.managers.PageManager;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.managers.ReferenceManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Factory that creates and categorises all MCP tools based on their registration
 * requirements. Each tool is built once and shared by every concurrent call, and both lists are
 * immutable after construction. Tools fall into two groups:
 *
 * <ul>
 *   <li><strong>Read-only tools</strong> ({@link #readOnlyTools()}) &mdash; need no per-request
 *       author resolution; they are registered with a plain exchange handler and audited with
 *       {@code surface=read}. The group means "not author-configurable", not "never writes":
 *       {@code delete_pages} and {@code ping_search_engines} are in it, so their audit lines carry no
 *       author.</li>
 *   <li><strong>Author-configurable tools</strong> ({@link #authorConfigurableTools()}) &mdash;
 *       implement {@link AuthorConfigurable} and require the MCP client name to be
 *       injected as the default author before each invocation.</li>
 * </ul>
 *
 * <p>Content editing is handled by {@code write_pages} (create/replace) and
 * {@code update_page} (patch), both of which are author-configurable.</p>
 */
public class McpToolRegistry {

    private final List< McpTool > readOnly;
    private final List< McpTool > authorConfigurable;

    /** The approval reads, or null while the feature is off: then the engine holds no attestation store. */
    private static ApprovalViews approvalViews( final Engine engine, final PageManager pageManager ) {
        final AttestationStore store = engine instanceof com.wikantik.WikiEngine we
                ? we.getManager( AttestationStore.class ) : null;
        return store == null ? null : new ApprovalViews( store, pageManager );
    }

    /**
     * Creates every MCP tool, deriving all required managers from the given engine.
     *
     * @param engine the wiki engine used to obtain managers and configuration
     */
    public McpToolRegistry( final Engine engine ) {
        final PageManager pageManager = PageSubsystemBridge.fromLegacyEngine( engine ).pages();
        final ReferenceManager referenceManager = PageSubsystemBridge.fromLegacyEngine( engine ).referenceManager();
        final SystemPageRegistry systemPageRegistry = CoreSubsystemBridge.fromLegacyEngine( engine ).systemPageRegistry();
        final DifferenceManager differenceManager = RenderingSubsystemBridge.fromLegacyEngine( engine ).differenceManager();
        final PageRenamer pageRenamer = PageSubsystemBridge.fromLegacyEngine( engine ).pageRenamer();
        final PageSaveHelper pageSaveHelper = new PageSaveHelper( engine, pageManager );

        // --- Read-only tools (no author resolution needed) ---
        final GetBacklinksTool getBacklinks = new GetBacklinksTool( referenceManager );
        final GetPageHistoryTool getPageHistory = new GetPageHistoryTool( pageManager );
        final DiffPageTool diffPage = new DiffPageTool( engine, pageManager, differenceManager );
        final GetOutboundLinksTool getOutboundLinks = new GetOutboundLinksTool( referenceManager );
        final GetBrokenLinksTool getBrokenLinks = new GetBrokenLinksTool( referenceManager, pageManager,
                com.wikantik.wikilink.WikiLinkResolver.forEngine( engine ) );
        final GetOrphanedPagesTool getOrphanedPages = new GetOrphanedPagesTool( referenceManager, systemPageRegistry );
        final GetWikiStatsTool getWikiStats = new GetWikiStatsTool( pageManager, referenceManager, systemPageRegistry );
        final VerifyPagesTool verifyPages = new VerifyPagesTool( pageManager, referenceManager );
        // engine.getBaseURL() returns the servlet context path (empty for the ROOT
        // context), not the public origin — these tools need the configured
        // wikantik.baseURL to build absolute sitemap / structured-data / IndexNow URLs.
        final java.util.Properties mcpProps = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties();
        final String configuredBaseUrl = mcpProps.getProperty( "wikantik.baseURL", "" );
        final PreviewStructuredDataTool previewStructuredData = new PreviewStructuredDataTool(
                pageManager, engine.getApplicationName(), configuredBaseUrl, page -> {
                    final com.wikantik.seo.ContentDateService dates =
                            com.wikantik.seo.ContentDateWiringHelper.serviceOf( engine );
                    return dates == null ? null : dates.contentDate( page );
                }, () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) );
        final String indexNowApiKey = mcpProps.getProperty( "wikantik.indexnow.apiKey" );
        final PingSearchEnginesTool pingSearchEngines = new PingSearchEnginesTool(
                configuredBaseUrl, indexNowApiKey, java.net.http.HttpClient.newHttpClient() );

        final List< McpTool > readOnlyList = new ArrayList<>( List.of(
                getBacklinks, getPageHistory, diffPage,
                getOutboundLinks, getBrokenLinks, getOrphanedPages, getWikiStats,
                verifyPages, previewStructuredData, pingSearchEngines
        ) );

        final DeletePagesTool deletePages = new DeletePagesTool( pageManager, referenceManager, systemPageRegistry );

        final ReadPageTool readPage = new ReadPageTool( pageManager, systemPageRegistry );
        readOnlyList.add( readPage );

        // --- Author-configurable tools (need author resolution from MCP exchange) ---
        // SystemPageRegistry is passed to every write tool: rename/delete/write/update/mark-verified
        // all refuse system pages (CSS themes, menu fragments, help pages, anything shipped with
        // the wiki) so agents cannot rewrite, rename, stamp, or shadow-create system pages.
        final RenamePageTool renamePage = new RenamePageTool( engine, pageManager, pageRenamer, systemPageRegistry );
        // write path: the raw index, never the live-values view
        final var structuralIndex = com.wikantik.livevalues.LiveValuesStructuralIndexService.unwrap(
                com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge
                        .fromLegacyEngine( engine ).structuralIndexService() );
        final WritePagesTool writePages = new WritePagesTool( pageSaveHelper, pageManager, systemPageRegistry,
                structuralIndex );
        final UpdatePageTool updatePage = new UpdatePageTool( pageSaveHelper, pageManager, systemPageRegistry,
                () -> approvalViews( engine, pageManager ) );
        final MarkPageVerifiedTool markPageVerified = new MarkPageVerifiedTool( pageSaveHelper, pageManager, systemPageRegistry );

        final List< McpTool > authorConfigurableList = new ArrayList<>( List.of(
                renamePage, writePages, updatePage, markPageVerified,
                deletePages   // a write: audited as surface=write with the caller bound by CallerIdentity
        ) );

        // Cluster curation (ClusterDeclarationDesign). Registered unconditionally: the
        // advertised tool surface must not vary with wiring, or an agent that read the server
        // instructions finds a tool it was told about simply missing. Without a structural index
        // there is no way to resolve a cluster's members, so the tool refuses at call time with
        // that reason instead.
        authorConfigurableList.add( new RenameClusterTool(
                structuralIndex == null ? null
                        : new com.wikantik.pagegraph.spine.ClusterRenameService(
                                pageManager, structuralIndex, pageSaveHelper ) ) );

        // Query-log read tool — only when the engine has a datasource-backed reader.
        if ( engine instanceof com.wikantik.WikiEngine we && we.queryLogReader() != null ) {
            readOnlyList.add( new ListRetrievalQueriesTool( we.queryLogReader() ) );
        }

        // Content-intelligence backlog. Registered UNCONDITIONALLY, passing null when the
        // subsystem is absent, so the tools refuse at call time with that reason instead of
        // vanishing from tools/list. InstructionsRegistryDriftTest, McpInstructionsDriftIT and
        // McpProtocolIT.EXPECTED_TOOLS all assert the advertised surface exactly, so a tool whose
        // presence varies with wiring turns those three red in any environment without a
        // datasource — the same reasoning as rename_cluster above.
        final ContentOpportunityService opportunityService =
                engine instanceof com.wikantik.WikiEngine we2 ? we2.contentOpportunityService() : null;
        readOnlyList.add( new ListContentOpportunitiesTool( opportunityService ) );
        authorConfigurableList.add( new SnoozeOpportunityTool( opportunityService ) );

        // Reader engagement (analytics rollups). Registered UNCONDITIONALLY like the tools above;
        // with no datasource it refuses at call time.
        readOnlyList.add( readerEngagementTool( engine ) );

        // Featured pages curation. Registered unconditionally; the service is wired at datasource boot, so it is
        // resolved per call, and with no datasource the tools refuse at call time.
        final java.util.function.Supplier< com.wikantik.featured.FeaturedSelection > featured =
                () -> com.wikantik.featured.FeaturedWiringHelper.serviceOf( engine );
        readOnlyList.add( new GetFeaturedCurationTool( featured ) );
        authorConfigurableList.add( new SetFeaturedCurationTool( featured ) );

        // Agent field reports (filed on /knowledge-mcp). Registered unconditionally; with no datasource it
        // answers "report store unavailable".
        readOnlyList.add( agentReportsTool( engine ) );

        // Reader comment threads (agent feedback loop). Registered UNCONDITIONALLY for the same
        // reason as the tools above: both refuse at call time when no datasource is wired.
        final var persistence = engine instanceof com.wikantik.WikiEngine we3 ? we3.getPersistenceSubsystem() : null;
        final CommentStore commentStore = persistence == null ? null : persistence.comments();
        final MentionService mentionService = persistence == null ? null : persistence.mentions();
        readOnlyList.add( new ListCommentThreadsTool( commentStore, structuralIndex,
                AuthSubsystemBridge.fromLegacyEngine( engine ).publicIdentity() ) );
        authorConfigurableList.add( new RespondToCommentThreadTool( commentStore, mentionService, structuralIndex ) );

        // Page attachments (images). Registered UNCONDITIONALLY; an agent cannot show an image on a page any other way.
        final var attachmentService = AttachmentWriteService.forEngine( engine );
        readOnlyList.add( new ListAttachmentsTool( attachmentService ) );
        authorConfigurableList.add( new UploadAttachmentTool( attachmentService ) );
        authorConfigurableList.add( new DeleteAttachmentTool( attachmentService ) );
        authorConfigurableList.add( new RenameAttachmentTool( attachmentService ) );

        readOnly = List.copyOf( readOnlyList );
        authorConfigurable = List.copyOf( authorConfigurableList );
    }

    /** {@code list_agent_reports}; the service is resolved per call, as it is wired after the engine's own startup. */
    private static ListAgentReportsTool agentReportsTool( final Engine engine ) {
        return new ListAgentReportsTool(
                () -> engine instanceof com.wikantik.WikiEngine we ? we.agentReportService() : null,
                java.time.Clock.systemUTC() );
    }

    /** {@code list_reader_engagement}, given a null report (refuses at call time) when no datasource is wired. */
    private static ListReaderEngagementTool readerEngagementTool( final Engine engine ) {
        final var persistence = engine instanceof com.wikantik.WikiEngine we ? we.getPersistenceSubsystem() : null;
        final javax.sql.DataSource ds = persistence == null ? null : persistence.dataSource();
        return new ListReaderEngagementTool(
                ds == null ? null : com.wikantik.insights.runtime.ReaderReports.create( ds, engine.getFrontPage() ),
                com.wikantik.analytics.AnalyticsSettings.siteHostOf( engine.getWikiProperties() ) );
    }

    /** Returns tools that need no per-request author resolution. */
    public List< McpTool > readOnlyTools() {
        return readOnly;
    }

    /** Returns tools that implement {@link AuthorConfigurable} and need author injection. */
    public List< McpTool > authorConfigurableTools() {
        return authorConfigurable;
    }
}
