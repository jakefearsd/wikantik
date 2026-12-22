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
import com.wikantik.search.LuceneSearchProvider;
import com.wikantik.search.SearchManager;
import com.wikantik.search.hybrid.ChunkVectorIndex;
import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.RefreshableChunkVectorIndex;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadFactory;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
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
    private static final BooleanSupplier ALWAYS = () -> true;
    private static final String CHUNK_THREAD = "wikantik-ha-chunk-reload";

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
     * @param queuesIdle      true when no page update is still queued in the local search index or the ontology store
     *                        (a queued update is applied later, so a listing saved before then would claim too much);
     *                        null: not wired, read as idle
     */
    public record Deps( PageProvider realProvider, PageDirectoryWatcher watcher, OntologyPageSyncQueue ontologyQueue,
                        StructuralIndexService structuralIndex, DefaultPageGraphService pageGraph,
                        ChunkTableFingerprint chunkFingerprint, RefreshableChunkVectorIndex denseIndex,
                        LuceneBm25ChunkIndex bm25Index, DatabasePolicy databasePolicy,
                        DefaultGroupManager groupManager, ConnectorConfigService connectorConfig,
                        ConnectorConfigFingerprint connectorFingerprint,
                        BooleanSupplier queuesIdle ) {

        /** Derives the collaborators from the engine's services; anything absent or of another kind becomes null. */
        public static Deps of( final Sources s ) {
            final PageProvider provider = map( s.pages(), PageManager::getProvider );
            final CachingProvider caching = as( provider, CachingProvider.class );
            if ( caching == null ) {
                LOG.warn( "The page provider is not a CachingProvider; the standby catch-up cannot re-process pages "
                        + "changed by the active container (references and search stay as they were at boot)" );
                return new Deps( provider, null, ontologyQueue( s ), s.structuralIndex(), pageGraph( s ),
                        fingerprint( s ), denseIndex( s ), s.bm25Index(), databasePolicy( s ), groupManager( s ),
                        s.connectors(), connectorFingerprint( s ), queuesIdle( s ) );
            }
            return new Deps( caching.getRealProvider(), caching.externalChanges(), ontologyQueue( s ),
                    s.structuralIndex(), pageGraph( s ), fingerprint( s ), denseIndex( s ), s.bm25Index(),
                    databasePolicy( s ), groupManager( s ), s.connectors(), connectorFingerprint( s ),
                    queuesIdle( s ) );
        }

        /** Idle when neither the Lucene reindex queue nor the ontology page-sync queue holds a page update. */
        private static BooleanSupplier queuesIdle( final Sources s ) {
            final LuceneSearchProvider lucene = s.search() == null ? null
                    : as( s.search().getSearchEngine(), LuceneSearchProvider.class );
            final OntologyPageSyncQueue ontology = ontologyQueue( s );
            return () -> ( lucene == null || lucene.getReindexQueueDepth() == 0 )
                    && ( ontology == null || ontology.isIdle() );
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
                           LuceneBm25ChunkIndex bm25Index, DataSource dataSource, SearchManager search ) {
    }

    /**
     * What one run did.
     *
     * @param changed        pages changed since the last run
     * @param added          pages added
     * @param deleted        pages deleted
     * @param chunksReloaded whether a chunk index reload was attempted (or, in promotion's final pass, changed chunks
     *                       were applied in place)
     */
    public record Result( int changed, int added, int deleted, boolean chunksReloaded ) {
    }

    private final Deps deps;
    private final SavedListing saved;
    // The listing and the owed-page sets below belong to the passes, which run under this object's monitor.
    private PageListingSnapshot lastListing;
    /** Pages whose re-processing is still owed (a failure is retried on the next run). */
    private final Set< String > pendingChanged = new TreeSet<>();
    private final Set< String > pendingDeleted = new TreeSet<>();
    /** Pages whose last re-processing failed: a repeat failure logs at DEBUG, not WARN. */
    private final Set< String > failingPages = new TreeSet<>();
    private volatile boolean stopping;
    /** Whether the running pass goes on: a periodic pass stops between areas once the container left STANDBY. */
    private volatile BooleanSupplier passGoesOn = ALWAYS;
    private final CatchUpSteps steps = new CatchUpSteps( this::halted );
    private final SharedTablesCatchUp sharedTables;
    private final StructureCatchUp structure;
    /** Where promotion's final pass gets the thread its chunk reloads run on; a seam for tests. */
    private volatile ThreadFactory chunkThreads = Alongside.daemonThreads( CHUNK_THREAD );

    public StandbyCatchUp( final Deps deps ) {
        this( deps, null );
    }

    /**
     * @param bootListing the page listing taken early in boot; the first run diffs against it, so a page changed
     *                    while this container booted is caught. Null: the first run only records its listing.
     */
    public StandbyCatchUp( final Deps deps, final PageListingSnapshot bootListing ) {
        this( deps, bootListing, null );
    }

    /**
     * @param bootListing the page listing taken early in boot, the first run's baseline when there is no saved one
     * @param listingFile where the listing the indexes reflect is kept between runs of this container (lease mode);
     *                    null: none is read or written. A saved listing beats the boot listing as the first run's
     *                    baseline: it is what the indexes reflected when the container last ran, so pages changed or
     *                    deleted while it was down are re-processed. After each run whose page pass succeeded the
     *                    listing it diffed to is saved.
     */
    public StandbyCatchUp( final Deps deps, final PageListingSnapshot bootListing, final Path listingFile ) {
        this.deps = deps;
        this.sharedTables = new SharedTablesCatchUp( deps, steps );
        this.saved = new SavedListing( listingFile, deps.queuesIdle() );
        this.lastListing = saved.lastSaved() != null ? saved.lastSaved() : bootListing;
        // Either baseline was taken before this container's structural index read the store (the boot listing before
        // any index read, a saved one at the previous run), so the index is no older than it.
        this.structure = new StructureCatchUp( deps, steps, lastListing != null );
    }

    /** The catch-up for an engine: its collaborators, seeded with the page listing its caching provider took at boot. */
    public static StandbyCatchUp of( final Sources s ) {
        return of( s, null );
    }

    /**
     * As {@link #of(Sources)}, keeping the page listing under {@code workDir} (see {@link PageListingSnapshot#savedFile});
     * a null {@code workDir} keeps none.
     */
    public static StandbyCatchUp of( final Sources s, final Path workDir ) {
        final CachingProvider caching = s.pages() == null ? null
                : Deps.as( s.pages().getProvider(), CachingProvider.class );
        return new StandbyCatchUp( Deps.of( s ), caching == null ? null : caching.bootListing(),
                workDir == null ? null : PageListingSnapshot.savedFile( workDir ) );
    }

    /**
     * Saves the page store's listing as it is now, for an active container that has stopped writing (a clean step-down
     * or SIGTERM, after the lease was released). Saved only if nothing is owed (an owed page means the indexes do not
     * reflect the store; WARN once) and, once the listing is captured, the Lucene and ontology queues are idle on two
     * checks 100 ms apart within {@code budget} (at most 5 s); otherwise WARN and the older file stays, which is always
     * safe. A no-op without a listing file.
     *
     * <p>A slug whose re-processing threw is logged and counts as applied by the ontology queue; the nightly full
     * ontology rebuild heals it.</p>
     *
     * <p>Residual window: an active-only job already running when the jobs flag was cleared can store a page between
     * the capture and its own enqueue; the write guard, closed by the release before this runs, bounds it.</p>
     *
     * @param budget the most time the wait for idle queues may take (capped at 5 s)
     */
    public void saveCurrentListing( final Duration budget ) {
        captureListingForSave().accept( budget );
    }

    /**
     * The first half of {@link #saveCurrentListing}: refuses (WARN, returns a no-op) while anything is owed, else
     * captures the store's listing now and returns the saver that waits for idle queues and writes that captured
     * listing. A drain captures just before it releases the lease, because once the lease is released the other slot
     * may promote and write to the shared store, and a listing taken then could claim a version this container's
     * indexes never applied. A no-op without a listing file.
     */
    public synchronized Consumer< Duration > captureListingForSave() {
        final Consumer< Duration > nothing = budget -> { };
        if ( !saved.enabled() || deps.realProvider() == null ) {
            return nothing;
        }
        if ( owed() ) {
            LOG.warn( "Not saving the page listing at shutdown: re-processing is still owed ({} changed, {} deleted"
                    + "{}); the older listing stays", pendingChanged.size(), pendingDeleted.size(),
                    structure.owed() ? ", structural rebuild" : "" );
            return nothing;
        }
        final PageListingSnapshot captured = saved.capture( deps.realProvider() );
        if ( captured == null ) {
            return nothing;
        }
        return budget -> saveCaptured( captured, budget );
    }

    /** Runs under the catch-up's monitor, as the state of {@link SavedListing} is guarded by it. */
    private synchronized void saveCaptured( final PageListingSnapshot captured, final Duration budget ) {
        saved.saveWhenIdle( captured, budget );
    }

    private boolean owed() {
        return structure.owed() || !pendingChanged.isEmpty() || !pendingDeleted.isEmpty();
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
     * promotion's final one does not run on the active container. {@code standby} is checked again before each area
     * (each page counts as one): once it fails the pass stops, the areas not yet done stay owed, and promotion's
     * final pass, which waits for this lock, does them. An acquire landing mid-pass so waits for one area at most.
     *
     * @return the pass's result, or empty when the container is no longer a standby
     */
    public synchronized Optional< Result > runIfStandby( final BooleanSupplier standby ) {
        if ( !standby.getAsBoolean() ) {
            return Optional.empty();
        }
        passGoesOn = standby;
        try {
            return Optional.of( run() );
        } finally {
            passGoesOn = ALWAYS;
        }
    }

    /**
     * Promotion's final pass (the write guard still closed): as {@link #runOnce()}, but the chunk-index catch-up runs
     * on a {@code wikantik-ha-chunk-reload} thread beside the page work, and this returns only once both have finished,
     * so nothing after the catch-up (the guard opening, readiness) starts before the indexes are current. The chunk
     * indexes are not reloaded again when their last successful reload consumed the current tables; only the chunks
     * changed since are applied (see {@link SharedTablesCatchUp}). An area that fails on either side stays owed, as in
     * any pass. A throw on either side is rethrown once both have finished (the chunk side's added as suppressed when
     * both threw), so promotion logs it as it would a sequential pass's.
     *
     * @param structureRebuiltLater the deferred {@code structural-index-persist} promotion task writes the structural
     *                              rows after this pass: this pass skips its own full rebuild (owed until
     *                              {@link #settleDeferredStructure} is told how that task went), and instead, when it
     *                              knows every page changed since the index's last rebuild and they are few, re-indexes
     *                              them in place and vouches for the index, so that task need not re-parse the corpus
     */
    public synchronized Result runFinal( final boolean structureRebuiltLater ) {
        final Alongside< Boolean > chunks = Alongside.start( CHUNK_THREAD, sharedTables::catchUpChunksAtPromotion,
                chunkThreads );
        final PageListingSnapshot.Diff diff;
        try {
            diff = catchUpPages( !structureRebuiltLater );
            refreshTheRest();
        } catch ( final RuntimeException | Error e ) {
            chunks.joinAfter( e );
            throw e;
        }
        final boolean chunksReloaded = chunks.join();
        return new Result( diff.changed().size(), diff.added().size(), diff.deleted().size(), chunksReloaded );
    }

    /**
     * After the promotion tasks ran: settles a structural rebuild that {@link #runFinal runFinal(true)} left owed. When
     * the deferred persist rebuilt the index (and left it healthy) only the Page Graph cache is dropped; otherwise
     * (the task failed, or left the index DEGRADED) this rebuilds it itself, so the index never stays stale. Whatever
     * fails stays owed, and a later drain then refuses to save its page listing. A no-op when nothing is owed.
     *
     * @param rebuiltByPromotion whether the {@code structural-index-persist} task ran without throwing
     */
    public synchronized void settleDeferredStructure( final boolean rebuiltByPromotion ) {
        structure.settleDeferred( rebuiltByPromotion );
    }

    /**
     * Makes every later step a no-op (the areas stay pending); called as the container stops. Irreversible, and
     * {@link #runOnce()} and {@link #runFinal} honour it too: promotion must run its final pass before anything
     * stops the ticker.
     */
    public void requestStop() {
        stopping = true;
    }

    /** Replaces the thread source of the final pass's chunk reloads; for tests. */
    void chunkThreadsForTests( final ThreadFactory threads ) {
        chunkThreads = threads;
    }

    /** True once the container stops, or the running pass was told to stop (see {@link #runIfStandby}). */
    private boolean halted() {
        return stopping || !passGoesOn.getAsBoolean();
    }

    private Result run() {
        final PageListingSnapshot.Diff diff = catchUpPages( true );
        final boolean chunksReloaded = sharedTables.catchUpChunks();
        refreshTheRest();
        return new Result( diff.changed().size(), diff.added().size(), diff.deleted().size(), chunksReloaded );
    }

    /** Grants, groups and the connector registry. */
    private void refreshTheRest() {
        steps.step( "grant refresh", deps.databasePolicy(), p -> {
            p.refresh();
            return true;
        } );
        steps.step( "group reload", deps.groupManager(), g -> {
            g.reload();
            return true;
        } );
        sharedTables.catchUpConnectors();
    }

    /**
     * Diffs the listing, re-processes each owed page, then rebuilds what spans pages (unless
     * {@code withStructure} is false, in promotion's final pass when the deferred persist follows: then a structural
     * rebuild owed stays owed, and the index is only prepared for that persist).
     */
    private PageListingSnapshot.Diff catchUpPages( final boolean withStructure ) {
        PageListingSnapshot.Diff diff = PageListingSnapshot.Diff.EMPTY;
        saved.savePending( stopping, owed() );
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
        if ( withStructure ) {
            structure.rebuildIfOwed();
        } else {
            // The deferred persist writes the structure afterwards; it rebuilds in full while any page is still owed.
            structure.prepareDeferred( now.isPresent(), !pendingChanged.isEmpty() || !pendingDeleted.isEmpty() );
        }
        saved.offerPending( now.orElse( null ), stopping, owed() );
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
        structure.owe( diff );
    }

    private Optional< PageListingSnapshot > listing() {
        if ( deps.realProvider() == null || halted() ) {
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
            if ( halted() ) {
                return;      // the rest stay owed; a page not tried is not a failing one
            }
            // WARN on a page's first failure; while it keeps failing, DEBUG (it is still retried every run).
            final Level level = failingPages.contains( slug ) ? Level.DEBUG : Level.WARN;
            final boolean done = steps.step( "page re-processing of " + slug, deps.watcher(), w -> local.test( w, slug ),
                    level ) & steps.step( "ontology sync of " + slug, deps.ontologyQueue(), q -> {
                        ontology.accept( q, slug );
                        return true;
                    }, level );
            if ( done ) {
                owed.remove( slug );
                failingPages.remove( slug );
            } else if ( !halted() ) {
                failingPages.add( slug );
            }
        }
    }
}
