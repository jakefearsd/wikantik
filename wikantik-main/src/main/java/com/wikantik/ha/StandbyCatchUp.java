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
import com.wikantik.api.pagegraph.IndexHealth;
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
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Keeps a warm standby's in-memory and local indexes in step with what the active container writes, so promotion is
 * quick. {@link #runOnce} finds the pages changed in the shared page store and the chunks changed in the shared
 * tables, re-processes them locally, re-reads grants and groups, and rebuilds the connector registry when the
 * connector settings changed. It writes nothing shared: the structural index skips its persistence while the write
 * guard is closed, and a group reload's events are not audited again.
 *
 * <p>The first run diffs the pages against the listing taken early in boot (when there is one), records the chunk
 * and connector fingerprints, reloads the chunk indexes and rebuilds the connector registry once (boot loaded them
 * before this pass, and the shared rows may have changed in between). A null collaborator (the area is not wired)
 * is skipped. Each area runs in its own try/catch; an area that fails stays pending and is retried on the next run.</p>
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
     * @param connectorFingerprint tells when the shared connector settings changed
     */
    public record Deps( PageProvider realProvider, PageDirectoryWatcher watcher, OntologyPageSyncQueue ontologyQueue,
                        StructuralIndexService structuralIndex, DefaultPageGraphService pageGraph,
                        ChunkTableFingerprint chunkFingerprint, RefreshableChunkVectorIndex denseIndex,
                        LuceneBm25ChunkIndex bm25Index, DatabasePolicy databasePolicy,
                        DefaultGroupManager groupManager, ConnectorConfigService connectorConfig,
                        ConnectorConfigFingerprint connectorFingerprint ) {

        /** Derives the collaborators from the engine's services; anything absent or of another kind becomes null. */
        public static Deps of( final Sources s ) {
            final PageProvider provider = map( s.pages(), PageManager::getProvider );
            final CachingProvider caching = as( provider, CachingProvider.class );
            if ( caching == null ) {
                LOG.warn( "The page provider is not a CachingProvider; the standby catch-up cannot re-process pages "
                        + "changed by the active container (references and search stay as they were at boot)" );
                return new Deps( provider, null, ontologyQueue( s ), s.structuralIndex(), pageGraph( s ),
                        fingerprint( s ), denseIndex( s ), s.bm25Index(), databasePolicy( s ), groupManager( s ),
                        s.connectors(), connectorFingerprint( s ) );
            }
            return new Deps( caching.getRealProvider(), caching.externalChanges(), ontologyQueue( s ),
                    s.structuralIndex(), pageGraph( s ), fingerprint( s ), denseIndex( s ), s.bm25Index(),
                    databasePolicy( s ), groupManager( s ), s.connectors(), connectorFingerprint( s ) );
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

        private static ConnectorConfigFingerprint connectorFingerprint( final Sources s ) {
            return map( s.dataSource(), ConnectorConfigFingerprint::new );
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
     * @param chunksReloaded whether a chunk index reload was attempted
     */
    public record Result( int changed, int added, int deleted, boolean chunksReloaded ) {
    }

    private final Deps deps;
    private PageListingSnapshot lastListing;
    /** Pages whose re-processing is still owed (a failure is retried on the next run). */
    private final Set< String > pendingChanged = new TreeSet<>();
    private final Set< String > pendingDeleted = new TreeSet<>();
    /** Pages whose last re-processing failed: a repeat failure logs at DEBUG, not WARN. */
    private final Set< String > failingPages = new TreeSet<>();
    private boolean structuralDirty;
    private String lastChunkFingerprint;
    /*
     * The first run reloads the chunk indexes and rebuilds the connector registry once: boot loaded them before this
     * container's first pass, and the active container may have changed the shared rows in between.
     */
    private boolean denseDirty = true;
    private boolean bm25Dirty = true;
    private String lastConnectorFingerprint;
    private boolean connectorsDirty = true;
    private volatile boolean stopping;

    public StandbyCatchUp( final Deps deps ) {
        this( deps, null );
    }

    /**
     * @param bootListing the page listing taken early in boot; the first run diffs against it, so a page changed
     *                    while this container booted is caught. Null: the first run only records its listing.
     */
    public StandbyCatchUp( final Deps deps, final PageListingSnapshot bootListing ) {
        this.deps = deps;
        this.lastListing = bootListing;
    }

    /** The catch-up for an engine: its collaborators, seeded with the page listing its caching provider took at boot. */
    public static StandbyCatchUp of( final Sources s ) {
        final CachingProvider caching = s.pages() == null ? null
                : Deps.as( s.pages().getProvider(), CachingProvider.class );
        return new StandbyCatchUp( Deps.of( s ), caching == null ? null : caching.bootListing() );
    }

    /**
     * One catch-up pass, whatever the role. Promotion runs a final one directly while a periodic one may be running,
     * hence synchronized. Never throws for a failing area; each logs a WARN and stays pending.
     */
    public synchronized Result runOnce() {
        return run();
    }

    /**
     * A periodic pass: runs only if {@code standby} still holds once the lock is taken, so a pass queued behind
     * promotion's final one does not run on the active container.
     *
     * @return the pass's result, or empty when the container is no longer a standby
     */
    public synchronized Optional< Result > runIfStandby( final BooleanSupplier standby ) {
        return standby.getAsBoolean() ? Optional.of( run() ) : Optional.empty();
    }

    /**
     * Makes every later step a no-op (the areas stay pending); called as the container stops. Irreversible, and
     * {@link #runOnce()} honours it too: promotion must run its final {@code runOnce()} before anything stops the
     * ticker.
     */
    public void requestStop() {
        stopping = true;
    }

    private Result run() {
        final PageListingSnapshot.Diff diff = catchUpPages();
        final boolean chunksReloaded = catchUpChunks();
        step( "grant refresh", deps.databasePolicy(), p -> {
            p.refresh();
            return true;
        } );
        step( "group reload", deps.groupManager(), g -> {
            g.reload();
            return true;
        } );
        catchUpConnectors();
        return new Result( diff.changed().size(), diff.added().size(), diff.deleted().size(), chunksReloaded );
    }

    /** Steps 1 to 3: diff the listing, re-process each owed page, then rebuild what spans pages. */
    private PageListingSnapshot.Diff catchUpPages() {
        PageListingSnapshot.Diff diff = PageListingSnapshot.Diff.EMPTY;
        final Optional< PageListingSnapshot > now = listing();
        if ( now.isPresent() ) {
            if ( lastListing != null ) {
                diff = lastListing.diff( now.get() );
                owe( diff );
            }
            lastListing = now.get();
        }
        reprocess( pendingChanged, PageDirectoryWatcher::processExternalChange, OntologyPageSyncQueue::saved );
        reprocess( pendingDeleted, PageDirectoryWatcher::processExternalDelete, OntologyPageSyncQueue::deleted );
        if ( structuralDirty ) {
            structuralDirty = !rebuildStructure();
        }
        return diff;
    }

    private void owe( final PageListingSnapshot.Diff diff ) {
        if ( diff.isEmpty() ) {
            return;
        }
        LOG.info( "Standby catch-up: {} page(s) changed, {} added, {} deleted by the active container",
                diff.changed().size(), diff.added().size(), diff.deleted().size() );
        pendingChanged.addAll( diff.changed() );
        pendingChanged.addAll( diff.added() );
        pendingChanged.removeAll( diff.deleted() );
        pendingDeleted.removeAll( pendingChanged );
        pendingDeleted.addAll( diff.deleted() );
        structuralDirty = true;
    }

    private Optional< PageListingSnapshot > listing() {
        if ( deps.realProvider() == null || stopping ) {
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

    /** Re-processes each owed page; a page whose re-processing failed stays owed. */
    private void reprocess( final Set< String > owed, final BiPredicate< PageDirectoryWatcher, String > local,
                            final BiConsumer< OntologyPageSyncQueue, String > ontology ) {
        for ( final String slug : List.copyOf( owed ) ) {
            // WARN on a page's first failure; while it keeps failing, DEBUG (it is still retried every run).
            final Level level = failingPages.contains( slug ) ? Level.DEBUG : Level.WARN;
            final boolean done = step( "page re-processing of " + slug, deps.watcher(), w -> local.test( w, slug ),
                    level ) & step( "ontology sync of " + slug, deps.ontologyQueue(), q -> {
                        ontology.accept( q, slug );
                        return true;
                    }, level );
            if ( done ) {
                owed.remove( slug );
                failingPages.remove( slug );
            } else {
                failingPages.add( slug );
            }
        }
    }

    /** The structural rebuild (a DEGRADED index counts as failed), then the Page Graph cache drop. */
    private boolean rebuildStructure() {
        return step( "structural index rebuild", deps.structuralIndex(), index -> {
            index.rebuild();
            return index.health().status() != IndexHealth.Status.DEGRADED;
        } ) && step( "Page Graph cache drop", deps.pageGraph(), graph -> {
            graph.invalidateCache();
            return true;
        } );
    }

    /**
     * Step 4: reload the chunk indexes on the first run and whenever the shared chunk tables changed. A reload owed
     * stays owed until the index reports it succeeded (an index left empty by a successful reload, say with
     * embeddings only for another model, is not reloaded again).
     */
    private boolean catchUpChunks() {
        if ( deps.chunkFingerprint() == null ) {
            return false;
        }
        deps.chunkFingerprint().read().ifPresent( this::recordChunks );
        if ( !denseDirty && !bm25Dirty ) {
            return false;
        }
        LOG.info( "Standby catch-up: reloading the chunk indexes (dense owed: {}, BM25 owed: {})", denseDirty,
                bm25Dirty );
        if ( denseDirty ) {
            denseDirty = !step( "dense chunk index reload", deps.denseIndex(), RefreshableChunkVectorIndex::reload );
        }
        if ( bm25Dirty ) {
            bm25Dirty = !step( "BM25 chunk index reload", deps.bm25Index(), LuceneBm25ChunkIndex::reload );
        }
        return true;
    }

    /** Owes both reloads when the chunk tables moved since the last reading. */
    private void recordChunks( final String fingerprint ) {
        final boolean moved = lastChunkFingerprint != null && !lastChunkFingerprint.equals( fingerprint );
        denseDirty |= moved;
        bm25Dirty |= moved;
        lastChunkFingerprint = fingerprint;
    }

    /**
     * Step 5, connectors: rebuild the registry on the first run, then only when the connector settings changed (or a
     * rebuild is owed).
     */
    private void catchUpConnectors() {
        if ( deps.connectorConfig() == null || deps.connectorFingerprint() == null ) {
            return;
        }
        final Optional< String > now = deps.connectorFingerprint().read();
        if ( now.isPresent() ) {
            connectorsDirty |= lastConnectorFingerprint != null && !lastConnectorFingerprint.equals( now.get() );
            lastConnectorFingerprint = now.get();
        }
        if ( connectorsDirty ) {
            connectorsDirty = !step( "connector rebuild", deps.connectorConfig(), c -> {
                c.rebuild();
                return true;
            } );
        }
    }

    /** One area's work on its collaborator; false (or a throw) means it failed and is owed. */
    @FunctionalInterface
    private interface Step< T > {
        boolean run( T target ) throws Exception;
    }

    /**
     * Runs {@code action} on {@code target}; true when it succeeded or the area is not wired (null target). A failure
     * is logged, never thrown. Once a stop is requested, nothing runs and the area stays owed.
     */
    private < T > boolean step( final String what, final T target, final Step< T > action ) {
        return step( what, target, action, Level.WARN );
    }

    /** As {@link #step(String, Object, Step)}, logging a failure at {@code level}. */
    private < T > boolean step( final String what, final T target, final Step< T > action, final Level level ) {
        if ( target == null ) {
            return true;
        }
        if ( stopping ) {
            return false;
        }
        try {
            if ( action.run( target ) ) {
                return true;
            }
            LOG.log( level, "Standby catch-up: {} did not complete; retried on the next run", what );
        } catch ( final Exception e ) {
            LOG.log( level, "Standby catch-up: {} failed; retried on the next run: {}", what, e.getMessage(), e );
        }
        return false;
    }
}
