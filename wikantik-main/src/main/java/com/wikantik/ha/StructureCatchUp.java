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

import com.wikantik.api.pagegraph.IndexHealth;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.livevalues.LiveValuesStructuralIndexService;
import com.wikantik.pagegraph.spine.DefaultStructuralIndexService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Set;
import java.util.TreeSet;

/**
 * The structural area of {@link StandbyCatchUp}: the structural index rebuild (owed once pages changed) and the Page
 * Graph cache drop after it, and the settling of a rebuild left to the deferred {@code structural-index-persist}
 * promotion task.
 *
 * <p><b>What the index is known to cover.</b> The catch-up's page listing is the change signal it trusts for every
 * area. The pages changed, added and deleted since the index's last successful full rebuild are kept here
 * ({@link #owe}); a successful rebuild reads the store after the listing that preceded it, so it clears them. The
 * set is known once a baseline listing exists that the index is no older than: the boot listing (taken before any
 * index read the store) or a saved one (older still), or the listing before the first successful rebuild run here.</p>
 *
 * <p><b>Promotion</b> ({@link #prepareDeferred}): when that set is known and small, its pages are re-indexed in place
 * (memory only: the write guard is still closed) and the index is vouched for, so the deferred persist writes the rows
 * from the projection instead of re-parsing the corpus. Otherwise nothing is vouched and the deferred persist
 * rebuilds in full, as before.</p>
 *
 * <p><b>Locking:</b> no lock of its own; its state is guarded by the monitor of the owning {@link StandbyCatchUp},
 * which is its only caller.</p>
 */
final class StructureCatchUp {

    private static final Logger LOG = LogManager.getLogger( StandbyCatchUp.class );

    /** The most changed pages promotion re-indexes in place; more leave the full rebuild to the deferred persist. */
    static final int MAX_PAGES_IN_PLACE = 25;

    private final StandbyCatchUp.Deps deps;
    private final CatchUpSteps steps;
    private boolean dirty;
    /** Whether {@link #changed} and {@link #deleted} are known to hold every page the index may not reflect. */
    private boolean changeSetKnown;
    /** Pages changed or added since the last successful full rebuild. */
    private final Set< String > changed = new TreeSet<>();
    /** Pages deleted since the last successful full rebuild. */
    private final Set< String > deleted = new TreeSet<>();

    /**
     * @param baselined the catch-up starts from a listing the index is no older than (see the class comment)
     */
    StructureCatchUp( final StandbyCatchUp.Deps deps, final CatchUpSteps steps, final boolean baselined ) {
        this.deps = deps;
        this.steps = steps;
        this.changeSetKnown = baselined;
    }

    /** Pages changed: a rebuild is owed, and they join the change set. */
    void owe( final PageListingSnapshot.Diff diff ) {
        for ( final String page : diff.changed() ) {
            changed.add( page );
            deleted.remove( page );
        }
        for ( final String page : diff.added() ) {
            changed.add( page );
            deleted.remove( page );
        }
        for ( final String page : diff.deleted() ) {
            deleted.add( page );
            changed.remove( page );
        }
        dirty = true;
    }

    boolean owed() {
        return dirty;
    }

    /** Rebuilds when owed; a failed rebuild stays owed. */
    void rebuildIfOwed() {
        if ( dirty ) {
            dirty = !rebuild();
        }
    }

    /**
     * Promotion's final pass, before the deferred persist: when every page the index may not reflect is known
     * ({@code listed}: this pass listed the store) and there are at most {@link #MAX_PAGES_IN_PLACE}, re-indexes each
     * in place and vouches for the index, so the persist writes from it without re-parsing. Anything else leaves the
     * full rebuild to the persist, and so does {@code owedPagesRemain}: a page whose external change could not be
     * processed may still read as its old text, which a vouch would freeze into the new active's index. A no-op for
     * an index that is not a {@link DefaultStructuralIndexService}.
     */
    void prepareDeferred( final boolean listed, final boolean owedPagesRemain ) {
        final DefaultStructuralIndexService index = defaultIndex();
        if ( index == null ) {
            return;
        }
        final String why = whyNotInPlace( listed, owedPagesRemain );
        if ( why != null ) {
            LOG.info( "Promotion: the structural index is rebuilt in full by the deferred persist: {}", why );
            return;
        }
        for ( final String page : changed ) {
            if ( !steps.step( "structural re-index of " + page, index, i -> i.refreshPage( page ) ) ) {
                return;     // the index is not known to be current: the persist rebuilds in full
            }
        }
        for ( final String page : deleted ) {
            if ( !steps.step( "structural drop of " + page, index, i -> i.dropPage( page ) ) ) {
                return;
            }
        }
        if ( steps.step( "structural index vouch", index, DefaultStructuralIndexService::vouchProjection ) ) {
            LOG.info( "Promotion: the structural index is current after re-indexing {} page(s) and dropping {}; the "
                    + "deferred persist writes its rows without a rebuild", changed.size(), deleted.size() );
        }
    }

    private String whyNotInPlace( final boolean listed, final boolean owedPagesRemain ) {
        if ( !listed ) {
            return "this pass could not list the page store";
        }
        if ( owedPagesRemain ) {
            return "external changes still owed";
        }
        if ( !changeSetKnown ) {
            return "the pages changed since its last rebuild are not known";
        }
        final int pages = changed.size() + deleted.size();
        return pages > MAX_PAGES_IN_PLACE ? pages + " pages changed (more than " + MAX_PAGES_IN_PLACE + ")" : null;
    }

    private DefaultStructuralIndexService defaultIndex() {
        return deps.structuralIndex() == null ? null
                : LiveValuesStructuralIndexService.unwrap( deps.structuralIndex() )
                        instanceof DefaultStructuralIndexService d ? d : null;
    }

    /**
     * Settles a rebuild left owed for the deferred persist: when that rebuilt (or persisted) the index and left it
     * healthy only the Page Graph cache is dropped; otherwise (it failed, or left the index DEGRADED) the index is
     * rebuilt here, so it never stays stale. Whatever fails stays owed. A no-op when nothing is owed.
     */
    void settleDeferred( final boolean rebuiltByPromotion ) {
        if ( !dirty ) {
            return;
        }
        if ( rebuiltByPromotion && healthy() ) {
            dirty = !dropPageGraphCache();
            if ( !dirty ) {
                covered();
            }
            return;
        }
        LOG.warn( "Standby catch-up: the deferred structural rebuild {}; rebuilding the structural index now",
                rebuiltByPromotion ? "left the index degraded" : "failed" );
        dirty = !rebuild();
    }

    private boolean healthy() {
        final StructuralIndexService index = deps.structuralIndex();
        return index == null || index.health().status() != IndexHealth.Status.DEGRADED;
    }

    /** The structural rebuild (a DEGRADED index counts as failed), then the Page Graph cache drop. */
    private boolean rebuild() {
        final boolean rebuilt = steps.step( "structural index rebuild", deps.structuralIndex(), index -> {
            index.rebuild();
            return index.health().status() != IndexHealth.Status.DEGRADED;
        } );
        if ( rebuilt ) {
            covered();
        }
        return rebuilt && dropPageGraphCache();
    }

    /** The index reflects the store as of the last listing: the change set starts afresh, and is known. */
    private void covered() {
        changed.clear();
        deleted.clear();
        changeSetKnown = true;
    }

    private boolean dropPageGraphCache() {
        return steps.step( "Page Graph cache drop", deps.pageGraph(), graph -> {
            graph.invalidateCache();
            return true;
        } );
    }
}
