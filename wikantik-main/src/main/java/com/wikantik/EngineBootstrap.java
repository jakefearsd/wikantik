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

import com.wikantik.api.Release;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.acl.AclManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.cache.CachingManager;
import com.wikantik.content.PageRenamer;
import com.wikantik.content.RecentArticlesManager;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.event.WikiEngineEvent;
import com.wikantik.filters.FilterManager;
import com.wikantik.i18n.InternationalizationManager;
import com.wikantik.plugin.PluginManager;
import com.wikantik.render.RenderingManager;
import com.wikantik.search.SearchManager;
import com.wikantik.ui.CommandResolver;
import com.wikantik.ui.progress.ProgressManager;
import com.wikantik.url.URLConstructor;
import com.wikantik.util.ClassUtil;
import com.wikantik.util.TextUtil;
import com.wikantik.variables.VariableManager;
import jakarta.servlet.ServletContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;

/**
 * The startup phases of {@link WikiEngine#initialize}: the banner and container check, the HA runtime install and its
 * release on a failed start, the class-mapped managers in dependency order, the frontmatter cache and core page
 * filters, the warm-standby catch-up, and the final order-sensitive "started" sequence.
 *
 * <p>Extracted from {@code WikiEngine}, which keeps the phase order in {@code initialize} and every
 * {@code getManager} lookup (DecompositionArchTest freezes that method's caller set), passing the looked-up
 * collaborators in. Invariants: the HA runtime this object installs is released if and only if the start fails; and
 * {@link #completeStartup} fires {@code INITIALIZED} before the HA watcher starts, because a promotion presumes the
 * listeners have run. Logs under the {@code WikiEngine} logger.</p>
 */
final class EngineBootstrap {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    private final WikiEngine engine;
    private final EngineSettings settings;
    private final EngineSubsystems subsystems;
    private final EngineServiceLifecycle lifecycle;
    private final ComponentInstaller components;

    /** The HA runtime this engine created and installed; closed or restored only by this engine. */
    private volatile com.wikantik.ha.HaRuntime haRuntime;

    EngineBootstrap( final WikiEngine engine, final EngineSettings settings, final EngineSubsystems subsystems,
            final EngineServiceLifecycle lifecycle ) {
        this.engine = engine;
        this.settings = settings;
        this.subsystems = subsystems;
        this.lifecycle = lifecycle;
        this.components = new ComponentInstaller( engine );
    }

    /**
     * Resolves the configured JNDI DataSource — the single lookup path shared by the HA runtime, the datasource boot,
     * the audit wiring and the standby catch-up.
     */
    static javax.sql.DataSource resolveConfiguredDataSource( final String datasource )
            throws javax.naming.NamingException {
        return com.wikantik.auth.JndiDataSources.lookupOrThrowNaming( datasource );
    }

    /**
     * The phases of {@code initialize} that run before the managers: records the start time and properties, logs the
     * banner and checks the container, fires {@code INITIALIZING}, configures the working directory and core
     * properties, and installs the HA runtime (invalid HA settings refuse the start).
     */
    void beginStartup( final Properties props ) throws WikiException {
        settings.begin( props );

        logStartupBannerAndValidateContainer();

        engine.fireEvent( WikiEngineEvent.INITIALIZING ); // begin initialization

        LOG.debug( "Configuring WikiEngine..." );

        settings.configure( props );

        installHaRuntime( props );
    }

    /**
     *  Logs the startup banner and enforces the minimum Servlet container
     *  version (3.1). Throws {@link InternalWikiException} on an older container.
     */
    private void logStartupBannerAndValidateContainer() {
        LOG.info( "*******************************************" );
        LOG.info( "{} {} starting. Whee!", Release.APPNAME, Release.getVersionString() );
        LOG.debug( "Java version: {}", System.getProperty( "java.runtime.version" ) );
        LOG.debug( "Java vendor: {}", System.getProperty( "java.vm.vendor" ) );
        LOG.debug( "OS: {} {} {}", System.getProperty( "os.name" ), System.getProperty( "os.version" ), System.getProperty( "os.arch" ) );
        LOG.debug( "Default server locale: {}", Locale.getDefault() );
        LOG.debug( "Default server timezone: {}", TimeZone.getDefault().getDisplayName( true, TimeZone.LONG ) );

        final ServletContext servletContext = settings.servletContext();
        if( servletContext != null ) {
            LOG.info( "Servlet container: {}", servletContext.getServerInfo() );
            if( servletContext.getMajorVersion() < 3 || ( servletContext.getMajorVersion() == 3 && servletContext.getMinorVersion() < 1 ) ) {
                throw new InternalWikiException( "JSPWiki requires a container which supports at least version 3.1 of Servlet specification" );
            }
        }
    }

