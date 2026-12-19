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

import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.RefreshableChunkVectorIndex;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The shared-table areas of {@link StandbyCatchUp}: the chunk indexes (reloaded when the shared chunk tables change)
 * and the connector registry (rebuilt when the shared connector settings change). Both reload once on the first run:
 * boot loaded them before this container's first pass, and the active container may have changed the shared rows
 * since.
 *
 * <p><b>What each chunk index consumed.</b> Before every reload the catch-up lists the chunk tables row by row
 * ({@link ChunkTableListing}); when an index's reload succeeds, that listing is what the index consumed: the reload
 * read the rows after the listing was taken, so the index reflects every row in its state then or later. A reload that
 * fails or throws leaves the index unaccounted for, and one never attempted (a pass stopped before it) leaves the
 * index's earlier record standing. Each index keeps its own record, as one can succeed while the other fails.</p>
 *
 * <p><b>Promotion</b> ({@link #catchUpChunksAtPromotion}) runs after the lease was acquired, so after the old active
 * stopped writing: it lists the tables again, and for each index whose record stands it applies only the chunks whose
 * rows differ ({@code applyDelta}, which also drops every chunk the index holds that the database no longer has, the
 * case of a row a reload read and that was deleted before this listing). With no difference that is the whole cost:
 * the reload the standby has just finished is not repeated. An index without a record, a difference larger than
 * {@link #MAX_DELTA}, a delta that fails, or tables that cannot be listed: a full reload, as before.</p>
 *
 * <p><b>Locking:</b> no lock of its own. Its state is guarded by the monitor of the owning {@link StandbyCatchUp},
 * whose synchronized passes are the only callers; nothing here calls back into the catch-up. Promotion's final pass
 * ({@link StandbyCatchUp#runFinal}) runs {@link #catchUpChunksAtPromotion} on its own thread while the monitor holder
 * runs {@link #catchUpConnectors}: the two touch disjoint fields, the thread is started and joined by the monitor
 * holder (which gives the happens-before edges both ways), and no other pass can start meanwhile.</p>
 */
final class SharedTablesCatchUp {

    private static final Logger LOG = LogManager.getLogger( StandbyCatchUp.class );

    /** The most changed chunks a promotion applies in place; a larger difference reloads in full. */
    static final int MAX_DELTA = 2_000;

    private static final String DENSE = "dense";
    private static final String BM25 = "BM25";

    /** One chunk index as the catch-up drives it: its full reload and its in-place delta. */
    private record ChunkIndex< T >( String name, T index, CatchUpSteps.Step< T > reload,
                                    java.util.function.BiPredicate< T, Set< UUID > > delta ) { }

    private final StandbyCatchUp.Deps deps;
    private final CatchUpSteps steps;
    private String lastChunkFingerprint;
    private boolean denseDirty = true;
    private boolean bm25Dirty = true;
    /** The listing the dense index's last successful reload or delta consumed; null: unaccounted for. */
    private ChunkTableListing denseConsumed;
    /** As {@link #denseConsumed}, for the BM25 index. */
    private ChunkTableListing bm25Consumed;
    private String lastConnectorFingerprint;
    private boolean connectorsDirty = true;

    SharedTablesCatchUp( final StandbyCatchUp.Deps deps, final CatchUpSteps steps ) {
        this.deps = deps;
        this.steps = steps;
    }

    /**
     * Reloads the chunk indexes on the first run and whenever the shared chunk tables changed. A reload owed stays
     * owed until the index reports it succeeded (an index left empty by a successful reload, say with embeddings only
     * for another model, is not reloaded again). The tables are listed first, so each successful reload records what
     * it consumed.
     *
     * @return whether a reload was attempted
     */
    boolean catchUpChunks() {
        if ( deps.chunkFingerprint() == null ) {
            return false;
        }
        deps.chunkFingerprint().read().ifPresent( this::recordChunks );
        if ( !denseDirty && !bm25Dirty ) {
            return false;
        }
        LOG.info( "Standby catch-up: reloading the chunk indexes (dense owed: {}, BM25 owed: {})", denseDirty,
                bm25Dirty );
        final ChunkTableListing before = deps.chunkFingerprint().listing().orElse( null );
        if ( denseDirty ) {
            denseDirty = !reloadDense( before );
        }
        if ( bm25Dirty ) {
            bm25Dirty = !reloadBm25( before );
        }
        LOG.info( "Standby catch-up: chunk indexes reloaded (dense still owed: {}, BM25 still owed: {})", denseDirty,
                bm25Dirty );
        return true;
    }

    /**
     * Promotion's chunk catch-up, with the old active no longer writing: each index whose last successful reload
     * (or delta) is on record gets only the chunks changed since; any other reloads in full.
     *
     * @return whether either index was reloaded or had changes applied
     */
    boolean catchUpChunksAtPromotion() {
        if ( deps.chunkFingerprint() == null ) {
            return false;
        }
        deps.chunkFingerprint().read().ifPresent( this::recordChunks );
        final ChunkTableListing now = deps.chunkFingerprint().listing().orElse( null );
        final Outcome dense = catchUpAtPromotion( new ChunkIndex<>( DENSE, deps.denseIndex(),
                RefreshableChunkVectorIndex::reload, RefreshableChunkVectorIndex::applyDelta ), denseConsumed, now );
        denseDirty = !dense.current();
        denseConsumed = dense.consumed();
        final Outcome bm25 = catchUpAtPromotion( new ChunkIndex<>( BM25, deps.bm25Index(),
                LuceneBm25ChunkIndex::reload, LuceneBm25ChunkIndex::applyDelta ), bm25Consumed, now );
        bm25Dirty = !bm25.current();
        bm25Consumed = bm25.consumed();
        return dense.worked() || bm25.worked();
    }

    /**
     * One index's state after promotion's catch-up.
     *
     * @param current  the index is current (or not wired)
     * @param consumed what it now reflects; null: unaccounted for
     * @param worked   a reload ran, or changes were applied
     */
    private record Outcome( boolean current, ChunkTableListing consumed, boolean worked ) { }

    private < T > Outcome catchUpAtPromotion( final ChunkIndex< T > idx, final ChunkTableListing consumed,
                                              final ChunkTableListing now ) {
        if ( idx.index() == null ) {
            return new Outcome( true, null, false );
        }
        final String fallback = whyReloadInFull( consumed, now );
        if ( fallback == null ) {
            final Set< UUID > changed = now.changedSince( consumed );
            if ( changed.size() <= MAX_DELTA ) {
                if ( steps.step( idx.name() + " chunk index catch-up", idx.index(),
                        i -> idx.delta().test( i, changed ) ) ) {
                    LOG.info( "Promotion: the {} chunk index is current after applying {} changed chunk(s); no reload",
                            idx.name(), changed.size() );
                    return new Outcome( true, now, !changed.isEmpty() );
                }
                // Whatever the failed delta left staged, the index is unaccounted for until a reload succeeds.
                return reloadInFull( idx, now, "applying the " + changed.size() + " changed chunk(s) failed", null );
            }
            return reloadInFull( idx, now, changed.size() + " chunks changed (more than " + MAX_DELTA + ")", consumed );
        }
        return reloadInFull( idx, now, fallback, consumed );
    }

    /** Why the promotion cannot catch {@code consumed} up to {@code now} in place; null when it can. */
    private static String whyReloadInFull( final ChunkTableListing consumed, final ChunkTableListing now ) {
        if ( now == null ) {
            return "the chunk tables could not be listed";
        }
        return consumed == null ? "its last reload failed, or none is on record" : null;
    }

    private < T > Outcome reloadInFull( final ChunkIndex< T > idx, final ChunkTableListing now, final String why,
                                        final ChunkTableListing consumed ) {
        LOG.info( "Promotion: reloading the {} chunk index in full: {}", idx.name(), why );
        final boolean[] attempted = { false };
        final boolean ok = steps.step( idx.name() + " chunk index reload", idx.index(), i -> {
            attempted[ 0 ] = true;
            return idx.reload().run( i );
        } );
        if ( ok ) {
            return new Outcome( true, now, true );
        }
        return new Outcome( false, attempted[ 0 ] ? null : consumed, attempted[ 0 ] );
    }

    private boolean reloadDense( final ChunkTableListing before ) {
        return steps.step( "dense chunk index reload", deps.denseIndex(), idx -> {
            denseConsumed = null;               // unaccounted for until this reload is known to have succeeded
            final boolean ok = idx.reload();
            denseConsumed = ok ? before : null;
            return ok;
        } );
    }

    private boolean reloadBm25( final ChunkTableListing before ) {
        return steps.step( "BM25 chunk index reload", deps.bm25Index(), idx -> {
            bm25Consumed = null;
            final boolean ok = idx.reload();
            bm25Consumed = ok ? before : null;
            return ok;
        } );
    }

    /** Owes both reloads when the chunk tables moved since the last reading. */
    private void recordChunks( final String fingerprint ) {
        final boolean moved = lastChunkFingerprint != null && !lastChunkFingerprint.equals( fingerprint );
        denseDirty |= moved;
        bm25Dirty |= moved;
        lastChunkFingerprint = fingerprint;
    }

    /** Rebuilds the connector registry on the first run, then only when the settings changed (or a rebuild is owed). */
    void catchUpConnectors() {
        if ( deps.connectorConfig() == null || deps.connectorFingerprint() == null ) {
            return;
        }
        final Optional< String > now = deps.connectorFingerprint().read();
        if ( now.isPresent() ) {
            connectorsDirty |= lastConnectorFingerprint != null && !lastConnectorFingerprint.equals( now.get() );
            lastConnectorFingerprint = now.get();
        }
        if ( connectorsDirty ) {
            connectorsDirty = !steps.step( "connector rebuild", deps.connectorConfig(), c -> {
                c.rebuild();
                return true;
            } );
        }
    }
}
