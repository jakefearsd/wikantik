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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.cache.CachingManager;
import com.wikantik.content.PageRenamer;
import com.wikantik.content.RecentArticlesManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.event.WikiEngineEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.filters.FilterManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.runtime.boot.BootStep;
import com.wikantik.runtime.boot.WiringEnv;
import com.wikantik.search.SearchManager;
import com.wikantik.ui.CommandResolver;
import com.wikantik.url.URLConstructor;
import com.wikantik.util.ClassUtil;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;


/**
 *  Main implementation for {@link Engine}.
 *
 *  <P>
 *  Using this class:  Always get yourself an instance from JSP page by using the {@code WikiEngine.getInstance(..)} method.  Never create
 *  a new WikiEngine() from scratch, unless you're writing tests.
 *
 *  <p>
 *  The engine is a facade. It keeps the boot ORDER (in {@link #initialize}) and every {@link #getManager} lookup
 *  (DecompositionArchTest freezes that method's caller set), and delegates the work to package-private collaborators:
 *  {@link EngineSettings} (property-derived settings), {@link EngineSubsystems} (the typed subsystem snapshots),
 *  {@link EngineBootstrap} (startup phases and the HA runtime), {@link DataSourceSubsystemsBoot} (the
 *  datasource-backed boot steps), {@link EngineServiceLifecycle} (background services and shutdown),
 *  {@link ContextRetrievalPatcher} (the post-boot retrieval seam) and {@link WikiEngineInstances} (the
 *  per-context instance cache).
 *
 *  <p>
 *  {@inheritDoc}
 */
@SuppressWarnings( { "PMD.SingleMethodSingleton", "PMD.SingletonClassReturningNewInstance" } )
// WikiEngine is one-per-ServletContext, not a global singleton: getInstance(...) overloads look up or create the
// engine keyed on the context, and the "new" call PMD flags only runs when no engine is cached for that context.
public class WikiEngine implements Engine {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    /** Property-derived settings and the servlet binding. Declared first: the constructor binds into it. */
    private final EngineSettings settings = new EngineSettings();

    /**
     * The late-bound service registry: replaces the former 78 per-class typed backing
     * fields and their class-to-writer/reader dispatch maps. New services
     * register here via setManager — never as a WikiEngine field.
     */
    private final com.wikantik.core.registry.EngineServiceRegistry serviceRegistry = EngineSubsystems.newServiceRegistry();

    /** The typed subsystem snapshots and their rebuild-on-swap rules. */
    private final EngineSubsystems subsystems = new EngineSubsystems( this );

    /** Background services (work sweeper and dispatcher) and the shutdown sequence. */
    private final EngineServiceLifecycle lifecycle = new EngineServiceLifecycle( this );

    /** The startup phases and the HA runtime. */
    private final EngineBootstrap bootstrap = new EngineBootstrap( this, settings, subsystems, lifecycle );

    /** The datasource-backed boot steps; holds the strong refs that keep their event listeners alive. */
    private final DataSourceSubsystemsBoot dataSourceBoot = new DataSourceSubsystemsBoot( this, subsystems, lifecycle );

    /** The post-boot ContextRetrievalService seam. */
    private final ContextRetrievalPatcher retrievalPatcher = new ContextRetrievalPatcher( this, subsystems, settings );

    /** engine is up and running or not */
    private volatile boolean isConfigured;

    /** Stores wikiengine attributes. */
    private final Map< String, Object > attributes = new ConcurrentHashMap<>();

    // Ckpt A2: managers Map deleted. 2026-07-02 (ADR-0008): the 78 typed mgr_* fields
    // deleted too — all service reads/writes now go through the EngineServiceRegistry.

    /** Audit wired holder (service, writer, read policy, listeners); null when no datasource. Retains strong listener refs. */
    private volatile com.wikantik.audit.AuditWiringHelper.Wired auditWired;

    /** Per-mode context-bundle candidate sources; set at search wiring, read at the retrieval-patch seam.
     *  Null when the dense index is unavailable (bundle then falls back to the page-gated path).
     *  A plain field — not a manager — so it carries no snapshot machinery. */
    private volatile Map< com.wikantik.api.bundle.RetrievalMode,
                          com.wikantik.knowledge.bundle.SectionCandidateSource > bundleSectionSources;