    /** Creates and installs the HA runtime; invalid HA settings refuse the start. */
    private void installHaRuntime( final Properties props ) throws WikiException {
        try {
            final var runtime = com.wikantik.ha.HaRuntime.create( props,
                    () -> resolveConfiguredDataSource( AbstractJDBCDatabase.datasourceName( props ) ) );
            com.wikantik.ha.HaRuntime.install( runtime );
            haRuntime = runtime;
        } catch ( final IllegalArgumentException e ) {
            throw new WikiException( "Invalid high-availability configuration: " + e.getMessage(), e );
        }
    }

    /**
     *  Initializes every manager, on the calling thread, in dependency order. Any exception aborts
     *  startup — see {@link #managerStartFailure}, whose specific diagnostics
     *  rely on the checked exceptions declared here.
     *
     *  Initialization order matters due to dependencies between managers:
     *  - Phase 1: Core infrastructure (CommandResolver, URLConstructor, CachingManager)
     *  - Phase 2: Storage providers (PageManager, AttachmentManager) - depend on CachingManager
     *  - Phase 3: Utility and security managers; the security managers (Auth*, UserManager, GroupManager)
     *    need the JNDI context, and UserManager eagerly initializes its UserDatabase
     *  - Phase 4: Dependent managers (Progress, Acl, InternationalizationManager, FilterManager, PageRenamer)
     *  - Phase 5: RenderingManager (depends on FilterManager events)
     *  - Phases 6 and 7: SystemPageRegistry and RecentArticlesManager
     *  - Phase 8: ReferenceManager, which scans every page and attachment synchronously, so start-up
     *    does not finish until the scan has; a provider that cannot list pages is only logged
     *    (see {@link #initReferenceManager})
     */
    void initManagers( final Properties props ) throws Exception {
        final String aclClassName = settings.properties().getProperty( Engine.PROP_ACL_MANAGER_IMPL, ClassUtil.getMappedClass( AclManager.class.getName() ).getName() );
        final String urlConstructorClassName = TextUtil.getStringProperty( props, Engine.PROP_URLCONSTRUCTOR, "DefaultURLConstructor" );
        final Class< URLConstructor > urlclass = ClassUtil.findClass( "com.wikantik.url", urlConstructorClassName );

        // Phase 1: Core infrastructure
        components.initComponent( CommandResolver.class, engine, props );
        components.initComponent( urlclass.getName(), URLConstructor.class );
        components.initComponent( CachingManager.class, engine, props );

        // Phase 2: Storage providers
        components.initComponent( PageManager.class, engine, props );
        components.initComponent( AttachmentManager.class, engine, props );

        // Phase 3: Utility managers and security managers (all on main thread)
        components.initComponent( PluginManager.class, engine, props );
        components.initComponent( DifferenceManager.class, engine, props );
        components.initComponent( VariableManager.class, props );
        components.initComponent( SearchManager.class, engine, props );
        components.initComponent( AuthenticationManager.class );
        components.initComponent( AuthorizationManager.class );
        components.initComponent( UserManager.class );
        components.initComponent( GroupManager.class );

        // Phase 4: Managers that depend on earlier phases
        components.initComponent( ProgressManager.class, engine );
        components.initComponent( aclClassName, AclManager.class );
        components.initComponent( InternationalizationManager.class, engine );
        components.initComponent( FilterManager.class, engine, props );
        components.initComponent( PageRenamer.class, engine, props );

        // Phase 5: RenderingManager depends on FilterManager events.
        components.initComponent( RenderingManager.class );

        // Phase 6: SystemPageRegistry discovers template/system pages from classpath.
        components.initComponent( SystemPageRegistry.class );

        // Phase 7: RecentArticlesManager for article listing APIs and plugins.
        components.initComponent( RecentArticlesManager.class );

        // Phase 8: ReferenceManager scans all pages for cross-references.
        engine.initReferenceManager();
    }

