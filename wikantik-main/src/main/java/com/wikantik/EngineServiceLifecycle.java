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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The engine's background services and their shutdown: the ordered shutdown sequence that closes every registered
 * background service, and the co-editing step of a planned handover.
 *
 * <p>Extracted from {@link WikiEngine}. Stateless apart from the engine — it reads and writes the engine's service
 * registry — so a test can build one over any engine. Invariant: shutdown keeps the HA write guard installed until its very last step and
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
            final com.wikantik.search.subsystem.SearchSubsystem.Services search = engine.getSearchSubsystem();
            if ( search != null && search.pageSimilarity() != null ) {
                search.pageSimilarity().close();   // stops its background refresh thread
            }
            closeQuietly( com.wikantik.search.hybrid.QueryEmbedder.class );
            closeQuietly( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class );
            // After everything that writes to or reloads it (the embedding listener, the bootstrap indexer; the HA
            // catch-up was stopped first): unmaps the HNSW index and removes its work-dir files. A reload still
            // running is abandoned, and close() waits a bounded time for it.
            if ( engine.getChunkVectorIndex() instanceof com.wikantik.search.hybrid.LuceneHnswChunkVectorIndex hnsw ) {
                hnsw.close();
            }
            closeQuietly( com.wikantik.insights.runtime.InsightsBackground.class );
            closeQuietly( com.wikantik.featured.FeaturedEngagementScheduler.class );
            com.wikantik.auth.user.AbstractUserDatabase.shutdownBackgroundWork();   // the password re-verify thread
            engine.drainAuditQueue();
            WikiEventManager.unregisterListenersFor( engine );
        } finally {
            if ( ha != null ) {
                ha.restore();
            }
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