    /** The single canonical dense index, wired by {@code SearchWiringHelper} and read by
     *  {@code SearchSubsystemFactory}. A typed field instead of the manager registry to
     *  satisfy the no-new-getManager-callers architecture rule. */
    private volatile com.wikantik.search.hybrid.ChunkVectorIndex chunkVectorIndex;

    /** Retrieval-query log; set at startup, read by the retrieval endpoints. Null when disabled
     *  or not yet wired (callers no-op). A plain field — carries no snapshot machinery. */
    private volatile com.wikantik.api.querylog.QueryLogService queryLogService;

    private volatile com.wikantik.api.querylog.QueryLogReader queryLogReader;

    /** Content-opportunity engine facade (content-intelligence design §7.5.1); set at startup,
     *  read by the read surfaces (MCP tools / admin page) once they exist. Null when disabled or
     *  not yet wired (callers no-op). A plain field — carries no snapshot machinery, matching
     *  {@code queryLogReader}'s pattern (DecompositionArchTest R-2: not a manager). */
    private volatile com.wikantik.insights.runtime.ContentOpportunityService contentOpportunityService;

    /** Work-management service; set at startup, null while {@code wikantik.work.enabled} is false (callers no-op).
     *  A plain field, like {@code contentOpportunityService} (DecompositionArchTest R-2: not a manager). */
    private volatile com.wikantik.work.WorkService workService;

    /** Briefing-request log; set at startup, read by nothing yet (write-only telemetry). Null
     *  when disabled or not yet wired (callers no-op). A plain field — carries no snapshot
     *  machinery. */
    private volatile com.wikantik.api.briefing.BriefingLogService briefingLogService;

    /** What earlier datasource boot steps build and later ones consume; one instance per boot. */
    static final class DataSourceBootProducts {
        com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services knowledge;
        com.wikantik.pagegraph.spine.DefaultStructuralIndexService structuralIndex;
        com.wikantik.admin.ContentIndexRebuildService contentIndexRebuild;
        com.wikantik.ontology.runtime.OntologyRebuildCoordinator ontologyCoordinator;
    }

    /** The late-bound service registry. New services register here via setManager — never as a WikiEngine field. */
    public com.wikantik.core.registry.EngineServiceRegistry serviceRegistry() { return serviceRegistry; }

    /** Returns the hybrid-retrieval async embedding listener (for composing the entity-extraction chain). */
    public com.wikantik.search.embedding.AsyncEmbeddingIndexListener getHybridIndexListener() {
        // Read the registry directly — WikiEngine-internal reads must not go through the
        // getManager() service-locator (ArchUnit R-2 freezes its caller set).
        return serviceRegistry.get( com.wikantik.search.embedding.AsyncEmbeddingIndexListener.class );
    }

    /**
     *  Gets a WikiEngine related to this servlet.  Since this method is only called from JSP pages (and JspInit()) to be specific,
     *  we throw a RuntimeException if things don't work.
     *
     *  @param config The ServletConfig object for this servlet.
     *  @return A WikiEngine instance.
     *  @throws InternalWikiException in case something fails. This is a RuntimeException, so be prepared for it.
     */
    public static synchronized WikiEngine getInstance( final ServletConfig config ) throws InternalWikiException {
        return getInstance( config.getServletContext(), null );
    }

    /**
     *  Gets a WikiEngine related to the servlet. Works like getInstance(ServletConfig), but does not force the Properties object.
     *  This method is just an optional way of initializing a WikiEngine for embedded JSPWiki applications; normally, you
     *  should use getInstance(ServletConfig).
     *
     *  @param config The ServletConfig of the webapp servlet/JSP calling this method.
     *  @param props  A set of properties, or null, if we are to load JSPWiki's default wikantik.properties (this is the usual case).
     *
     *  @return One well-behaving WikiEngine instance.
     */
    public static synchronized WikiEngine getInstance( final ServletConfig config, final Properties props ) {
        return getInstance( config.getServletContext(), props );
    }