    /**
     *  Builds the reference manager, when none is registered yet, and scans all existing pages and attachments for
     *  internal links. The managers are the engine's current registrations, looked up by the caller.
     *  A {@link ProviderException} while listing the pages is logged at FATAL and does not stop start-up;
     *  the reference manager is then unregistered or registered without having scanned the pages.
     *
     *  @throws WikiException If the reference manager initialization fails.
     */
    void initReferenceManager( final ReferenceManager existing, final PageManager pageManager,
            final AttachmentManager attachmentManager ) throws WikiException {
        try {
            // Build a new manager with default key lists.
            if( existing == null ) {
                final var pages = new ArrayList< Page >();
                pages.addAll( pageManager.getAllPages() );
                pages.addAll( attachmentManager.getAllAttachments() );
                final String refMgrClassName = settings.properties().getProperty( Engine.PROP_REF_MANAGER_IMPL, ClassUtil.getMappedClass( ReferenceManager.class.getName() ).getName() );

                components.initComponent( refMgrClassName, ReferenceManager.class, engine );

                engine.serviceRegistry().get( ReferenceManager.class ).initialize( pages );
            }

        } catch( final ProviderException e ) {
            LOG.fatal( "PageProvider is unable to list pages: ", e );
        } catch( final Exception e ) {
            throw new WikiException( "Could not instantiate ReferenceManager: " + e.getMessage(), e );
        }
    }

    /**
     * Translates a failure of the manager and subsystem phases into the exception {@code initialize} throws, logging
     * the per-type diagnostic first.
     *
     * @param e what the phases threw
     * @return the exception to throw
     */
    WikiException managerStartFailure( final Exception e ) {
        if ( e instanceof RuntimeException ) {
            // RuntimeExceptions may occur here, even if they shouldn't.
            LOG.fatal( "Failed to start managers.", e );
            return new WikiException( "Failed to start managers: " + e.getMessage(), e );
        }
        if ( e instanceof ClassNotFoundException ) {
            LOG.fatal( "JSPWiki could not start, URLConstructor was not found: {}", e.getMessage(), e );
            return new WikiException( e.getMessage(), e );
        }
        if ( e instanceof InstantiationException ) {
            LOG.fatal( "JSPWiki could not start, URLConstructor could not be instantiated: {}", e.getMessage(), e );
            return new WikiException( e.getMessage(), e );
        }
        if ( e instanceof IllegalAccessException ) {
            LOG.fatal( "JSPWiki could not start, URLConstructor cannot be accessed: {}", e.getMessage(), e );
            return new WikiException( e.getMessage(), e );
        }
        // Final catch-all for everything
        LOG.fatal( "JSPWiki could not start, due to an unknown exception when starting.", e );
        return new WikiException( "Failed to start. Caused by: " + e.getMessage() + "; please check log files for better information.", e );
    }

