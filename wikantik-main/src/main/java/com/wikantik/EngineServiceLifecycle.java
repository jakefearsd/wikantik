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

import com.wikantik.cache.CachingManager;
import com.wikantik.event.WikiEngineEvent;
import com.wikantik.event.WikiEventManager;
import com.wikantik.filters.FilterManager;
import com.wikantik.work.WorkService;
import com.wikantik.work.runtime.WorkClaimSweeper;
import com.wikantik.work.runtime.WorkNotifyDispatcher;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.function.Function;

/**
 * The engine's background services and their shutdown: starting the work-management claim sweeper and notification
 * dispatcher, the ordered shutdown sequence that closes every registered background service, and the co-editing
 * step of a planned handover.
 *
 * <p>Extracted from {@link WikiEngine}. Stateless apart from the engine — it reads and writes the engine's service
 * registry — so a test can build one over any engine. Invariants: at most one sweeper and one dispatcher per engine
 * (a start closes the previous one first); shutdown keeps the HA write guard installed until its very last step and
 * runs every close to completion, logging rather than propagating a close failure. Logs under the {@code WikiEngine}
 * logger.</p>
 */
final class EngineServiceLifecycle {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    private final WikiEngine engine;

    EngineServiceLifecycle( final WikiEngine engine ) {
        this.engine = engine;
    }

    /**
     * The engine's shutdown sequence: fires {@code SHUTDOWN} to listeners and closes the background services in their
     * load-bearing order.
     *
     * @param ha the engine's HA runtime, or null when none was installed
     * @param cachingManager the registered caching manager
     * @param filterManager the registered filter manager
     */
    void shutdown( final com.wikantik.ha.HaRuntime ha, final CachingManager cachingManager,
            final FilterManager filterManager ) {
        // Stop the lease thread first; the role machine's guard stays installed until the very last step,
        // so a container that lost the lease cannot write while the rest of shutdown drains.
        if ( ha != null ) {
            ha.stopWatching();
        }
        try {
            engine.fireEvent( WikiEngineEvent.SHUTDOWN );
            // First, while the page cache still serves the page-sync drain: stops the ontology timer,
            // drains its sync workers, then closes the TDB2 dataset.
            closeQuietly( com.wikantik.ontology.runtime.OntologyRuntime.class );
            cachingManager.shutdown();
            filterManager.destroy();
            closeQuietly( com.wikantik.collab.adapter.CollabWiring.class );
            closeQuietly( com.wikantik.search.embedding.AsyncEmbeddingIndexListener.class );
            closeQuietly( com.wikantik.search.hybrid.QueryEmbedder.class );
            closeQuietly( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class );
            closeQuietly( WorkClaimSweeper.class );
            closeQuietly( WorkNotifyDispatcher.class );
            closeQuietly( com.wikantik.insights.runtime.InsightsBackground.class );
            closeQuietly( com.wikantik.featured.FeaturedEngagementScheduler.class );
            engine.drainAuditQueue();
            WikiEventManager.unregisterListenersFor( engine );
        } finally {
            if ( ha != null ) {
                ha.restore();
            }
        }
    }

    /**
     * Starts the background claim-expiry sweep when work management is wired. A start failure leaves work
     * management running without it (claims then never lapse), which is logged loudly, and never stops the wiki.
     */
    void startWorkClaimSweeper() {
        startWorkClaimSweeper( service -> WorkClaimSweeper.start( service,
            WorkClaimSweeper.intervalFor( service.claims().claimExpiry() ) ) );
    }

