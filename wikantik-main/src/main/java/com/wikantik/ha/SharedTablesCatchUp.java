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

/**
 * The shared-table areas of {@link StandbyCatchUp}: the chunk indexes (reloaded when the shared chunk tables change)
 * and the connector registry (rebuilt when the shared connector settings change). Both reload once on the first run:
 * boot loaded them before this container's first pass, and the active container may have changed the shared rows
 * since.
 *
 * <p><b>Locking:</b> no lock of its own. Its state is guarded by the monitor of the owning {@link StandbyCatchUp},
 * whose synchronized passes are the only callers; nothing here calls back into the catch-up. Promotion's final pass
 * ({@link StandbyCatchUp#runFinal}) runs {@link #catchUpChunks} on its own thread while the monitor holder runs
 * {@link #catchUpConnectors}: the two touch disjoint fields, the thread is started and joined by the monitor holder
 * (which gives the happens-before edges both ways), and no other pass can start meanwhile.</p>
 */
final class SharedTablesCatchUp {

    private static final Logger LOG = LogManager.getLogger( StandbyCatchUp.class );

    private final StandbyCatchUp.Deps deps;
    private final CatchUpSteps steps;
    private String lastChunkFingerprint;
    private boolean denseDirty = true;
    private boolean bm25Dirty = true;
    private String lastConnectorFingerprint;
    private boolean connectorsDirty = true;

    SharedTablesCatchUp( final StandbyCatchUp.Deps deps, final CatchUpSteps steps ) {
        this.deps = deps;
        this.steps = steps;
    }

    /**
     * Reloads the chunk indexes on the first run and whenever the shared chunk tables changed. A reload owed stays
     * owed until the index reports it succeeded (an index left empty by a successful reload, say with embeddings only
     * for another model, is not reloaded again).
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
        if ( denseDirty ) {
            denseDirty = !steps.step( "dense chunk index reload", deps.denseIndex(),
                    RefreshableChunkVectorIndex::reload );
        }
        if ( bm25Dirty ) {
            bm25Dirty = !steps.step( "BM25 chunk index reload", deps.bm25Index(), LuceneBm25ChunkIndex::reload );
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
