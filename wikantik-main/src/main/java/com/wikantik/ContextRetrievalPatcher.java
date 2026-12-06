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
import com.wikantik.page.subsystem.PageSubsystem;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The post-boot seam that installs the retrieval trio ({@code ContextRetrievalService} plus the bundle and briefing
 * assemblers derived from it) into the live Knowledge subsystem, and starts the scheduled retrieval-quality eval.
 *
 * <p>Extracted from {@link WikiEngine}, whose {@code synchronized patchContextRetrievalService} delegates here; the
 * engine's monitor is what makes this the sole writer. Invariants: set-once — a duplicate call is refused before any
 * assembler is built and never starts a second {@code BundleEvalScheduler}; a no-op without a Knowledge subsystem or
 * a servlet context. Logs under the {@code WikiEngine} logger.</p>
 */
final class ContextRetrievalPatcher {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    private final WikiEngine engine;
    private final EngineSubsystems subsystems;
    private final EngineSettings settings;

    ContextRetrievalPatcher( final WikiEngine engine, final EngineSubsystems subsystems, final EngineSettings settings ) {
        this.engine = engine;
        this.subsystems = subsystems;
        this.settings = settings;
    }

    /**
     * Installs the retrieval trio for {@code svc}; see {@link WikiEngine#patchContextRetrievalService}. Callers hold
     * the engine's monitor.
     */
    void patch( final com.wikantik.api.knowledge.ContextRetrievalService svc ) {
        if ( subsystems.knowledge() == null || settings.servletContext() == null ) return;
        // Duplicate-call guard: the engine method is synchronized (sole writer), so checking the
        // holder up front lets us skip building the assemblers — BundleServiceWiring can
        // allocate an HttpClient that would otherwise be orphaned when the CAS refuses.
        if ( subsystems.knowledge().retrieval().get() != null ) {
            LOG.warn( "patchContextRetrievalService called more than once; keeping the originally installed retrieval services" );
            return;
        }
        final java.util.Properties properties = settings.properties();
        // slug -> Confidence lookup for the 'metadata-boost' rerank stage: resolve slug -> canonical_id
        // via the persistence subsystem's dao, then canonical_id -> Verification.confidence() via the
        // structural index. Null (stage skipped) when the page-graph subsystem isn't wired.
        final com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services pg = subsystems.pageGraph();
        final com.wikantik.api.pagegraph.StructuralIndexService structuralIndex =
            pg != null ? pg.structuralIndexService() : null;
        final java.util.function.Function< String, com.wikantik.api.pagegraph.Confidence > confidenceOf =
            structuralIndex == null ? null : slug -> {
                final com.wikantik.pagegraph.spine.PageCanonicalIdsDao dao = engine.pageCanonicalIdsDao();
                if ( dao == null ) return com.wikantik.api.pagegraph.Confidence.PROVISIONAL;
                return dao.findBySlug( slug )
                    .map( com.wikantik.pagegraph.spine.PageCanonicalIdsDao.Row::canonicalId )
                    .flatMap( structuralIndex::verificationOf )
                    .map( com.wikantik.api.pagegraph.Verification::confidence )
                    .orElse( com.wikantik.api.pagegraph.Confidence.PROVISIONAL );
            };
        // Build the bundle service once and reuse it: the briefing assembler layers
        // on top of it (prompt-driven widening), so both derive from the same instance.
        final com.wikantik.api.bundle.BundleAssemblyService bundleSvc =
            com.wikantik.knowledge.bundle.BundleServiceWiring.build(
                svc,
                engine.bundleSectionSources(),
                engine.pageCanonicalIdsDao(),
                pagesOrNull(),
                properties,
                confidenceOf,
                structuralIndex,
                () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) );

        final com.wikantik.api.pagegraph.StructuralIndexService briefingIndex = structuralIndexOrNull();
        final PageSubsystem.Services pageSubsystem = subsystems.page();
        final com.wikantik.api.briefing.BriefingAssemblyService briefingSvc =
            com.wikantik.knowledge.briefing.BriefingServiceWiring.build(
                bundleSvc,
                briefingIndex,
                // From the page subsystem snapshot, not getManager(): a new getManager caller here would
                // violate the frozen R-2 ArchUnit rule. The snapshot is rebuilt when ReferenceManager registers.
                pageSubsystem != null ? pageSubsystem.referenceManager() : null,
                pageSubsystem != null ? pageSubsystem.pages() : null,
                properties,
                () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) );

        // Set-once install: the trio lands atomically in the live Services record (and the
        // WikiSubsystems stash, which holds the same instance — no rebuild, no re-stash).
        if ( !subsystems.knowledge().installRetrieval(
                new com.wikantik.knowledge.subsystem.KnowledgeSubsystem.RetrievalServices(
                    svc, bundleSvc, briefingSvc ) ) ) {
            LOG.warn( "patchContextRetrievalService called more than once; keeping the originally installed retrieval services" );
            return;
        }

        startBundleEvalScheduler( bundleSvc, properties );
    }

    /** The page manager from the page subsystem snapshot, or null before it is built. */
    private com.wikantik.api.managers.PageManager pagesOrNull() {
        final PageSubsystem.Services pageSubsystem = subsystems.page();
        return pageSubsystem != null ? pageSubsystem.pages() : null;
    }

    /**
     * Scheduled retrieval-quality eval (disabled unless wikantik.bundle.eval.interval.hours > 0).
     * Same JNDI datasource lookup as the datasource boot and the audit wiring — fail-soft to
     * null (the scheduler is still built, just persists nowhere until a run tries to write).
     * Built only after a successful FIRST install, so a duplicate call cannot leak a scheduler.
     */
    private void startBundleEvalScheduler( final com.wikantik.api.bundle.BundleAssemblyService bundleSvc,
            final java.util.Properties properties ) {
        javax.sql.DataSource evalDs = null;
        try {
            final String datasource = AbstractJDBCDatabase.datasourceName( properties );
            evalDs = com.wikantik.auth.JndiDataSources.lookupOrThrowNaming( datasource );
        } catch ( final javax.naming.NamingException e ) {
            LOG.warn( "bundle-eval scheduler: no JNDI DataSource ({}); eval persistence disabled", e.getMessage() );
        }
        final com.wikantik.knowledge.eval.BundleEvalScheduler bundleEvalScheduler =
            com.wikantik.knowledge.eval.BundleEvalWiring.build( bundleSvc, evalDs, properties );
        if ( bundleEvalScheduler != null ) {
            bundleEvalScheduler.start();
        }
    }

    /**
     * Resolves the {@link com.wikantik.api.pagegraph.StructuralIndexService} for the
     * briefing wiring via the Page Graph subsystem bridge, degrading to {@code null}
     * if the bridge is unavailable (the briefing then skips cluster expansion rather
     * than failing). Never throws.
     */
    private com.wikantik.api.pagegraph.StructuralIndexService structuralIndexOrNull() {
        try {
            return com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge
                .fromLegacyEngine( engine ).structuralIndexService();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Structural index unavailable for briefing wiring: {}", e.getMessage() );
            return null;
        }
    }
}
