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
package com.wikantik.ha;

import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.PageGraphService;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.DatabasePolicy;
import com.wikantik.auth.DefaultAuthorizationManager;
import com.wikantik.auth.authorize.DefaultGroupManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.derived.ConnectorConfigService;
import com.wikantik.ontology.runtime.OntologyPageSyncQueue;
import com.wikantik.ontology.runtime.OntologyRuntime;
import com.wikantik.pagegraph.DefaultPageGraphService;
import com.wikantik.providers.CachingProvider;
import com.wikantik.providers.PageDirectoryWatcher;
import com.wikantik.search.hybrid.ChunkVectorIndex;
import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.RefreshableChunkVectorIndex;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Keeps a warm standby's in-memory and local indexes in step with what the active container writes, so promotion is
 * quick. {@link #runOnce} finds the pages changed in the shared page store and the chunks changed in the shared
 * tables, re-processes them locally, and re-reads grants, groups and connector rows. It writes nothing shared: the
 * structural index skips its persistence while the write guard is closed.
 *
 * <p>The first run only records the page listing and the chunk tables' fingerprint, plus one reload of the chunk
 * indexes if the dense index is empty (its boot-time load failed); the grant, group and connector reads run on every
 * run. A null collaborator (the area is not wired) is skipped. Each area runs in its own try/catch, so one failing
 * area never blocks the others.</p>
 */
public final class StandbyCatchUp {

    private static final Logger LOG = LogManager.getLogger( StandbyCatchUp.class );

    /**
     * The collaborators; any may be null when its area is not wired.
     *
     * @param realProvider    the page provider under the cache, so the cache cannot hide a change
     * @param watcher         re-processes one externally changed page (caches, references, search)
     * @param ontologyQueue   re-projects a page into the local ontology store
     * @param structuralIndex rebuilt when pages changed
     * @param pageGraph       its cached snapshot is dropped when pages changed
     * @param chunkFingerprint tells when the shared chunk tables changed
     * @param denseIndex      the in-process dense chunk index
     * @param bm25Index       the in-process BM25 chunk index
     * @param databasePolicy  the database-backed grants
     * @param groupManager    the cached groups
     * @param connectorConfig the connector registry
     */
    public record Deps( PageProvider realProvider, PageDirectoryWatcher watcher, OntologyPageSyncQueue ontologyQueue,
                        StructuralIndexService structuralIndex, DefaultPageGraphService pageGraph,
                        ChunkTableFingerprint chunkFingerprint, RefreshableChunkVectorIndex denseIndex,
                        LuceneBm25ChunkIndex bm25Index, DatabasePolicy databasePolicy,
                        DefaultGroupManager groupManager, ConnectorConfigService connectorConfig ) {

        /** Derives the collaborators from the engine's services; anything absent or of another kind becomes null. */
        public static Deps of( final Sources s ) {
            final PageProvider provider = map( s.pages(), PageManager::getProvider );
            final CachingProvider caching = as( provider, CachingProvider.class );
            if ( caching == null ) {
                LOG.warn( "The page provider is not a CachingProvider; the standby catch-up cannot re-process pages "
                        + "changed by the active container (references and search stay as they were at boot)" );
                return new Deps( provider, null, ontologyQueue( s ), s.structuralIndex(), pageGraph( s ),
                        fingerprint( s ), denseIndex( s ), s.bm25Index(), databasePolicy( s ), groupManager( s ),
                        s.connectors() );
            }
            return new Deps( caching.getRealProvider(), caching.externalChanges(), ontologyQueue( s ),
                    s.structuralIndex(), pageGraph( s ), fingerprint( s ), denseIndex( s ), s.bm25Index(),
                    databasePolicy( s ), groupManager( s ), s.connectors() );
        }

        private static OntologyPageSyncQueue ontologyQueue( final Sources s ) {
            return map( s.ontology(), OntologyRuntime::pageSync );
        }

        private static DefaultPageGraphService pageGraph( final Sources s ) {
            return as( s.pageGraph(), DefaultPageGraphService.class );
        }

        private static ChunkTableFingerprint fingerprint( final Sources s ) {
            return map( s.dataSource(), ChunkTableFingerprint::new );
        }

        private static RefreshableChunkVectorIndex denseIndex( final Sources s ) {
            return as( s.denseIndex(), RefreshableChunkVectorIndex.class );
        }

        private static DatabasePolicy databasePolicy( final Sources s ) {
            return map( as( s.authorization(), DefaultAuthorizationManager.class ),
                    DefaultAuthorizationManager::getDatabasePolicy );
        }

        private static DefaultGroupManager groupManager( final Sources s ) {
            return as( s.groups(), DefaultGroupManager.class );
        }

        private static < A, B > B map( final A value, final Function< A, B > f ) {
            return value == null ? null : f.apply( value );
        }

        private static < T > T as( final Object value, final Class< T > type ) {
            return type.isInstance( value ) ? type.cast( value ) : null;
        }
    }

    /** The engine services the collaborators are derived from (see {@link Deps#of}); any may be null. */
    public record Sources( PageManager pages, StructuralIndexService structuralIndex, PageGraphService pageGraph,
                           OntologyRuntime ontology, AuthorizationManager authorization, GroupManager groups,
                           ConnectorConfigService connectors, ChunkVectorIndex denseIndex,
                           LuceneBm25ChunkIndex bm25Index, DataSource dataSource ) {
    }

    /**
     * What one run did.
     *
     * @param changed        pages changed since the last run
     * @param added          pages added
     * @param deleted        pages deleted
     * @param chunksReloaded whether the chunk indexes were reloaded
     */
    public record Result( int changed, int added, int deleted, boolean chunksReloaded ) {
    }

    private final Deps deps;
    private PageListingSnapshot lastListing;
    private String lastFingerprint;
    private boolean fingerprintRecorded;

    public StandbyCatchUp( final Deps deps ) {
        this.deps = deps;
    }

    /**
     * One catch-up pass. Synchronized: promotion runs a final pass directly while a periodic one may be running.
     * Never throws for a failing area; each logs a WARN.
     */
    public synchronized Result runOnce() {
        final PageListingSnapshot.Diff diff = catchUpPages();
        final boolean chunksReloaded = catchUpChunks();
        step( "grant refresh", deps.databasePolicy(), DatabasePolicy::refresh );
        step( "group reload", deps.groupManager(), DefaultGroupManager::reload );
        step( "connector rebuild", deps.connectorConfig(), ConnectorConfigService::rebuild );
        return new Result( diff.changed().size(), diff.added().size(), diff.deleted().size(), chunksReloaded );
    }

    /** Steps 1 to 3: diff the listing, re-process each changed page, then rebuild what spans pages. */
    private PageListingSnapshot.Diff catchUpPages() {
        final Optional< PageListingSnapshot > now = listing();
        if ( now.isEmpty() ) {
            return PageListingSnapshot.Diff.EMPTY;
        }
        final PageListingSnapshot before = lastListing;
        lastListing = now.get();
        if ( before == null ) {
            return PageListingSnapshot.Diff.EMPTY;
        }
        final PageListingSnapshot.Diff diff = before.diff( now.get() );
        if ( diff.isEmpty() ) {
            return diff;
        }
        LOG.info( "Standby catch-up: {} page(s) changed, {} added, {} deleted by the active container",
                diff.changed().size(), diff.added().size(), diff.deleted().size() );
        reprocess( diff.changed(), PageDirectoryWatcher::processExternalChange, OntologyPageSyncQueue::saved );
        reprocess( diff.added(), PageDirectoryWatcher::processExternalChange, OntologyPageSyncQueue::saved );
        reprocess( diff.deleted(), PageDirectoryWatcher::processExternalDelete, OntologyPageSyncQueue::deleted );
        step( "structural index rebuild", deps.structuralIndex(), StructuralIndexService::rebuild );
        step( "Page Graph cache drop", deps.pageGraph(), DefaultPageGraphService::invalidateCache );
        return diff;
    }

    private Optional< PageListingSnapshot > listing() {
        if ( deps.realProvider() == null ) {
            return Optional.empty();
        }
        try {
            return Optional.of( PageListingSnapshot.of( deps.realProvider().getAllPages() ) );
        } catch ( final Exception e ) {
            LOG.warn( "Standby catch-up could not list the page store; pages are checked again next time: {}",
                    e.getMessage(), e );
            return Optional.empty();
        }
    }

    private void reprocess( final Set< String > slugs, final BiConsumer< PageDirectoryWatcher, String > local,
                            final BiConsumer< OntologyPageSyncQueue, String > ontology ) {
        for ( final String slug : slugs ) {
            step( "page re-processing of " + slug, deps.watcher(), w -> local.accept( w, slug ) );
            step( "ontology sync of " + slug, deps.ontologyQueue(), q -> ontology.accept( q, slug ) );
        }
    }

    /**
     * Step 4: reload the chunk indexes when the shared chunk tables changed. The first run records the fingerprint,
     * and reloads only if the dense index is empty (its boot-time load failed).
     */
    private boolean catchUpChunks() {
        if ( deps.chunkFingerprint() == null ) {
            return false;
        }
        final Optional< String > now = deps.chunkFingerprint().read();
        if ( now.isEmpty() ) {
            return false;
        }
        final boolean first = !fingerprintRecorded;
        final boolean moved = !first && !now.get().equals( lastFingerprint );
        lastFingerprint = now.get();
        fingerprintRecorded = true;
        if ( !moved && !( first && denseIndexEmpty() ) ) {
            return false;
        }
        LOG.info( "Standby catch-up: reloading the chunk indexes ({})",
                moved ? "the chunk tables changed" : "the dense index is empty" );
        step( "dense chunk index reload", deps.denseIndex(), RefreshableChunkVectorIndex::reload );
        step( "BM25 chunk index reload", deps.bm25Index(), LuceneBm25ChunkIndex::reload );
        return true;
    }

    private boolean denseIndexEmpty() {
        try {
            return deps.denseIndex() != null && deps.denseIndex().size() == 0;
        } catch ( final RuntimeException e ) {
            LOG.warn( "Standby catch-up could not size the dense chunk index: {}", e.getMessage(), e );
            return false;
        }
    }

    /** One area's work on its collaborator. */
    @FunctionalInterface
    private interface Step< T > {
        void run( T target ) throws Exception;
    }

    /** Runs {@code action} on {@code target} unless it is null; a failure is logged, never thrown. */
    private static < T > void step( final String what, final T target, final Step< T > action ) {
        if ( target == null ) {
            return;
        }
        try {
            action.run( target );
        } catch ( final Exception e ) {
            LOG.warn( "Standby catch-up: {} failed: {}", what, e.getMessage(), e );
        }
    }
}
