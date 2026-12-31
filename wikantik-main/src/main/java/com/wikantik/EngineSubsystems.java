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

import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.auth.subsystem.AuthSubsystem;
import com.wikantik.content.RecentArticlesManager;
import com.wikantik.core.registry.EngineServiceRegistry;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.knowledge.subsystem.KnowledgeSubsystem;
import com.wikantik.page.subsystem.PageSubsystem;
import com.wikantik.pagegraph.subsystem.PageGraphSubsystem;
import com.wikantik.persistence.subsystem.PersistenceSubsystem;
import com.wikantik.render.subsystem.RenderingSubsystem;
import com.wikantik.search.subsystem.SearchSubsystem;
import jakarta.servlet.ServletContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * The engine's typed subsystem snapshots (Core, Persistence, Auth, Page, Rendering, Search, Knowledge, Page Graph):
 * when each is built during boot, how a hot-swapped manager rebuilds the snapshot that holds it, and the
 * {@code getManager} fallthrough to the Core snapshot for the two leaf managers that left the registry.
 *
 * <p>Extracted from {@link WikiEngine}, which delegates its {@code get*Subsystem()} accessors, {@code getManager} and
 * {@code setManager} here. Invariants: a snapshot is null until its factory runs at the right moment in
 * {@code initialize}; {@link #afterManagerSwap} never builds a snapshot that does not yet exist (a partial boot-time
 * snapshot would poison later initializers), it only rebuilds one that does. Thread safety: the snapshots are written
 * on the boot thread (and by {@link #afterManagerSwap}) and, apart from the volatile Knowledge one, are plain fields; a
 * thread that starts before boot finishes may see a snapshot as null, so start-up paths must not rely on one.
 * Logs under the {@code WikiEngine} logger.</p>
 */
final class EngineSubsystems {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    /**
     * Maps each class key to the subsystem-snapshot rebuilder that must run when that class is hot-swapped via
     * {@code WikiEngine.setManager}.  One entry per class; the lambda is a no-op if the relevant subsystem snapshot is
     * still null (i.e. during boot).
     *
     * <p>ContextRetrievalService is intentionally absent: it is wired post-boot by
     * ContextRetrievalServiceInitializer; including it would overwrite the patched service before the patch can be
     * re-applied.</p>
     */
    private static final Map< Class< ? >, Consumer< EngineSubsystems > > SNAPSHOT_REBUILDERS;

    static {
        final IdentityHashMap< Class< ? >, Consumer< EngineSubsystems > > s = new IdentityHashMap<>( 128 );
        // Auth
        final Consumer< EngineSubsystems > rebuildAuth =
            e -> { if ( e.authSubsystem != null ) e.authSubsystem = com.wikantik.auth.subsystem.AuthSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.auth.AuthenticationManager.class,      rebuildAuth );
        s.put( com.wikantik.auth.AuthorizationManager.class,       rebuildAuth );
        s.put( com.wikantik.auth.UserManager.class,                rebuildAuth );
        s.put( com.wikantik.auth.authorize.GroupManager.class,     rebuildAuth );
        s.put( com.wikantik.auth.acl.AclManager.class,             rebuildAuth );
        // Page
        final Consumer< EngineSubsystems > rebuildPage =
            e -> { if ( e.pageSubsystem != null ) e.pageSubsystem = com.wikantik.page.subsystem.PageSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.api.managers.PageManager.class,        rebuildPage );
        s.put( com.wikantik.api.managers.AttachmentManager.class,  rebuildPage );
        s.put( com.wikantik.content.PageRenamer.class,             rebuildPage );
        s.put( com.wikantik.api.managers.ReferenceManager.class,   e -> {
            if ( e.pageSubsystem    != null ) e.pageSubsystem    = com.wikantik.page.subsystem.PageSubsystemBridge.rebuildFromManagers( e.engine );
            if ( e.pageGraphSubsystem != null ) e.pageGraphSubsystem = com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge.rebuildFromManagers( e.engine );
        } );
        // Core
        final Consumer< EngineSubsystems > rebuildCore =
            e -> { if ( e.coreSubsystem != null ) e.coreSubsystem = com.wikantik.core.subsystem.CoreSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.cache.CachingManager.class,                   rebuildCore );
        s.put( com.wikantik.variables.VariableManager.class,              rebuildCore );
        s.put( com.wikantik.ui.progress.ProgressManager.class,            rebuildCore );
        s.put( com.wikantik.ui.CommandResolver.class,                     rebuildCore );
        s.put( com.wikantik.url.URLConstructor.class,                     rebuildCore );
        s.put( com.wikantik.i18n.InternationalizationManager.class,       rebuildCore );
        // Rendering
        final Consumer< EngineSubsystems > rebuildRendering =
            e -> { if ( e.renderingSubsystem != null ) e.renderingSubsystem = com.wikantik.render.subsystem.RenderingSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.render.RenderingManager.class,         rebuildRendering );
        s.put( com.wikantik.plugin.PluginManager.class,            rebuildRendering );
        s.put( com.wikantik.filters.FilterManager.class,           rebuildRendering );
        s.put( com.wikantik.diff.DifferenceManager.class,          rebuildRendering );
        // Search
        final Consumer< EngineSubsystems > rebuildSearch =
            e -> { if ( e.searchSubsystem != null ) e.searchSubsystem = com.wikantik.search.subsystem.SearchSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.search.SearchManager.class,                                  rebuildSearch );
        s.put( com.wikantik.search.SearchProvider.class,                                 rebuildSearch );
        s.put( com.wikantik.search.hybrid.HybridSearchService.class,                     rebuildSearch );
        s.put( com.wikantik.search.hybrid.QueryEmbedder.class,                           rebuildSearch );
        s.put( com.wikantik.search.hybrid.InMemoryChunkVectorIndex.class,                rebuildSearch );
        s.put( com.wikantik.search.hybrid.ChunkVectorIndex.class,                        rebuildSearch );
        s.put( com.wikantik.search.embedding.EmbeddingIndexService.class,                rebuildSearch );
        s.put( com.wikantik.search.embedding.OllamaEmbeddingClient.class,                rebuildSearch );
        s.put( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class,            rebuildSearch );
        s.put( com.wikantik.search.embedding.AsyncEmbeddingIndexListener.class,          rebuildSearch );
        s.put( com.wikantik.search.FrontmatterMetadataCache.class,                       rebuildSearch );
        s.put( com.wikantik.search.subsystem.lucene.LuceneIndexer.class,                 rebuildSearch );
        s.put( com.wikantik.search.subsystem.lucene.LuceneSearcher.class,                rebuildSearch );
        s.put( com.wikantik.search.subsystem.lucene.LuceneIndexLifecycle.class,          rebuildSearch );
        // Page Graph
        final Consumer< EngineSubsystems > rebuildPageGraph =
            e -> { if ( e.pageGraphSubsystem != null ) e.pageGraphSubsystem = com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.api.pagegraph.StructuralIndexService.class,                  rebuildPageGraph );
        s.put( com.wikantik.api.pagegraph.PageGraphService.class,                        rebuildPageGraph );
        s.put( com.wikantik.admin.ContentIndexRebuildService.class,                      rebuildPageGraph );
        s.put( com.wikantik.ontology.runtime.OntologyRebuildCoordinator.class,           rebuildPageGraph );
        s.put( com.wikantik.drift.DriftSweepService.class,                               rebuildPageGraph );
        s.put( com.wikantik.citation.CitationRepository.class,                           rebuildPageGraph );
        s.put( com.wikantik.citation.CitationSync.class,                                 rebuildPageGraph );
        s.put( com.wikantik.seo.ContentDateService.class,                                e -> {} ); // no subsystem snapshot
        s.put( com.wikantik.pagegraph.spine.PageVerificationDao.class,                   e -> {} ); // no subsystem snapshot
        s.put( com.wikantik.pagegraph.spine.TrustedAuthorsDao.class,                     e -> {} ); // no subsystem snapshot
        s.put( com.wikantik.pagegraph.spine.StructuralIndexEventListener.class,          e -> {} ); // no subsystem snapshot
        s.put( com.wikantik.attestation.PageBodyStateService.class,                      e -> {} ); // no subsystem snapshot
        s.put( com.wikantik.attestation.AttestationStore.class,                          e -> {} ); // no subsystem snapshot
        // Knowledge (ContextRetrievalService intentionally excluded — see the map's Javadoc)
        final Consumer< EngineSubsystems > rebuildKnowledge =
            e -> { if ( e.knowledgeSubsystem != null ) e.knowledgeSubsystem = com.wikantik.knowledge.subsystem.KnowledgeSubsystemBridge.rebuildFromManagers( e.engine ); };
        s.put( com.wikantik.knowledge.chunking.ContentChunkRepository.class,                   rebuildKnowledge );
        s.put( com.wikantik.knowledge.chunking.ChunkProjector.class,                           rebuildKnowledge );
        s.put( com.wikantik.knowledge.FrontmatterDefaultsFilter.class,                         rebuildKnowledge );
        s.put( com.wikantik.api.agent.ForAgentProjectionService.class,                         rebuildKnowledge );
        s.put( com.wikantik.api.eval.RetrievalQualityRunner.class,                             rebuildKnowledge );
        SNAPSHOT_REBUILDERS = s;
    }

    private final WikiEngine engine;

    /** Knowledge subsystem services produced by {@code KnowledgeSubsystemFactory}.
     *  Volatile: written once during init (unsynchronized path in initialize())
     *  and read from the synchronized patchContextRetrievalService method. */
    private volatile KnowledgeSubsystem.Services knowledgeSubsystem;

    /** Core subsystem services: typed properties, event bus, metrics registry, leaf managers. */
    private CoreSubsystem.Services coreSubsystem;

    /** Persistence subsystem services: the DataSource and every JDBC repository / DAO. {@code null}
     *  when the engine boots without a configured datasource (unit-test paths). */
    private PersistenceSubsystem.Services persistenceSubsystem;

    /** Auth subsystem services: the four core auth managers, the web-container authorizer, the API-key service. */
    private AuthSubsystem.Services authSubsystem;

    /** Page subsystem services: PageManager / AttachmentManager / PageRenamer / PageSaveHelper / PageProvider. */
    private PageSubsystem.Services pageSubsystem;

    /** Rendering subsystem services: RenderingManager / PluginManager / FilterManager / DifferenceManager. */
    private RenderingSubsystem.Services renderingSubsystem;

    /** Search subsystem services: SearchManager / SearchProvider / hybrid retrieval / embedding pipeline. */
    private SearchSubsystem.Services searchSubsystem;

    /** Page Graph subsystem services: StructuralIndexService / PageGraphService / ReferenceManager / rebuild. */
    private PageGraphSubsystem.Services pageGraphSubsystem;

    EngineSubsystems( final WikiEngine engine ) {
        this.engine = engine;
    }

    /**
     * The registry for {@code engine}'s services, among the beans of the application {@code context} belongs to, if any.
     * It already holds the engine itself, as the bean {@code wikiEngine} unless the application defines that one, and the
     * engine's {@link com.wikantik.auth.identity.PublicIdentityHolder}, which must exist before any thread can ask for the
     * {@code PublicIdentity}: the auth snapshot is built late in {@code initialize}, but callers such as the Lucene
     * indexer's background thread may ask earlier. Only {@code AuthSubsystemFactory} reads the holder; it is not a manager
     * and has no {@code getManager} accessor.
     */
    static EngineServiceRegistry newServiceRegistry( final WikiEngine engine, final ServletContext context ) {
        final EngineServiceRegistry registry = EngineServiceRegistry.in( context );
        registry.offer( "wikiEngine", engine );
        registry.put( com.wikantik.auth.identity.PublicIdentityHolder.class, new com.wikantik.auth.identity.PublicIdentityHolder() );
        return registry;
    }

    /**
     * The set of manager types the engine knows about — used only to distinguish "known type, not yet populated"
     * (debug, expected during boot) from "genuinely unknown type" (warn): every SNAPSHOT_REBUILDERS key, plus
     * ContextRetrievalService, SystemPageRegistry, and RecentArticlesManager (excluded from SNAPSHOT_REBUILDERS by
     * design; see the map's Javadoc and the Core fallthrough in {@link #lookup}).
     */
    private static boolean isKnownManagerType( final Class< ? > t ) {
        return SNAPSHOT_REBUILDERS.containsKey( t )
            || t == com.wikantik.api.knowledge.ContextRetrievalService.class
            || t == SystemPageRegistry.class
            || t == RecentArticlesManager.class;
    }

    /**
     * The {@code getManager} lookup: the registry first, then the Core snapshot's two leaf managers, else null with a
     * debug line for a known type that is not registered yet and a warning for an unknown one.
     */
    @SuppressWarnings( "unchecked" )
    < T > T lookup( final EngineServiceRegistry registry, final Class< T > manager ) {
        // 1. Service registry — O(1) exact-class lookup for all known types.
        //    Returns non-null when the type has been registered by setManager or created at start-up.
        final T fromRegistry = registry.get( manager );
        if ( fromRegistry != null ) return fromRegistry;

        // 2. Fall through to typed subsystem services. SystemPageRegistry and
        //    RecentArticlesManager are not in the registered-service set;
        //    this bridge keeps getManager(X.class) returning them transparently.
        //    New code should reach the typed accessor directly: getCoreSubsystem().xxx().
        if ( coreSubsystem != null ) {
            if ( manager.isInstance( coreSubsystem.systemPageRegistry() ) ) {
                return ( T ) coreSubsystem.systemPageRegistry();
            }
            if ( manager.isInstance( coreSubsystem.recentArticlesManager() ) ) {
                return ( T ) coreSubsystem.recentArticlesManager();
            }
        }

        // Differentiate "known class, not yet registered (boot-ordering between
        // cross-manager getManager calls)" vs "genuinely unknown class". The former is
        // expected during init — managers reach for siblings before all of them
        // have been created — and produced 9000+ WARN lines on every boot. Only
        // warn when the class isn't a known manager type at all.
        if ( ! isKnownManagerType( manager ) ) {
            LOG.warn( "getManager({}) returned null — class is not a known registered service type", manager.getName() );
        } else {
            LOG.debug( "getManager({}) returned null — service not yet registered (called before its initComponent)", manager.getName() );
        }
        return null;
    }

    /**
     * Runs after {@code setManager} stored {@code clazz}: when a subsystem-owned manager is hot-swapped POST-BOOT
     * (e.g. by a unit test installing a mock), rebuilds the typed snapshot so callers reaching the subsystem directly
     * see the new value without a full re-init. During boot the snapshot is null and stays null: the partial registry
     * would produce a snapshot with null fields that then poisons the managers created after it (RenderingManager
     * reads filterManager through the bridge; a stale cached snapshot would keep it null forever). The boot path
     * builds each snapshot at the correct moment via its factory.
     */
    void afterManagerSwap( final Class< ? > clazz ) {
        final Consumer< EngineSubsystems > rebuilder = SNAPSHOT_REBUILDERS.get( clazz );
        if ( rebuilder != null ) rebuilder.accept( this );
    }

    /**
     *  Builds the Core, Auth, Page and Rendering subsystem service records in dependency order, after their leaf
     *  managers are constructed and BEFORE the datasource subsystems. Persistence is still null at this point — it is
     *  built by the datasource boot — and these factories tolerate that.
     */
    void buildCoreAuthPageRendering( final Properties props, final ServletContext servletContext,
            final SystemPageRegistry systemPageRegistry, final RecentArticlesManager recentArticlesManager ) {
        // Build the Core subsystem after its leaf managers are constructed.
        // Knowledge (built next, by the datasource boot) consumes Core via WikiSubsystems.
        this.coreSubsystem = com.wikantik.core.subsystem.CoreSubsystemFactory.create(
            new CoreSubsystem.Deps(
                props,
                servletContext,
                com.wikantik.api.observability.MeterRegistryHolder.get(),
                systemPageRegistry,
                recentArticlesManager,
                engine ) );

        // Build the Auth subsystem after the four auth managers are registered.
        // Persistence is null here (built by the datasource boot); the factory tolerates it.
        this.authSubsystem = com.wikantik.auth.subsystem.AuthSubsystemFactory.create(
            new AuthSubsystem.Deps(
                coreSubsystem, persistenceSubsystem, servletContext, engine ) );

        // Build the Page subsystem BEFORE the datasource boot, whose wiring helpers
        // consume its page manager and renamer.
        this.pageSubsystem = com.wikantik.page.subsystem.PageSubsystemFactory.create(
            new PageSubsystem.Deps(
                coreSubsystem, persistenceSubsystem, authSubsystem, engine ) );

        // Build the Rendering subsystem after Page (Rendering depends on Page for the
        // page-save filter-chain seam) and BEFORE the datasource boot.
        this.renderingSubsystem = com.wikantik.render.subsystem.RenderingSubsystemFactory.create(
            new RenderingSubsystem.Deps(
                coreSubsystem, authSubsystem, pageSubsystem, engine ) );
    }

    /** Builds the Search subsystem AFTER Knowledge, whose persistence bundle it reads. */
    void buildSearch() {
        this.searchSubsystem = com.wikantik.search.subsystem.SearchSubsystemFactory.create(
            new SearchSubsystem.Deps(
                persistenceSubsystem != null ? persistenceSubsystem.dataSource() : null,
                coreSubsystem, persistenceSubsystem, pageSubsystem, knowledgeSubsystem, engine ) );
    }

    /**
     *  Wraps the already-registered Page Graph services (StructuralIndexService, PageGraphService, ReferenceManager,
     *  ContentIndexRebuildService) into the typed Services record.
     */
    void buildPageGraph() {
        this.pageGraphSubsystem = com.wikantik.pagegraph.subsystem.PageGraphSubsystemFactory.create(
            new PageGraphSubsystem.Deps(
                coreSubsystem, persistenceSubsystem, pageSubsystem, engine ) );
    }

    /**
     *  Registers the typed subsystem bundle as a bean and stashes it on the ServletContext, if there is one, so servlets
     *  can reach the services without going through getManager(Class). Skipped when the Knowledge subsystem
     *  didn't initialise (no datasource — e.g. unit-test engines built via TestEngine.setManager); RestServletBase
     *  then falls back to a synthetic bundle reading the legacy manager registry.
     */
    void publishBundle( final ServletContext servletContext ) {
        if ( coreSubsystem != null && knowledgeSubsystem != null ) {
            final WikiSubsystems subsystems = new WikiSubsystems(
                coreSubsystem, persistenceSubsystem, authSubsystem, pageSubsystem,
                renderingSubsystem, searchSubsystem, knowledgeSubsystem, pageGraphSubsystem );
            engine.serviceRegistry().put( WikiSubsystems.class, subsystems );
            if ( servletContext != null ) {
                servletContext.setAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE, subsystems );
            }
        }
    }

    /**
     * The persistence-subsystem's {@link com.wikantik.pagegraph.spine.PageCanonicalIdsDao}, or {@code null} before the
     * persistence subsystem is built.
     */
    com.wikantik.pagegraph.spine.PageCanonicalIdsDao pageCanonicalIds() {
        return persistenceSubsystem != null ? persistenceSubsystem.pageCanonicalIds() : null;
    }

    KnowledgeSubsystem.Services knowledge() {
        return knowledgeSubsystem;
    }

    void knowledge( final KnowledgeSubsystem.Services services ) {
        this.knowledgeSubsystem = services;
    }

    CoreSubsystem.Services core() {
        return coreSubsystem;
    }

    PersistenceSubsystem.Services persistence() {
        return persistenceSubsystem;
    }

    void persistence( final PersistenceSubsystem.Services services ) {
        this.persistenceSubsystem = services;
    }

    AuthSubsystem.Services auth() {
        return authSubsystem;
    }

    PageSubsystem.Services page() {
        return pageSubsystem;
    }

    RenderingSubsystem.Services rendering() {
        return renderingSubsystem;
    }

    SearchSubsystem.Services search() {
        return searchSubsystem;
    }

    PageGraphSubsystem.Services pageGraph() {
        return pageGraphSubsystem;
    }
}