    /**
     *  Builds the frontmatter metadata cache used by the search response path —
     *  keyed on (pageName, lastModified) so a page edit naturally invalidates the
     *  entry — and publishes its Caffeine size/hits/misses/evictions metrics. The
     *  metric registration is colocated with construction so wireHybridRetrieval
     *  doesn't need an extra getManager call (blocked by the decomposition ArchUnit rule).
     */
    void initFrontmatterMetadataCache( final PageManager pageManager ) {
        final com.wikantik.search.FrontmatterMetadataCache fmCacheInstance =
            new com.wikantik.search.FrontmatterMetadataCache( pageManager,
                com.wikantik.search.FrontmatterMetadataCache.DEFAULT_MAX_ENTRIES,
                () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) );
        engine.setManager( com.wikantik.search.FrontmatterMetadataCache.class, fmCacheInstance );
        try {
            final io.micrometer.core.instrument.MeterRegistry meterReg =
                com.wikantik.api.observability.MeterRegistryHolder.get();
            if ( meterReg != null ) {
                com.wikantik.observability.CaffeineCacheMetricsBridge
                    .register( meterReg, "frontmatter_metadata", fmCacheInstance.cache() );
                // likely-wiki syntax heuristic cache: keyed on content hash so the
                // 6-regex scan over the page body runs once per distinct body, not
                // on every /api/pages/{name} GET. Static cache lives in the converter.
                com.wikantik.observability.CaffeineCacheMetricsBridge
                    .register( meterReg, "likely_wiki_syntax",
                        com.wikantik.content.WikiToMarkdownConverter.likelyWikiCache() );
            }
        } catch ( final Throwable t ) {
            LOG.warn( "FrontmatterMetadataCache metric registration failed: {}", t.getMessage(), t );
        }
    }

    /**
     *  Hooks the Reference and Search managers into the page-filter chain so they
     *  react to page saves.
     */
    void wireCorePageFilters( final FilterManager filterManager,
            final ReferenceManager referenceManager, final SearchManager searchManager ) {
        filterManager.addPageFilter( referenceManager, com.wikantik.filters.SaveFilterPriority.REFERENCES );
        filterManager.addPageFilter( searchManager, com.wikantik.filters.SaveFilterPriority.SEARCH_INDEX );
        // No access-rule shape filter here: the refusal of a save that would lock a page (#104) runs in
        // DefaultPageLifecycle.saveText on the text the whole filter chain produced, which no filter priority guarantees.
    }

    /** Registers the extra class mappings ({@code ClassUtil.getExtraClassMappings()}). */
    void initExtraComponents( final Map< String, String > extraComponents ) {
        components.initExtraComponents( extraComponents );
    }

    /** Whether the HA runtime runs in lease mode (warm standby). */
    boolean leaseMode() {
        return haRuntime.leaseMode();
    }

    /**
     * Gives a warm standby its catch-up, so it follows the active container's writes and promotion is quick. Built
     * from the typed subsystems plus the three services only the registry holds (looked up by the caller), seeded
     * with the page listing taken as the provider started.
     */
    void installStandbyCatchUp( final Properties props,
            final com.wikantik.ontology.runtime.OntologyRuntime ontology,
            final com.wikantik.derived.ConnectorConfigService connectors,
            final com.wikantik.search.hybrid.LuceneBm25ChunkIndex bm25Index ) {
        haRuntime.setCatchUp( newStandbyCatchUp( props, ontology, connectors, bm25Index ) );
    }

    private com.wikantik.ha.StandbyCatchUp newStandbyCatchUp( final Properties props,
            final com.wikantik.ontology.runtime.OntologyRuntime ontology,
            final com.wikantik.derived.ConnectorConfigService connectors,
            final com.wikantik.search.hybrid.LuceneBm25ChunkIndex bm25Index ) {
        final var pages = subsystems.page();
        final var pageGraph = subsystems.pageGraph();
        final var auth = subsystems.auth();
        final var search = subsystems.search();
        final String workDir = settings.workDir();
        return com.wikantik.ha.StandbyCatchUp.of(
            new com.wikantik.ha.StandbyCatchUp.Sources( pages == null ? null : pages.pages(),
                pageGraph == null ? null : pageGraph.structuralIndexService(),
                pageGraph == null ? null : pageGraph.pageGraphService(), ontology,
                auth == null ? null : auth.authorization(), auth == null ? null : auth.groups(), connectors,
                engine.getChunkVectorIndex(), bm25Index, standbyCatchUpDataSource( props ),
                search == null ? null : search.searchManager() ),
            workDir == null ? null : java.nio.file.Path.of( workDir ) );
    }

    /** The DataSource the standby catch-up reads the chunk tables from; null (with a WARN) when it cannot be found. */
    private javax.sql.DataSource standbyCatchUpDataSource( final Properties props ) {
        try {
            return resolveConfiguredDataSource( AbstractJDBCDatabase.datasourceName( props ) );
        } catch ( final javax.naming.NamingException e ) {
            LOG.warn( "Standby catch-up: no JNDI DataSource resolved ({}); the chunk indexes are not kept current.",
                    e.getMessage() );
            return null;
        }
    }

    /**
     *  Final phase of {@code initialize}, order-sensitive: installs the drain (needs the HA runtime
     *  and the audit subsystem from earlier phases), then fires {@code INITIALIZED} so listeners see a fully
     *  wired engine, and only then starts the HA watcher, because the watcher may promote this node and promotion
     *  presumes listeners have run.
     */
    void completeStartup() {
        // The planned handover behind /api/health/drain and /admin/ha/step-down; single mode answers SINGLE_MODE.
        haRuntime.setDrain( com.wikantik.ha.Drain.forRuntime( haRuntime, lifecycle::closeCollabForHandover,
            engine::drainAuditQueue ) );

        engine.fireEvent( WikiEngineEvent.INITIALIZED ); // initialization complete
        // Exactly once: a second call would swap the promotion listener under the running ticker.
        haRuntime.startWatching( haRuntime.leaseMode() ? com.wikantik.ha.Promotion.forRuntime( haRuntime ) : null );

        LOG.info( "WikiEngine configured." );
    }

    /**
     * Gives the HA runtime and its guard back when the start did not complete, so a closed lease-mode guard cannot
     * leak into every later engine in this JVM.
     */
    void releaseIfNotStarted( final boolean started ) {
        if ( !started ) {
            haRuntime.close();
        }
    }

    /** The HA runtime this engine installed, or null before {@link #beginStartup} got that far. */
    com.wikantik.ha.HaRuntime haRuntime() {
        return haRuntime;
    }
}
