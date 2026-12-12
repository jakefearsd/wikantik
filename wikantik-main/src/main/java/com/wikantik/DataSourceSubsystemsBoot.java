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
package com.wikantik;

import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.filters.FilterManager;
import com.wikantik.runtime.boot.BootSequence;
import com.wikantik.runtime.boot.BootStep;
import com.wikantik.runtime.boot.FailurePolicy;
import com.wikantik.runtime.boot.WiringEnv;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.Properties;

/**
 * The datasource-backed half of engine boot (persistence, Knowledge core, structural spine, search and dense
 * retrieval, ontology, connectors, collaboration, drift, citations, query log, insights, work management): the
 * datasource lookup, the {@link BootStep} list in its load-bearing order, and the lookups the persistence subsystem
 * resolves lazily against the other snapshots.
 *
 * <p>Extracted from {@link WikiEngine}, which still resolves every collaborator into the {@link WiringEnv} (it is the
 * approved {@code getManager} caller, DecompositionArchTest) and keeps the overridable
 * {@code dataSourceBootSteps} hook that tests use to inject a step. Invariants: no step looks anything up through
 * {@code getManager}; the Knowledge snapshot is assigned only after every step has run; and this object holds the
 * strong references that keep the citation and content-date event listeners alive (WikiEventManager holds listeners
 * weakly). Logs under the {@code WikiEngine} logger.</p>
 */
final class DataSourceSubsystemsBoot {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    /** A datasource lookup that succeeded: the configured JNDI name and what it resolved to. */
    record Resolved( String name, javax.sql.DataSource dataSource ) {
    }

    private final WikiEngine engine;
    private final EngineSubsystems subsystems;
    private final EngineServiceLifecycle lifecycle;

    /** Citation subsystem wired holder; retains a strong ref to the event listener. */
    private com.wikantik.citation.CitationWiringHelper.Wired citationWired;

    /** Content-date wired holder; retains a strong ref to the event listener. */
    @SuppressWarnings( "PMD.SingularField" ) // must stay a field: WikiEventManager holds listeners weakly
    private com.wikantik.seo.ContentDateWiringHelper.Wired contentDateWired;

    /** Featured pages wired holder; retains a strong ref to the invalidation listener. */
    @SuppressWarnings( "PMD.SingularField" ) // must stay a field: WikiEventManager holds listeners weakly
    private com.wikantik.featured.FeaturedWiringHelper.Wired featuredWired;

    /** Agent field-report service behind the knowledge endpoint's {@code file_agent_report}; null while no
     *  datasource is wired. A plain field (DecompositionArchTest R-2: not a manager). */
    private volatile com.wikantik.agentreports.AgentReportService agentReportService;

    DataSourceSubsystemsBoot( final WikiEngine engine, final EngineSubsystems subsystems,
            final EngineServiceLifecycle lifecycle ) {
        this.engine = engine;
        this.subsystems = subsystems;
        this.lifecycle = lifecycle;
    }

    /**
     * Resolves the configured JNDI DataSource. On failure there is no database, so no boot step will run: logs that
     * once, says (once) that remember-me is off, and answers null.
     *
     * @param props engine properties
     * @return the lookup, or null when it failed
     */
    Resolved resolve( final Properties props ) {
        final String datasource = AbstractJDBCDatabase.datasourceName( props );
        try {
            return new Resolved( datasource, EngineBootstrap.resolveConfiguredDataSource( datasource ) );
        } catch ( final javax.naming.NamingException | RuntimeException e ) {
            LOG.warn( "Knowledge subsystem initialization failed: {}", e.getMessage(), e );
            // No database, so no boot step runs: say here, once, that remember-me is off.
            com.wikantik.auth.login.LoginTokens.wire( engine, props, null );
            return null;
        }
    }

