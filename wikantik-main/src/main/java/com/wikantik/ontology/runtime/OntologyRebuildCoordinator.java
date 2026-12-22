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
package com.wikantik.ontology.runtime;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import com.wikantik.ontology.OntologyModelManager;
import com.wikantik.ontology.projection.PageRecord;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Coordinates asynchronous full rebuilds of the materialized ontology, mirroring
 * {@link com.wikantik.admin.ContentIndexRebuildService}'s state/conflict/disabled semantics.
 * Delegates the actual projection to the pure {@link com.wikantik.ontology.OntologyRebuildService}.
 * Collaborators are injected (no WikiEngine#getManager) so this is ArchUnit-neutral
 * and unit-testable with in-memory data.
 */
public final class OntologyRebuildCoordinator {

    private static final Logger LOG = LogManager.getLogger( OntologyRebuildCoordinator.class );

    /** Busy state shared by rebuild and compaction; anything but {@code IDLE} refuses a new trigger. */
    public enum State { IDLE, STARTING, RUNNING, COMPACTING }

    public static final class ConflictException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public ConflictException( final String msg ) { super( msg ); }
    }

    public static final class DisabledException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public DisabledException() { super( "ontology rebuild disabled by configuration" ); }
    }

    private final OntologyModelManager manager;
    private final Supplier< List< PageRecord > > pageSource;
    private final boolean enabled;
    private final com.wikantik.ontology.OntologyRebuildService materializer =
            new com.wikantik.ontology.OntologyRebuildService();

    private final java.util.List< Runnable > rebuildCompleteHooks =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Role gate for the completion hooks (they write shared state); {@code Ha::mayWrite} in production. */
    private volatile BooleanSupplier hooksMayRun = () -> true;
    /** A finished rebuild whose hooks have not run yet; whoever clears it ({@link #runHooksIfPending}) runs them. */
    private final java.util.concurrent.atomic.AtomicBoolean hooksPending = new java.util.concurrent.atomic.AtomicBoolean();

    private final AtomicReference< State > state = new AtomicReference<>( State.IDLE );
    private volatile long graphCount = -1;
    private volatile String lastError;

    private volatile long lastCompactionAt = -1;
    private volatile long lastCompactionSizeBeforeBytes = -1;
    private volatile long lastCompactionSizeAfterBytes = -1;
    private volatile String lastCompactionError;

    public OntologyRebuildCoordinator( final OntologyModelManager manager,
                                       final Supplier< List< PageRecord > > pageSource,
                                       final boolean enabled ) {
        this.manager = manager;
        this.pageSource = pageSource;
        this.enabled = enabled;
    }

    /**
     * Starts a full rebuild on a daemon thread and returns the status as of the {@code STARTING} transition.
     *
     * @throws DisabledException if the ontology is disabled by configuration
     * @throws ConflictException if a rebuild or compaction is already running
     */
    public synchronized OntologyRebuildStatus triggerRebuild() {
        if ( !enabled ) {
            throw new DisabledException();
        }
        if ( !state.compareAndSet( State.IDLE, State.STARTING ) ) {
            throw new ConflictException( "ontology rebuild already in state " + state.get() );
        }
        // Capture the snapshot at the STARTING transition, before the daemon thread can
        // advance state to RUNNING — otherwise the returned status races the worker.
        final OntologyRebuildStatus snap = status();
        final Thread t = new Thread( this::runRebuild, "wikantik-ontology-rebuild" );
        t.setDaemon( true );
        t.start();
        return snap;
    }

    /**
     * Triggers an asynchronous TDB2 compaction — reclaims the dead space left by copy-on-write
     * B+Tree generations that a rebuild/incremental-sync churn never frees on its own. Shares the
     * {@link #state} busy guard with {@link #triggerRebuild()} rather than a separate lock: the two
     * are both heavy I/O operations against the same {@link OntologyModelManager}, so they must be
     * mutually exclusive, and reusing the existing CAS + already-running guard is simpler and no
     * less correct than a second one. Safe to call regardless of backing store —
     * {@link OntologyModelManager#compact()} is a no-op for the in-memory test dataset.
     */
    public synchronized OntologyRebuildStatus triggerCompaction() {
        if ( !enabled ) {
            throw new DisabledException();
        }
        if ( !state.compareAndSet( State.IDLE, State.COMPACTING ) ) {
            throw new ConflictException( "ontology compaction already in state " + state.get() );
        }
        // Capture the snapshot at the COMPACTING transition, before the daemon thread finishes —
        // otherwise the returned status races the worker (mirrors triggerRebuild()).
        final OntologyRebuildStatus snap = status();
        final Thread t = new Thread( this::runCompaction, "wikantik-ontology-compact" );
        t.setDaemon( true );
        t.start();
        return snap;
    }

    private void runCompaction() {
        try {
            final long before = manager.tdb2SizeBytes();
            manager.compact();
            final long after = manager.tdb2SizeBytes();
            lastCompactionSizeBeforeBytes = before;
            lastCompactionSizeAfterBytes = after;
            lastCompactionAt = System.currentTimeMillis();
            lastCompactionError = null;
            LOG.info( "ontology compaction complete: {} -> {} bytes ({} freed)",
                    before, after, before - after );
        } catch ( final RuntimeException e ) {
            lastCompactionError = e.getMessage();
            LOG.warn( "ontology compaction failed: {}", e.getMessage(), e );
        } finally {
            state.set( State.IDLE );
        }
    }

    /** Immutable snapshot of the compactor's state — separate from {@link #status()} (see
     *  {@link OntologyCompactionStatus} for why). */
    public OntologyCompactionStatus compactionStatus() {
        return new OntologyCompactionStatus( state.get().name(), lastCompactionAt,
                lastCompactionSizeBeforeBytes, lastCompactionSizeAfterBytes, lastCompactionError );
    }

    /** Registers a callback invoked (on the rebuild thread) after each successful full rebuild, or at promotion when
     *  the rebuild finished on a standby ({@link #runHooksIfPending}). Hook exceptions are caught and logged — they can never fail the rebuild. */
    public void onRebuildComplete( final Runnable hook ) {
        rebuildCompleteHooks.add( hook );
    }

    /** Installs the role gate for the completion hooks; the default always allows. */
    public void setHooksMayRun( final BooleanSupplier mayRun ) {
        this.hooksMayRun = java.util.Objects.requireNonNull( mayRun, "mayRun" );
    }

    /** True when a rebuild finished while the hooks were held back and they have not run since. */
    public boolean rebuiltWhileStandby() {
        return hooksPending.get();
    }

    /**
     * Runs the completion hooks if a finished rebuild left them pending, exactly once per rebuild: the rebuild thread
     * and promotion's {@code ontology-hooks} task both call this, and only the caller that clears the flag runs them.
     */
    public void runHooksIfPending() {
        if ( !hooksPending.compareAndSet( true, false ) ) {
            return;
        }
        for ( final Runnable hook : rebuildCompleteHooks ) {
            try {
                hook.run();
            } catch ( final RuntimeException e ) {
                LOG.warn( "post-rebuild hook failed: {}", e.getMessage(), e );
            }
        }
    }

    /** Kicks a rebuild only if the dataset is empty (startup self-heal). Returns true if started. */
    public synchronized boolean rebuildIfEmpty() {
        if ( !enabled ) {
            return false;
        }
        if ( manager.namedGraphCount() > 0 ) {
            return false;
        }
        try {
            triggerRebuild();
            return true;
        } catch ( final ConflictException e ) {
            LOG.warn( "rebuildIfEmpty: rebuild already running: {}", e.getMessage() );
            return false;
        }
    }

    private void runRebuild() {
        state.set( State.RUNNING );
        try {
            final int written = materializer.rebuild( manager, pageSource.get() );
            graphCount = written;
            lastError = null;
            LOG.info( "ontology rebuild complete: {} named graphs", written );
            // Exactly once across promotion: the flag is set BEFORE the guard is read, and promotion opens the guard
            // BEFORE it runs its ontology-hooks task (PromotionTasks.runAll). So either this read sees the guard open,
            // or promotion's task runs after the flag is set; in every interleaving at least one caller finds the flag
            // set, and the compareAndSet in runHooksIfPending lets only one of them run the hooks.
            hooksPending.set( true );
            if ( hooksMayRun.getAsBoolean() ) {
                runHooksIfPending();
            } else {
                LOG.info( "ontology rebuild hooks held back until promotion: the write guard is closed" );
            }
        } catch ( final RuntimeException e ) {
            lastError = e.getMessage();
            LOG.warn( "ontology rebuild failed: {}", e.getMessage(), e );
        } finally {
            state.set( State.IDLE );
        }
    }

    /** The rebuild state, the named-graph count the last rebuild wrote ({@code -1} before any) and its last error. */
    public OntologyRebuildStatus status() {
        return new OntologyRebuildStatus( state.get().name(), enabled, graphCount, lastError );
    }

    /** The materialized (public) model — read access for the public endpoints. */
    public OntologyModelManager modelManager() {
        return manager;
    }

    /** When the store was last compacted (persisted across restarts); empty = never/unknown, i.e. overdue. */
    public java.util.Optional< java.time.Instant > lastCompactedAt() {
        return manager.lastCompactedAt();
    }
}