    /**
     *  Gets a WikiEngine related to the servlet. Works just like getInstance( ServletConfig )
     *
     *  @param context The ServletContext of the webapp servlet/JSP calling this method.
     *  @param props  A set of properties, or null, if we are to load JSPWiki's default wikantik.properties (this is the usual case).
     *  @return One fully functional, properly behaving WikiEngine.
     *  @throws InternalWikiException If the WikiEngine instantiation fails.
     */
    public static synchronized WikiEngine getInstance( final ServletContext context, final Properties props ) throws InternalWikiException {
        return WikiEngineInstances.getOrCreate( context, props );
    }

    /**
     *  Instantiate the WikiEngine using a given set of properties. Use this constructor for testing purposes only.
     *
     *  @param properties A set of properties to use to initialize this WikiEngine.
     *  @throws WikiException If the initialization fails.
     */
    public WikiEngine( final Properties properties ) throws WikiException {
        start( properties );
    }

    /**
     *  Instantiate using this method when you're running as a servlet and WikiEngine will figure out where to look for the property file.
     *  Do not use this method - use WikiEngine.getInstance() instead.
     *
     *  @param context A ServletContext.
     *  @param appid   An Application ID.  This application is a unique random string which is used to recognize this WikiEngine.
     *  @throws WikiException If the WikiEngine construction fails.
     */
    protected WikiEngine( final ServletContext context, final String appid ) throws WikiException {
        // Stash the WikiEngine in the servlet context
        settings.bindServletContext( context, this );
    }

    /**
     *  Does all the real initialization, in its load-bearing order: settings and HA runtime, managers, the Core/Auth/
     *  Page/Rendering snapshots, the datasource subsystems, audit, Search, extra components, the post-construction
     *  Knowledge refresh, Page Graph, the servlet-context stash, the standby catch-up and the "started" sequence.
     */
    @Override
    public final void initialize( final Properties props ) throws WikiException {
        bootstrap.beginStartup( props );

        // A start that fails after the install must give the runtime and its guard back, or a closed
        // lease-mode guard would leak into every later engine in this JVM.
        boolean started = false;
        try {
            //
            //  Initialize the important modules.  Any exception thrown by the managers means that we will not start up.
            //  The managers and the subsystem phases below must run inside this try so a startup failure aborts the
            //  whole engine; managerStartFailure preserves the original per-type diagnostics.
            //  getManager() lookups stay in initialize() — the decomposition ArchUnit rule freezes getManager
            //  callers by method, so the collaborators receive what they need as parameters.
            //
            try {
                bootstrap.initManagers( props );
                bootstrap.initFrontmatterMetadataCache( getManager( PageManager.class ) );
                bootstrap.wireCorePageFilters( getManager( FilterManager.class ),
                    getManager( ReferenceManager.class ), getManager( SearchManager.class ) );
                subsystems.buildCoreAuthPageRendering( props, settings.servletContext(),
                    getManager( SystemPageRegistry.class ),
                    getManager( RecentArticlesManager.class ) );

                // Phase 9: Knowledge subsystem (optional — requires datasource
                // configuration). Builds the persistence snapshot internally.
                initDataSourceSubsystems( props );

                // Audit subsystem is initialized independently of Knowledge init so a
                // Knowledge failure cannot silently disable auditing. initDataSourceSubsystems swallows
                // its own exceptions, so this runs on both the happy and the failed path.
                initAuditSubsystem( props );

                subsystems.buildSearch();
            } catch( final Exception e ) {
                throw bootstrap.managerStartFailure( e );
            }

            bootstrap.initExtraComponents( ClassUtil.getExtraClassMappings() );

            // Phase 8 Ckpt 1.5: rebuild the KnowledgeSubsystem.Services record with the post-construction services
            // wired into the manager registry by the datasource boot after KnowledgeSubsystemFactory.create() returned.
            // ContextRetrievalService is wired even later by ContextRetrievalServiceInitializer (a servlet listener);
            // patchContextRetrievalService() fills it in once the servlet listener fires.
            subsystems.knowledge( rebuildKnowledgeSubsystemWithPostConstructionServices( subsystems.knowledge() ) );

            subsystems.buildPageGraph();
            subsystems.stashOn( settings.servletContext() );

            if ( bootstrap.leaseMode() ) {
                // A warm standby follows the active container's writes so promotion is quick.
                bootstrap.installStandbyCatchUp( props,
                    getManager( com.wikantik.ontology.runtime.OntologyRuntime.class ),
                    getManager( com.wikantik.derived.ConnectorConfigService.class ),
                    getManager( com.wikantik.search.hybrid.LuceneBm25ChunkIndex.class ) );
            }

            bootstrap.completeStartup();
            started = true;
        } finally {
            bootstrap.releaseIfNotStarted( started );
        }
        isConfigured = true;
    }