    /**
     * Runs the engine's datasource boot steps against {@code env}. A step declared {@link FailurePolicy#ABORT_REST}
     * abandons the rest of the sequence; its exception is logged once here and the wiki starts without the Knowledge
     * snapshot.
     *
     * @param datasource the configured JNDI name, for the log line
     * @param env every collaborator the steps need, resolved by the engine
     */
    void start( final String datasource, final WiringEnv env ) {
        try {
            final WikiEngine.DataSourceBootProducts made = new WikiEngine.DataSourceBootProducts();
            new BootSequence( engine.dataSourceBootSteps( made ) ).start( env );

            // Assign the typed snapshot ONLY after all steps have run; see the note on the knowledge-core step.
            subsystems.knowledge( made.knowledge );

            LOG.info( "Knowledge subsystem initialized with datasource '{}'", datasource );

        } catch ( final RuntimeException e ) {
            LOG.warn( "Knowledge subsystem initialization failed: {}", e.getMessage(), e );
        }
    }

    /**
     * The datasource-backed subsystems in their load-bearing start order, each with the failure policy its old
     * position in a try/catch implied: only connectors, collaboration and work management (each with its own catch
     * before) continue past a failure; every other step's failure abandons the rest. The steps read collaborators
     * from the {@link WiringEnv} only — never {@code getManager}, which inside a lambda would be a new frozen-rule
     * violation.
     *
     * @param made where steps leave what later steps (and {@link #start}) consume
     * @return the steps, in start order
     */
    List< BootStep > steps( final WikiEngine.DataSourceBootProducts made ) {
        return List.of(
            // Remember-me records live in login_token: register the store and import the old cookie files once. First,
            // because it needs only the datasource and the work directory: after an aborting step it would never run,
            // and with no store remember-me goes off without a word and account deletion revokes no record.
            BootStep.continueOnFailure( "login-tokens", env ->
                com.wikantik.auth.login.LoginTokens.wire( engine, env.props(), env.dataSource() ),
                e -> LOG.warn( "login token wiring failed (continuing without remember-me): {}", e.getMessage(), e ) ),

            // The anchored-comments DAOs (PageOwnerService, MentionService) ask "does this login exist?", "who is the
            // frontmatter author of this canonical_id?" and "which login owns this users.uid?". The first and third
            // live in the Auth subsystem (built before this boot), the second in the structural index (built by the
            // structural-spine step below), so all three are lookups that resolve lazily at call time.
            BootStep.abortRestOnFailure( "persistence", env -> {
                subsystems.persistence( com.wikantik.persistence.subsystem.PersistenceSubsystemFactory.create(
                    new com.wikantik.persistence.subsystem.PersistenceSubsystem.Deps(
                        env.dataSource(), subsystems.core().properties(),
                        this::userExistsLookup, this::pageAuthorLookup, this::loginForUserIdLookup ) ) );
            } ),

            // Audit dropped-entry gauge — lazy, null-safe: the AuditService is built after this boot
            // (initAuditSubsystem). The supplier reads getAuditService() at scrape time so the gauge is always
            // present even before the audit subsystem finishes constructing.
            BootStep.abortRestOnFailure( "audit-dropped-gauge", env -> {
                final io.micrometer.core.instrument.MeterRegistry meterRegistry = env.meterRegistry();
                if ( meterRegistry == null ) {
                    LOG.warn( "No shared MeterRegistry installed — ChunkProjector and "
                            + "ContentIndexRebuildService will publish metrics to a "
                            + "local SimpleMeterRegistry that is NOT scraped at "
                            + "/observability/metrics. Check that ObservabilityLifecycleExtension "
                            + "is on the classpath and that onInit has run." );
                } else {
                    io.micrometer.core.instrument.Gauge.builder(
                            "wikantik_audit_dropped_total",
                            engine,
                            e -> {
                                final com.wikantik.audit.AuditService a = e.getAuditService();
                                return a == null ? 0d : (double) a.droppedCount();
                            } )
                        .description( "Audit entries dropped due to full queue" )
                        .register( meterRegistry );
                }
            } ),

            // Note: the Knowledge snapshot is intentionally assigned at the END of start(), AFTER every step has run.
            // Each wiring helper calls engine.setManager(...), which invalidates the knowledgeSubsystem snapshot (so it
            // can be rebuilt on the next legacy getManager lookup). Assigning the snapshot before the helpers means it
            // would be wiped to null before initialize() reaches rebuildKnowledgeSubsystemWithPostConstructionServices,
            // and the WikiSubsystems stash would be skipped — leaving REST endpoints to fall through to the synthetic
            // bridge. (Phase 9 Ckpt 4c-fix.)
            BootStep.abortRestOnFailure( "knowledge-core", env -> {
                made.knowledge = com.wikantik.knowledge.subsystem.KnowledgeSubsystemFactory.create(
                    new com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Deps(
                        subsystems.persistence(), subsystems.core() ) );
            } ),

            BootStep.abortRestOnFailure( "structural-spine", env -> {
                made.structuralIndex = com.wikantik.pagegraph.subsystem.PageGraphWiringHelper.wireStructuralSpine(
                    env.props(), subsystems.persistence(), subsystems.core(),
                    env.pageManager(), env.filterManager(), env.referenceManager(), engine );
            } ),

            // ForAgent + ContentIndexRebuild.
            BootStep.abortRestOnFailure( "content-services", env -> {
                made.contentIndexRebuild = com.wikantik.knowledge.subsystem.KnowledgeWiringHelper.wireContentServices(
                    env.props(),
                    com.wikantik.livevalues.LiveValuesStructuralIndexService.decorate( made.structuralIndex, engine ),
                    subsystems.core(),
                    made.knowledge,
                    new com.wikantik.knowledge.subsystem.KnowledgeWiringHelper.ContentManagers(
                        env.searchManager(), env.meterRegistry(), env.pageManager(), env.cachingManager(),
                        env.referenceManager() ),
                    engine );
            } ),

            // A FrontmatterMetadataCache lets the embedding indexer build contextual document embeddings
            // (title|cluster|section|summary). A fresh instance over the page manager is fine — it's a bounded
            // on-demand parse cache.
            BootStep.abortRestOnFailure( "hybrid-retrieval", env ->
                com.wikantik.search.subsystem.SearchWiringHelper.wireHybridRetrieval(
                    env.props(), env.dataSource(), made.knowledge.chunkProjector(), made.knowledge.contentChunkRepository(),
                    new com.wikantik.search.FrontmatterMetadataCache( env.pageManager(),
                        com.wikantik.search.FrontmatterMetadataCache.DEFAULT_MAX_ENTRIES,
                        () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) ),
                    made.contentIndexRebuild, engine ) ),

            // The RDF ontology runtime: builds the TDB2-backed OntologyModelManager + rebuild coordinator, registers
            // the coordinator, and kicks a startup-if-empty rebuild. setManager-only, so ArchUnit-neutral.
            BootStep.abortRestOnFailure( "ontology", env -> {
                made.ontologyCoordinator = com.wikantik.ontology.runtime.OntologyWiringHelper.wireOntology(
                    engine, env.props(), env.dataSource(), env.pageManager(), env.filterManager() );
            } ),

            // Builds properties- and DB-backed connectors from config, registers ConnectorRuntime +
            // ConnectorConfigService. Syncing is enabled by default (wikantik.connectors.enabled=false opts out);
            // wiring itself is unconditional and fail-closed — a wiring failure must not break the rest of startup.
            BootStep.continueOnFailure( "connectors", env ->
                com.wikantik.derived.ConnectorWiringHelper.wireConnectors(
                    engine, env.props(), env.dataSource(), env.pageManager(), env.attachmentManager() ),
                e -> LOG.warn( "connector runtime wiring failed (continuing without connectors): {}", e.getMessage() ) ),

            // Collaborative editing: the session registry + its 1 s tick (dark unless wikantik.collab.enabled).
            // setManager-only, so ArchUnit-neutral; the REST layer reads it via registryFor.
            BootStep.continueOnFailure( "collaboration", env ->
                com.wikantik.collab.adapter.CollabWiring.wire( engine, env.props(), env.dataSource(), env.pageManager() ),
                e -> LOG.warn( "collaboration wiring failed (continuing without collaboration): {}", e.getMessage(), e ) ),

            // The ontology step's startup rebuildIfEmpty() has already run, so a first-boot rebuild does NOT trigger
            // a drift sweep — the first sweep comes from the nightly scheduler or the admin dashboard. Intentional:
            // keeps first deploy fast.
            BootStep.abortRestOnFailure( "drift", env ->
                com.wikantik.drift.DriftWiringHelper.wireDrift(
                    engine, env.props(), env.dataSource(), env.pageManager(), made.ontologyCoordinator ) ),

            // Builds CitationRepository, CitationSync and CitationEventListener; registers both components on the
            // engine; wires reconcileAll() onto the ontology rebuild coordinator (if present). The Wired holder is
            // kept as a strong reference so the event listener is not garbage-collected out of WikiEventManager's
            // WeakHashMap.
            BootStep.abortRestOnFailure( "citations", env -> {
                this.citationWired = com.wikantik.citation.CitationWiringHelper.wireCitations(
                    engine, env.props(), env.dataSource(), env.pageManager(), env.filterManager(),
                    made.structuralIndex, made.ontologyCoordinator );
            } ),

            // The per-page content-changed date (sitemap lastmod / JSON-LD dateModified source).
            BootStep.abortRestOnFailure( "content-dates", env -> {
                this.contentDateWired = com.wikantik.seo.ContentDateWiringHelper.wireContentDates(
                    engine, env.props(), env.dataSource(), env.pageManager(),
                    com.wikantik.render.subsystem.RenderingSubsystemBridge.fromLegacyEngine( engine ).filterManager(),
                    env.pageRenamer() );
            } ),

            // HybridSearchService is registered by the hybrid-retrieval step; it is read straight from the registry
            // because a getManager call here would be a new frozen-rule violation.
            BootStep.abortRestOnFailure( "retrieval-quality-runner", env ->
                com.wikantik.search.subsystem.SearchWiringHelper.wireRetrievalQualityRunner(
                    env.props(), env.dataSource(), made.structuralIndex, env.searchManager(), env.pageManager(),
                    engine.serviceRegistry().get( com.wikantik.search.hybrid.HybridSearchService.class ), engine ) ),

            // Real-traffic capture for eval-corpus grounding; default on.
            BootStep.abortRestOnFailure( "query-log", env -> {
                engine.setQueryLogService( com.wikantik.knowledge.querylog.QueryLogWiring.build( env.dataSource(), env.props() ) );
                engine.setQueryLogReader( com.wikantik.knowledge.querylog.QueryLogWiring.buildReader( env.dataSource() ) );
            } ),

            // The content-opportunity engine (content-intelligence design §7.5.1; default on).
            BootStep.abortRestOnFailure( "insights", env -> {
                final com.wikantik.insights.runtime.InsightsBackground background =
                    new com.wikantik.insights.runtime.InsightsBackground();
                engine.setManager( com.wikantik.insights.runtime.InsightsBackground.class, background );
                engine.setContentOpportunityService(
                    com.wikantik.insights.runtime.InsightsWiring.build( env.dataSource(), env.props(),
                        com.wikantik.livevalues.LiveValuesStructuralIndexService.decorate( made.structuralIndex, engine ),
                        background ) );
            } ),

            // Agent field reports (file_agent_report on /knowledge-mcp). Null without a datasource; the tool then
            // answers "report store unavailable". A wiring failure must never stop the wiki.
            BootStep.continueOnFailure( "agent-reports", env ->
                this.agentReportService = com.wikantik.agentreports.runtime.AgentReportsWiring.build(
                    env.dataSource(), env.props() ),
                e -> LOG.warn( "agent-reports wiring failed (file_agent_report will answer unavailable): {}",
                    e.getMessage(), e ) ),

            // Umami reader read-back; off unless wikantik.analytics.readback.url is set. A failure here
            // must never stop the wiki.
            BootStep.continueOnFailure( "reader-readback", env -> {
                final io.micrometer.core.instrument.MeterRegistry meters =
                    com.wikantik.api.observability.MeterRegistryHolder.get();
                com.wikantik.insights.runtime.InsightsWiring.startReaderReadback( env.dataSource(), env.props(),
                    new com.wikantik.insights.runtime.InsightsWiring.ReadbackEnv( engine.pageCanonicalIdsDao(),
                        engine.getFrontPage(),
                        env.props().getProperty( "wikantik.public.baseURL",
                            env.props().getProperty( "wikantik.baseURL", "" ) ),
                        meters != null ? meters : new io.micrometer.core.instrument.simple.SimpleMeterRegistry() ),
                    engine.serviceRegistry().get( com.wikantik.insights.runtime.InsightsBackground.class ) );
            }, e -> LOG.warn( "reader read-back wiring failed (continuing without it): {}", e.getMessage(), e ) ),

            // Featured pages: curation store, ranking, invalidation on page changes. A failure leaves the
            // [{FeaturedPages}] plugin without data and never stops the wiki.
            BootStep.continueOnFailure( "featured", env ->
                this.featuredWired = com.wikantik.featured.FeaturedWiringHelper.wire(
                    engine, env.props(), env.dataSource(), made.structuralIndex, env.pageManager(),
                    env.filterManager(), env.pageRenamer() ),
                e -> LOG.warn( "featured pages wiring failed (continuing without it): {}", e.getMessage(), e ) ),

            // Default off: wikantik.work.enabled. Null when disabled; callers no-op. A wiring failure leaves work
            // unavailable (its endpoints answer 404, the capability reports false) instead of stopping the wiki.
            BootStep.continueOnFailure( "work-management", env ->
                engine.setWorkService( com.wikantik.work.runtime.WorkWiring.build( env.dataSource(), env.props(), engine ) ),
                e -> {
                    LOG.error( "work management wiring failed (continuing without work management): {}", e.getMessage(), e );
                    engine.setWorkService( null );
                } ),

            // Runs whether or not work management wired (a null service starts no sweeper).
            BootStep.abortRestOnFailure( "work-claim-sweeper", env -> lifecycle.startWorkClaimSweeper() ),
            BootStep.abortRestOnFailure( "work-notify-dispatcher", env -> lifecycle.startWorkNotifyDispatcher() ),

            // S3 telemetry for session-start context briefings; default on.
            BootStep.abortRestOnFailure( "briefing-log", env ->
                engine.setBriefingLogService( com.wikantik.knowledge.querylog.BriefingLogWiring.build( env.dataSource(), env.props() ) ) ),

            BootStep.abortRestOnFailure( "save-filters", env -> addDataSourceSaveFilters( env, made ) ) );
    }

    /** The agent field-report service, or {@code null} if it was not wired. */
    com.wikantik.agentreports.AgentReportService agentReportService() {
        return agentReportService;
    }

    /**
     * Adds the datasource-backed save-time filters to the filter chain, in their original order.
     *
     * <p>PageOwnershipSaveFilter's postSave hook ensures every saved page has a page_owners row, using
     * StructuralIndexService::resolveCanonicalIdFromSlug and PageOwnerService::getOwner (find-or-create). Gated by
     * wikantik.page_ownership.enforcement.enabled (default true).</p>
     */
    private void addDataSourceSaveFilters( final WiringEnv env, final WikiEngine.DataSourceBootProducts made ) {
        final FilterManager filterManager = env.filterManager();
        filterManager.addPageFilter( made.knowledge.chunkProjector(), com.wikantik.filters.SaveFilterPriority.CHUNK_PROJECTOR );
        final com.wikantik.page.subsystem.PageSubsystem.Services pages = subsystems.page();
        com.wikantik.knowledge.subsystem.KnowledgeWiringHelper.wireChunkLifecycle(
            made.knowledge.chunkProjector(), env.pageManager(),
            pages != null ? pages.pageRenamer() : null, engine );
        filterManager.addPageFilter( made.knowledge.frontmatterDefaultsFilter(), com.wikantik.filters.SaveFilterPriority.FRONTMATTER_DEFAULTS );
        com.wikantik.pagegraph.subsystem.PageGraphWiringHelper.wireSpineFilters(
            env.props(), made.structuralIndex, subsystems.core(), filterManager, env.pageManager(), engine );
        final boolean ownershipEnforcement = Boolean.parseBoolean(
            env.props().getProperty(
                com.wikantik.comments.PageOwnershipSaveFilter.PROP_ENFORCEMENT_ENABLED,
                "true" ) );
        filterManager.addPageFilter(
            new com.wikantik.comments.PageOwnershipSaveFilter(
                subsystems.persistence().pageOwners(),
                made.structuralIndex::resolveCanonicalIdFromSlug,
                ownershipEnforcement ),
            com.wikantik.filters.SaveFilterPriority.PAGE_OWNERSHIP );
    }

    /** Persistence lookup: whether {@code login} names a user in the Auth subsystem's user database. */
    private boolean userExistsLookup( final String login ) {
        if ( login == null || login.isBlank() ) return false;
        final com.wikantik.auth.subsystem.AuthSubsystem.Services auth = subsystems.auth();
        if ( auth == null || auth.users() == null ) return false;
        try {
            auth.users().getUserDatabase().findByLoginName( login );
            return true;
        } catch ( final com.wikantik.auth.NoSuchPrincipalException e ) {
            // An absent principal is the normal lookup-miss path, not an error.
            LOG.debug( "No user profile for login '{}': {}", login, e.getMessage() );
            return false;
        } catch ( final Exception e ) {
            LOG.warn( "userExistsLookup({}) failed: {}", login, e.getMessage(), e );
            return false;
        }
    }

    /** Persistence lookup: the frontmatter author of the page whose canonical_id is {@code canonicalId}. */
    private java.util.Optional< String > pageAuthorLookup( final String canonicalId ) {
        if ( canonicalId == null || canonicalId.isBlank() ) return java.util.Optional.empty();
        try {
            final com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services pg = subsystems.pageGraph();
            if ( pg == null || pg.structuralIndexService() == null ) return java.util.Optional.empty();
            final java.util.Optional< String > slug = pg.structuralIndexService().resolveSlugFromCanonicalId( canonicalId );
            if ( slug.isEmpty() ) return java.util.Optional.empty();
            final com.wikantik.page.subsystem.PageSubsystem.Services ps = subsystems.page();
            if ( ps == null || ps.pages() == null ) return java.util.Optional.empty();
            final com.wikantik.api.managers.PageManager pm = ps.pages();
            final com.wikantik.api.core.Page page = pm.getPage( slug.get() );
            if ( page == null ) return java.util.Optional.empty();
            final String author = page.getAuthor();
            if ( author == null || author.isBlank() ) return java.util.Optional.empty();
            return java.util.Optional.of( author );
        } catch ( final Exception e ) {
            LOG.warn( "pageAuthorLookup({}) failed: {}", canonicalId, e.getMessage(), e );
            return java.util.Optional.empty();
        }
    }

    /**
     * Persistence lookup: the login of the member a mention token's users.uid names. Resolved at call time because
     * the Auth bundle is rebuilt on manager swaps.
     */
    private java.util.Optional< String > loginForUserIdLookup( final String uid ) {
        final com.wikantik.auth.subsystem.AuthSubsystem.Services auth = subsystems.auth();
        if ( auth == null || auth.publicIdentity() == null ) return java.util.Optional.empty();
        return auth.publicIdentity().loginForUserId( uid );
    }
}