    /** As {@link #startWorkClaimSweeper()}, starting the sweeper through {@code starter} (tests). */
    void startWorkClaimSweeper( final Function< WorkService, WorkClaimSweeper > starter ) {
        final WorkService service = engine.workService();
        closeQuietly( WorkClaimSweeper.class );   // never two sweepers per engine
        if ( service == null ) {
            return;
        }
        // Registered before the start, and read at scrape time: 0 when the sweeper never started or has stopped,
        // so either outage is visible on /metrics.
        final io.micrometer.core.instrument.MeterRegistry meters =
            com.wikantik.api.observability.MeterRegistryHolder.get();
        if ( meters != null ) {
            io.micrometer.core.instrument.Gauge.builder( WorkClaimSweeper.ALIVE_GAUGE,
                    engine, e -> {
                        final WorkClaimSweeper s = e.serviceRegistry().get( WorkClaimSweeper.class );
                        return s != null && s.alive() ? 1d : 0d;
                    } )
                .description( "1 while the work claim-expiry sweeper runs, 0 when it never started or has stopped" )
                .register( meters );
        }
        try {
            engine.setManager( WorkClaimSweeper.class, starter.apply( service ) );
        } catch ( final RuntimeException e ) {
            LOG.error( "work claim sweeper failed to start; work management continues but claims will not expire: {}",
                e.getMessage(), e );
        }
    }

    /**
     * Starts the background notification dispatcher when work management is wired. A start failure leaves work
     * management running without it (no notifications are made), which is logged loudly, and never stops the wiki.
     */
    void startWorkNotifyDispatcher() {
        startWorkNotifyDispatcher( service -> WorkNotifyDispatcher.start( service,
            java.time.Clock.systemDefaultZone() ) );
    }

    /** As {@link #startWorkNotifyDispatcher()}, starting the dispatcher through {@code starter} (tests). */
    void startWorkNotifyDispatcher( final Function< WorkService, WorkNotifyDispatcher > starter ) {
        final WorkService service = engine.workService();
        closeQuietly( WorkNotifyDispatcher.class );   // never two dispatchers per engine
        if ( service == null ) {
            return;
        }
        final io.micrometer.core.instrument.MeterRegistry meters =
            com.wikantik.api.observability.MeterRegistryHolder.get();
        if ( meters != null ) {
            io.micrometer.core.instrument.Gauge.builder( WorkNotifyDispatcher.ALIVE_GAUGE,
                    engine, e -> {
                        final WorkNotifyDispatcher d = e.serviceRegistry().get( WorkNotifyDispatcher.class );
                        return d != null && d.alive() ? 1d : 0d;
                    } )
                .description( "1 while the work notification dispatcher runs, 0 when it never started or has stopped" )
                .register( meters );
        }
        try {
            engine.setManager( WorkNotifyDispatcher.class, starter.apply( service ) );
        } catch ( final RuntimeException e ) {
            LOG.error( "work notify dispatcher failed to start; work management continues but notifications will "
                + "not be made: {}", e.getMessage(), e );
        }
    }

    /**
     * Fires the event {@code event} builds to {@code engine}'s listeners; the event is only built when someone is
     * listening.
     */
    static void fireIfListening( final WikiEngine engine, final java.util.function.Supplier< ? extends com.wikantik.event.WikiEvent > event ) {
        if( WikiEventManager.isListening( engine ) ) {
            WikiEventManager.fireEvent( engine, event.get() );
        }
    }

    /** The handover's co-editing step: markers stored, parked pulls answered; nothing when co-editing is not wired. */
    void closeCollabForHandover() {
        com.wikantik.collab.adapter.CollabWiring.registryFor( engine )
            .ifPresent( com.wikantik.collab.CollabSessionRegistry::drainForHandover );
    }

    /**
     * Fetches a closeable service from the registry (if wired) and closes it, logging
     * rather than propagating any failure — shutdown must always run to completion.
     */
    private < T extends AutoCloseable > void closeQuietly( final Class< T > type ) {
        final T closeable = engine.serviceRegistry().get( type );
        if ( closeable != null ) {
            try {
                closeable.close();
            } catch( final Exception e ) {
                LOG.warn( "{} close failed during shutdown: {}", type.getSimpleName(), e.getMessage(), e );
            }
        }
    }
}