    /** Retrieves the object registered under the given type key. Not part of the {@link Engine} interface. */
    public < T > T getManager( final Class< T > manager ) {
        return subsystems.lookup( serviceRegistry, manager );
    }

    /**
     * The content-changed date service, read straight from the registry (not via {@link #getManager}, whose callers
     * are frozen by ArchUnit).
     *
     * @return the service, or null when no datasource is configured
     */
    public com.wikantik.seo.ContentDateService getContentDateService() {
        return serviceRegistry.get( com.wikantik.seo.ContentDateService.class );
    }

    /**
     * Registers an object under the given type key, then rebuilds the typed subsystem snapshot that holds that type,
     * if it is already built (see {@link EngineSubsystems#afterManagerSwap}). Not part of the {@link Engine} interface.
     */
    public < T > void setManager( final Class< T > clazz, final T manager ) {
        serviceRegistry.put( clazz, manager );
        subsystems.afterManagerSwap( clazz );
    }

    /** The async audit service; {@code null} when no datasource is configured. */
    public com.wikantik.audit.AuditService getAuditService() {
        return EngineAudit.service( auditWired );
    }

    /** The read-audit policy; {@code null} when no datasource is configured. */
    public com.wikantik.audit.AuditReadPolicy getAuditReadPolicy() {
        return EngineAudit.readPolicy( auditWired );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isConfigured() {
        return isConfigured;
    }

    /**
     *  Initializes the reference manager. Scans all existing WikiPages for
     *  internal links and adds them to the ReferenceManager object.
     *
     *  @throws WikiException If the reference manager initialization fails.
     */
    public void initReferenceManager() throws WikiException {
        bootstrap.initReferenceManager( getManager( ReferenceManager.class ),
            getManager( PageManager.class ), getManager( AttachmentManager.class ) );
    }

    /**
     * Initialises the datasource-backed subsystems when a JNDI datasource is configured: resolves the datasource and
     * every collaborator the wiring needs into a {@link WiringEnv} — this method is the approved {@code getManager}
     * caller (DecompositionArchTest), so no step looks anything up — and starts the boot steps.
     *
     * @param props engine properties
     */
    private void initDataSourceSubsystems( final Properties props ) {
        final DataSourceSubsystemsBoot.Resolved resolved = dataSourceBoot.resolve( props );
        if ( resolved == null ) {
            return;
        }
        dataSourceBoot.start( resolved.name(), new WiringEnv( props, resolved.dataSource(),
            getManager( SearchManager.class ),
            com.wikantik.api.observability.MeterRegistryHolder.get(),
            getManager( PageManager.class ),
            getManager( FilterManager.class ),
            getManager( ReferenceManager.class ),
            getManager( CachingManager.class ),
            serviceRegistry.get( AttachmentManager.class ),
            serviceRegistry.get( PageRenamer.class ) ) );
    }

    /**
     * The datasource boot steps in their load-bearing start order (see {@link DataSourceSubsystemsBoot#steps}).
     * Overridable so a test engine can inject a step.
     *
     * @param made where steps leave what later steps consume
     * @return the steps, in start order
     */
    List< BootStep > dataSourceBootSteps( final DataSourceBootProducts made ) {
        return dataSourceBoot.steps( made );
    }

    /**
     * Construct the audit subsystem via {@link com.wikantik.audit.AuditWiringHelper}. Called from
     * {@link #initialize} independently of Knowledge init so a Knowledge failure cannot silently disable
     * auditing. Managers are resolved HERE (this method is the approved getManager caller) and may be null
     * if their subsystems failed to build — read-gating degrades, audit still runs. A failure is logged and startup
     * continues: auditing must never stop the engine from starting.
     */
    private void initAuditSubsystem( final Properties props ) {
        try {
            this.auditWired = com.wikantik.audit.AuditWiringHelper.wireAudit( props, EngineAudit.dataSource( props ),
                new com.wikantik.audit.AuditWiringHelper.Managers(
                    getManager( PageManager.class ),
                    getManager( com.wikantik.api.pagegraph.StructuralIndexService.class ),
                    getManager( AuthenticationManager.class ),
                    getManager( AuthorizationManager.class ),
                    getManager( UserManager.class ),
                    getManager( GroupManager.class ),
                    getManager( com.wikantik.content.PageRenamer.class ),
                    com.wikantik.render.subsystem.RenderingSubsystemBridge.fromLegacyEngine( this ).filterManager() ) );
        } catch ( final RuntimeException e ) {
            // Never break engine startup because of auditing; never swallow silently.
            LOG.warn( "Audit subsystem initialization failed; continuing without audit.", e );
        }
    }

    /** Stops the audit writer once its queue is written (bounded at 10 s); a second call finds nothing left to do. */
    void drainAuditQueue() {
        EngineAudit.drain( auditWired );
    }

    /** {@inheritDoc} */
    @Override
    public Properties getWikiProperties() {
        return settings.properties();
    }

    /**
     * The persistence-subsystem's {@link com.wikantik.pagegraph.spine.PageCanonicalIdsDao},
     * or {@code null} before the persistence subsystem is built. Exposed so post-startup
     * wiring (e.g. {@code BundleServiceWiring}) can resolve slug → canonical_id without
     * re-resolving the JNDI datasource.
     */
    public com.wikantik.pagegraph.spine.PageCanonicalIdsDao pageCanonicalIdsDao() {
        return subsystems.pageCanonicalIds();
    }

    /** Called by {@code SearchWiringHelper} once the dense index + query embedder are built. */
    public void setBundleSectionSources( final Map< com.wikantik.api.bundle.RetrievalMode,
                                                    com.wikantik.knowledge.bundle.SectionCandidateSource > sources ) {
        this.bundleSectionSources = sources;
    }

    /** The per-mode dense-chunk candidate sources, or {@code null} if the dense index was not wired. */
    public Map< com.wikantik.api.bundle.RetrievalMode,
                com.wikantik.knowledge.bundle.SectionCandidateSource > bundleSectionSources() {
        return bundleSectionSources;
    }

    /** Called by {@code SearchWiringHelper} once the dense index backend has been constructed. */
    public void setChunkVectorIndex( final com.wikantik.search.hybrid.ChunkVectorIndex index ) {
        this.chunkVectorIndex = index;
    }

    /** The wired dense index, or {@code null} if it has not been wired yet. */
    public com.wikantik.search.hybrid.ChunkVectorIndex getChunkVectorIndex() {
        return chunkVectorIndex;
    }

    /** Called at startup once the persistence DataSource is available. */
    public void setQueryLogService( final com.wikantik.api.querylog.QueryLogService service ) {
        this.queryLogService = service;
    }

    /** The retrieval-query log service, or {@code null} if logging was not wired. */
    public com.wikantik.api.querylog.QueryLogService queryLogService() {
        return queryLogService;
    }

    /** Called at startup once the persistence DataSource is available. */
    public void setQueryLogReader( final com.wikantik.api.querylog.QueryLogReader reader ) {
        this.queryLogReader = reader;
    }

    /** The query-log read side; {@code null} when no datasource is configured. */
    public com.wikantik.api.querylog.QueryLogReader queryLogReader() {
        return queryLogReader;
    }

    /** Called at startup once the persistence DataSource is available. */
    public void setContentOpportunityService(
            final com.wikantik.insights.runtime.ContentOpportunityService service ) {
        this.contentOpportunityService = service;
    }

    /** The content-opportunity engine facade, or {@code null} if it was not wired. */
    public com.wikantik.insights.runtime.ContentOpportunityService contentOpportunityService() {
        return contentOpportunityService;
    }

    /** The agent field-report service, or {@code null} if it was not wired. */
    public com.wikantik.agentreports.AgentReportService agentReportService() {
        return dataSourceBoot.agentReportService();
    }

    /** Called at startup once the persistence DataSource is available. */
    public void setWorkService( final com.wikantik.work.WorkService service ) {
        this.workService = service;
    }

    /** The work-management service, or {@code null} if the feature is off or was not wired. */
    public com.wikantik.work.WorkService workService() {
        return workService;
    }

    /** Called at startup once the persistence DataSource is available. */
    public void setBriefingLogService( final com.wikantik.api.briefing.BriefingLogService service ) {
        this.briefingLogService = service;
    }

    /** The briefing-log service, or {@code null} if logging was not wired. */
    public com.wikantik.api.briefing.BriefingLogService briefingLogService() {
        return briefingLogService;
    }

    /** {@inheritDoc} */
    @Override
    public String getWorkDir() {
        return settings.workDir();
    }

    /** {@inheritDoc} */
    @Override
    public String getTemplateDir() {
        return settings.templateDir();
    }

    /** {@inheritDoc} */
    @Override
    public Date getStartTime() {
        return settings.startTime();
    }

    /** {@inheritDoc} */
    @Override
    public String getBaseURL() {
        return settings.baseURL();
    }

    /** {@inheritDoc} */
    @Override
    public String getInterWikiURL( final String wikiName ) {
        return settings.interWikiURL( wikiName );
    }

    /** {@inheritDoc} */
    @Override
    public String getURL( final String context, final String pageName, final String params ) {
        return settings.url( getManager( URLConstructor.class ), context, pageName, params );
    }

    /** {@inheritDoc} */
    @Override
    public String getFrontPage() {
        return settings.frontPage();
    }

    /** {@inheritDoc} */
    @Override
    public ServletContext getServletContext() {
        return settings.servletContext();
    }

    /**
     * Rebuilds the {@link com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services}
     * record by copying the core fields and filling in the post-construction services that were registered
     * into the manager registry after {@code KnowledgeSubsystemFactory.create()} returned.
     *
     * <p>Phase 8 Ckpt 1.5 of the wikantik-main decomposition. Called once
     * from {@code initialize()} just before the {@code WikiSubsystems} bundle
     * is stashed on the {@code ServletContext}. The retrieval trio is
     * installed later into the shared set-once holder by
     * {@code patchContextRetrievalService}.</p>
     *
     * @param base the record the datasource boot built, or null when there is none
     * @return the rebuilt record, or null when {@code base} is null
     */
    private com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services
    rebuildKnowledgeSubsystemWithPostConstructionServices(
            final com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services base ) {
        if ( base == null ) {
            return null;
        }
        return new com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services(
            base.contentChunkRepository(),
            base.chunkProjector(),
            base.frontmatterDefaultsFilter(),
            getManager( com.wikantik.api.agent.ForAgentProjectionService.class ),
            getManager( com.wikantik.api.eval.RetrievalQualityRunner.class ),
            /* retrieval — carry the factory's empty set-once holder; the trio is
               installed into it later by patchContextRetrievalService */ base.retrieval()
        );
    }

    /**
     * Returns the Knowledge subsystem's services bundle, or {@code null} if
     * the subsystem failed to initialize or the engine ran without a
     * datasource.
     *
     * <p>Phase 1 of the wikantik-main subsystem decomposition. New code
     * should obtain Knowledge services this way; legacy code uses
     * {@link #getManager(Class)} until migrated.</p>
     */
    public com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services getKnowledgeSubsystem() {
        return subsystems.knowledge();
    }

    /**
     * Installs the retrieval trio ({@code ContextRetrievalService} plus the bundle and
     * briefing assemblers derived from it) into the live Knowledge subsystem's set-once
     * holder.
     *
     * <p>{@code ContextRetrievalService} cannot be present at engine-boot time because it
     * is wired by {@code ContextRetrievalServiceInitializer} (a {@code ServletContextListener})
     * that fires after {@code initialize()} returns. Call this method from that listener
     * once the service is available. Because the {@code Services} record and the
     * {@code WikiSubsystems} stash hold the same {@code AtomicReference}, no record rebuild
     * or stash refresh is needed — servlet callers see the trio the moment it is installed.</p>
     *
     * <p>Idempotent: a duplicate call is refused by the set-once install (logged at WARN)
     * and, in particular, can no longer start a second {@code BundleEvalScheduler}.</p>
     *
     * <p>If the knowledge subsystem is not present (no datasource) this is a no-op.</p>
     */
    public synchronized void patchContextRetrievalService(
            final com.wikantik.api.knowledge.ContextRetrievalService svc ) {
        retrievalPatcher.patch( svc );
    }

    /**
     * Returns the Core subsystem's services bundle, or {@code null} when the
     * engine has not yet completed initialization.
     *
     * <p>Phase 2 of the wikantik-main subsystem decomposition. New code
     * should obtain typed properties, the event bus, the metrics registry,
     * and the leaf managers (SystemPageRegistry, RecentArticlesManager)
     * through this accessor.</p>
     */
    public com.wikantik.core.subsystem.CoreSubsystem.Services getCoreSubsystem() {
        return subsystems.core();
    }

    /**
     * Returns the Persistence subsystem's services bundle, or {@code null}
     * when the engine booted without a configured datasource (unit-test
     * paths).
     *
     * <p>Phase 3 of the wikantik-main subsystem decomposition. New code
     * should obtain JDBC repositories / DAOs through this accessor; legacy
     * code constructs them inline until migrated.</p>
     */
    public com.wikantik.persistence.subsystem.PersistenceSubsystem.Services getPersistenceSubsystem() {
        return subsystems.persistence();
    }

    /**
     * Returns the Auth subsystem's services bundle, or {@code null} when
     * the engine has not yet completed initialization.
     *
     * <p>Phase 4 of the wikantik-main subsystem decomposition. New code
     * should obtain the auth managers, web-container authorizer, and
     * API-key service through this accessor.</p>
     */
    public com.wikantik.auth.subsystem.AuthSubsystem.Services getAuthSubsystem() {
        return subsystems.auth();
    }

    /**
     * Returns the Page subsystem's services bundle, or {@code null} when
     * the engine has not yet completed initialization.
     *
     * <p>Phase 5 of the wikantik-main subsystem decomposition. New code
     * should obtain {@link com.wikantik.api.managers.PageManager},
     * {@link com.wikantik.api.managers.AttachmentManager},
     * {@link com.wikantik.content.PageRenamer}, the page-save helper, and
     * the underlying {@link com.wikantik.api.providers.PageProvider} chain
     * through this accessor.</p>
     */
    public com.wikantik.page.subsystem.PageSubsystem.Services getPageSubsystem() {
        return subsystems.page();
    }

    /**
     * Returns the Rendering subsystem's services bundle, or {@code null}
     * when the engine has not yet completed initialization.
     *
     * <p>Phase 6 of the wikantik-main subsystem decomposition. New code
     * should obtain {@link com.wikantik.render.RenderingManager},
     * {@link com.wikantik.plugin.PluginManager},
     * {@link com.wikantik.filters.FilterManager}, and
     * {@link com.wikantik.diff.DifferenceManager} through this accessor.
     * Phase 6 Ckpt 4 will additionally expose the four decomposed
     * SpamFilter helpers on the same record.</p>
     */
    public com.wikantik.render.subsystem.RenderingSubsystem.Services getRenderingSubsystem() {
        return subsystems.rendering();
    }

    /**
     * Returns the Search subsystem's services bundle, or {@code null}
     * when the engine has not yet completed initialization.
     *
     * <p>Phase 7 of the wikantik-main subsystem decomposition. New code
     * should obtain {@link com.wikantik.search.SearchManager},
     * {@link com.wikantik.search.SearchProvider}, hybrid retrieval
     * services, and the embedding pipeline through this accessor. Phase 7
     * Ckpt 4 will additionally expose the three decomposed Lucene helpers
     * on the same record.</p>
     */
    public com.wikantik.search.subsystem.SearchSubsystem.Services getSearchSubsystem() {
        return subsystems.search();
    }

    /**
     * Returns the Page Graph subsystem's services bundle, or {@code null}
     * when the engine has not yet completed initialization.
     *
     * <p>Phase 9 Checkpoint 1 of the wikantik-main subsystem decomposition. New
     * code should obtain {@link com.wikantik.api.pagegraph.StructuralIndexService},
     * {@link com.wikantik.api.pagegraph.PageGraphService},
     * {@link com.wikantik.api.managers.ReferenceManager}, and
     * {@link com.wikantik.admin.ContentIndexRebuildService} through this
     * accessor rather than via {@code getManager(Class)}.</p>
     */
    public com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services getPageGraphSubsystem() {
        return subsystems.pageGraph();
    }

    /** {@inheritDoc} */
    @Override
    public Collection< String > getAllInterWikiLinks() {
        return settings.allInterWikiLinks();
    }

    /** {@inheritDoc} */
    @Override
    public Collection< String > getAllInlinedImagePatterns() {
        return settings.allInlinedImagePatterns();
    }

    /** {@inheritDoc} */
    @Override
    public String getSpecialPageReference( final String original ) {
        return getManager( CommandResolver.class ).getSpecialPageReference( original );
    }

    /** {@inheritDoc} */
    @Override
    public String getApplicationName() {
        return settings.applicationName();
    }

    /** {@inheritDoc} */
    @Override
    public String getFinalPageName( final String page ) throws ProviderException {
        return getManager( CommandResolver.class ).getFinalPageName( page );
    }

    /** {@inheritDoc} */
    @Override
    public String encodeName( final String pagename ) {
        return settings.encodeName( pagename );
    }

    /** {@inheritDoc} */
    @Override
    public String decodeName( final String pagerequest ) {
        return settings.decodeName( pagerequest );
    }

    /** {@inheritDoc} */
    @Override
    public Charset getContentEncoding() {
        return settings.contentEncoding();
    }

    /**
     * {@inheritDoc}
     * <p>It is called by {@link WikiServlet#destroy()}. When this method is called, it fires a "shutdown" WikiEngineEvent to
     * all registered listeners.
     */
    @Override
    public void shutdown() {
        lifecycle.shutdown( bootstrap.haRuntime(), getManager( CachingManager.class ), getManager( FilterManager.class ) );
    }

    /** {@inheritDoc} */
    @Override
    public String getRootPath() {
        return settings.rootPath();
    }

    /** {@inheritDoc} */
    @Override
    public final synchronized void addWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.addWikiEventListener( this, listener );
    }

    /** {@inheritDoc} */
    @Override
    public final synchronized void removeWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.removeWikiEventListener( this, listener );
    }

    /**
     * Fires a WikiEngineEvent to all registered listeners.
     *
     * @param type  the event type
     */
    protected final void fireEvent( final int type ) {
        EngineServiceLifecycle.fireIfListening( this, () -> new WikiEngineEvent( this, type ) );
    }

    /**
     * Fires a WikiPageEvent to all registered listeners.
     *
     * @param type  the event type
     */
    protected final void firePageEvent( final int type, final String pageName ) {
        EngineServiceLifecycle.fireIfListening( this, () -> new WikiPageEvent( this, type, pageName ) );
    }

    /** {@inheritDoc} */
    @Override
    public void setAttribute( final String key, final Object value ) {
        attributes.put( key, value );
    }

    /** {@inheritDoc} */
    @Override
    @SuppressWarnings( "unchecked" )
    public < T > T getAttribute( final String key ) {
        return ( T )attributes.get( key );
    }

    /** {@inheritDoc} */
    @Override
    @SuppressWarnings( "unchecked" )
    public < T > T removeAttribute( final String key ) {
        return ( T )attributes.remove( key );
    }

}
