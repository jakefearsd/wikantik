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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The structural area of {@link StandbyCatchUp}: the structural index rebuild (owed once pages changed) and the Page
 * Graph cache drop after it, and the settling of a rebuild left to the deferred {@code structural-index-persist}
 * promotion task.
 *
 * <p><b>Locking:</b> no lock of its own; its state is guarded by the monitor of the owning {@link StandbyCatchUp},
 * which is its only caller.</p>
 */
final class StructureCatchUp {

    private static final Logger LOG = LogManager.getLogger( StandbyCatchUp.class );

    private final StandbyCatchUp.Deps deps;
    private final CatchUpSteps steps;
    private boolean dirty;

    StructureCatchUp( final StandbyCatchUp.Deps deps, final CatchUpSteps steps ) {
        this.deps = deps;
        this.steps = steps;
    }

    /** Pages changed: a rebuild is owed. */
    void owe() {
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
     * Settles a rebuild left owed for the deferred persist: when that rebuilt the index (and left it healthy) only the
     * Page Graph cache is dropped; otherwise (it failed, or left the index DEGRADED) the index is rebuilt here, so it
     * never stays stale. Whatever fails stays owed. A no-op when nothing is owed.
     */
    void settleDeferred( final boolean rebuiltByPromotion ) {
        if ( !dirty ) {
            return;
        }
        if ( rebuiltByPromotion && healthy() ) {
            dirty = !dropPageGraphCache();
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
        return steps.step( "structural index rebuild", deps.structuralIndex(), index -> {
            index.rebuild();
            return index.health().status() != IndexHealth.Status.DEGRADED;
        } ) && dropPageGraphCache();
    }

    private boolean dropPageGraphCache() {
        return steps.step( "Page Graph cache drop", deps.pageGraph(), graph -> {
            graph.invalidateCache();
            return true;
        } );
    }
}
