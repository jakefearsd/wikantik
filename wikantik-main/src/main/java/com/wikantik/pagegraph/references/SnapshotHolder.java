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
package com.wikantik.pagegraph.references;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Owns the lazily created {@link ReferenceSnapshotStore} of a {@link DefaultReferenceManager}, together with the two
 * pieces of state that decide how it behaves: the minimum spacing between writes, and whether the manager has been
 * destroyed (after which a store still loads but never writes).
 * <p>
 * Split out of the manager. The creation race and the destroy are guarded by the manager's own monitor, passed in as
 * {@code lock}: a store created after {@link #destroy} is created closed, exactly as when this lived in the manager.
 */
final class SnapshotHolder {

    private final Object lock;
    private final Supplier< String > workDir;
    private final Supplier< ReferenceSnapshotStore.Snapshot > source;

    private volatile ReferenceSnapshotStore store;
    private volatile long intervalNanos;
    /** Set by {@link #destroy}: later updates still change the index but no longer write it to disk. */
    private volatile boolean destroyed;

    /**
     * @param lock      the manager's monitor
     * @param workDir   the engine's work directory, read when a store is first needed, not at construction
     * @param source    the copy of the index the store serialises
     * @param intervalMillis the initial minimum spacing between runtime writes
     */
    SnapshotHolder( final Object lock, final Supplier< String > workDir,
                    final Supplier< ReferenceSnapshotStore.Snapshot > source, final long intervalMillis ) {
        this.lock = lock;
        this.workDir = workDir;
        this.source = source;
        this.intervalNanos = TimeUnit.MILLISECONDS.toNanos( intervalMillis );
    }

    /** Created on first use, so the engine's work directory is read when a snapshot is first needed, not at construction. */
    ReferenceSnapshotStore store() {
        ReferenceSnapshotStore current = store;
        if ( current == null ) {
            synchronized ( lock ) {
                current = store;
                if ( current == null ) {
                    current = new ReferenceSnapshotStore( Path.of( workDir.get() ), intervalNanos, source );
                    if ( destroyed ) { // created after shutdown (a rebuild still running): it still loads, never writes
                        current.close(); // nothing pending and no other thread has it: returns at once without writing
                    }
                    store = current;
                }
            }
        }
        return current;
    }

    /** Writes of the whole database so far (0 before the store exists). */
    int writeCount() {
        final ReferenceSnapshotStore current = store;
        return current == null ? 0 : current.writeCount();
    }

    /** Asks for a debounced write of the database; called without the manager's monitor held. */
    void requestSave() {
        if ( !destroyed ) {
            store().requestSave();
        }
    }

    /** Sets the minimum spacing between runtime writes (0 writes on every update). */
    void setIntervalMillis( final long millis ) {
        intervalNanos = TimeUnit.MILLISECONDS.toNanos( millis );
        final ReferenceSnapshotStore current = store;
        if ( current != null ) { // otherwise the store picks the interval up when it is created
            current.setIntervalNanos( intervalNanos );
        }
    }

    /** Flushes a pending write and stops later ones. */
    void destroy() {
        final ReferenceSnapshotStore current;
        synchronized ( lock ) { // with store(): a store created after this is created closed
            destroyed = true;
            current = store;
        }
        if ( current != null ) { // never written to: nothing pending
            current.close();
        }
    }
}
