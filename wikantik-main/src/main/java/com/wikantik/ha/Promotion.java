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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Turns a standby that won the lease into the active container (design C7). The steps, in this fixed order: a final
 * catch-up with the guard still closed (skipped when the engine handed none over; its chunk-index reloads run beside
 * its page work and both finish before it returns); open the write guard; run the deferred boot writes (the ontology
 * hooks' exactly-once argument needs the guard open first); settle the structural index; allow the active-only jobs;
 * mark active, so readiness turns 200; then log {@code ha.promoted}.
 * <p>
 * When the deferred {@value PromotionTasks#STRUCTURAL_INDEX_PERSIST} task is registered it writes the structural
 * rows with the guard open, so the final catch-up skips its own full rebuild: the catch-up re-indexes the few pages
 * changed since the standby's last rebuild in place and vouches for the index, and the task then writes the rows from
 * it without re-parsing the corpus (a full rebuild when nothing was vouched for). The settle step then drops the Page
 * Graph cache, or rebuilds the index itself when that task failed. The final catch-up does not
 * reload a chunk index whose last successful reload consumed the current tables (O5 step 1).
 * <p>
 * It runs on its own {@code wikantik-ha-promotion} thread, one per acquisition, so the {@code wikantik-ha} thread
 * keeps renewing the lease while the structural index re-parses the corpus. A failing step is logged by name and
 * never stops the ones after it: a container must not sit in {@link HaRole#PROMOTING} while it holds the lease.
 * When the lease is lost meanwhile the remaining steps are skipped; leaving the JVM is the runtime's job, not this
 * class's.
 */
public final class Promotion implements RoleListener {

    private static final Logger LOG = LogManager.getLogger( Promotion.class );
    /** A promotion slower than this logs a WARN (design C7's 10 s target). */
    private static final long TARGET_NANOS = Duration.ofSeconds( 10 ).toNanos();

    private final RoleMachine machine;
    private final StandbyCatchUp catchUp;
    private final PromotionTasks tasks;
    private final HaRuntime runtime;
    private final MonotonicClock clock;
    private volatile Thread inFlight;
    private volatile boolean leaseLost;
    private volatile boolean stopped;

    /**
     * @param catchUp the standby catch-up whose final pass runs first; null skips that step
     */
    public Promotion( final RoleMachine machine, final StandbyCatchUp catchUp, final PromotionTasks tasks,
                      final HaRuntime runtime, final MonotonicClock clock ) {
        this.machine = machine;
        this.catchUp = catchUp;
        this.tasks = tasks;
        this.runtime = runtime;
        this.clock = clock;
    }

    /**
     * The promotion of a lease-mode runtime: its machine, catch-up (if one was handed over) and deferred writes.
     *
     * @throws IllegalStateException in single mode, which never promotes
     */
    public static Promotion forRuntime( final HaRuntime runtime ) {
        if ( !runtime.leaseMode() ) {
            throw new IllegalStateException( "Promotion exists only in lease mode" );
        }
        return new Promotion( runtime.machine(), runtime.catchUp().orElse( null ), runtime.promotionTasks(), runtime,
                MonotonicClock.SYSTEM );
    }

    /** Called on the {@code wikantik-ha} thread; starts the promotion on its own thread and returns at once. */
    @Override
    public void acquired( final long epoch, final TakeoverKind kind ) {
        leaseLost = false;
        final Thread t = new Thread( () -> promote( epoch, kind ), "wikantik-ha-promotion" );
        t.setDaemon( true );
        inFlight = t;
        t.start();
    }

    /** Stops an in-flight promotion after its current step. The runtime's forwarding listener exits the JVM. */
    @Override
    public void leaseLost() {
        leaseLost = true;
        if ( inFlight != null && inFlight.isAlive() ) {
            LOG.info( "Lease lost while promoting (epoch {}); the remaining promotion steps are skipped",
                    machine.epoch() );
        }
    }

    /**
     * The engine is shutting down: the remaining steps are skipped, and the running one is waited for up to {@code max}
     * (WARN when it is still running). The thread is never interrupted: a step cut short mid-write (a Lucene index, a
     * TDB2 dataset) would do more harm than one that finishes.
     */
    void stop( final Duration max ) {
        stopped = true;
        final Thread t = inFlight;
        if ( t == null || !t.isAlive() ) {
            return;
        }
        try {
            t.join( Math.max( 1L, max.toMillis() ) );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while waiting for the promotion at epoch {} to stop", machine.epoch() );
        }
        if ( t.isAlive() ) {
            LOG.warn( "Promotion at epoch {} still running {} ms after shutdown asked it to stop; its current step "
                    + "goes on, the rest are skipped", machine.epoch(), max.toMillis() );
        }
    }

    /** Waits up to {@code max} for the last promotion thread to end; for tests. */
    void awaitFinished( final Duration max ) throws InterruptedException {
        final Thread t = inFlight;
        if ( t != null ) {
            t.join( max.toMillis() );
            if ( t.isAlive() ) {
                throw new IllegalStateException( "Promotion still running after " + max );
            }
        }
    }

    /** Writes by this container start when the guard opens, so a version older than that moment is not ours to flag. */
    private void openGuard() {
        StaleWriteDetector.promotedAt( System.currentTimeMillis() );
        machine.openForWrites();
    }

    private void promote( final long epoch, final TakeoverKind kind ) {
        try {
            final long start = clock.nanoTime();
            LOG.info( "Promoting at epoch {} ({})", epoch, kind );
            final boolean structureLater = catchUp != null && tasks.has( PromotionTasks.STRUCTURAL_INDEX_PERSIST );
            final AtomicReference< Set< String > > failedTasks = new AtomicReference<>();
            final boolean reachedActive = catchUp( structureLater )
                    && step( "open the write guard", this::openGuard )
                    && step( "deferred writes", () -> failedTasks.set( tasks.runAll() ) )
                    && settleStructure( structureLater, failedTasks.get() )
                    && step( "active-only jobs", () -> runtime.setActiveJobsAllowed( true ) )
                    && markActive();
            if ( !reachedActive ) {
                return;
            }
            final long elapsed = clock.nanoTime() - start;
            HaEvents.promoted( machine.holder(), epoch, kind, elapsed );
            if ( elapsed > TARGET_NANOS ) {
                LOG.warn( "promotion took {} ms (target 10 s)", Duration.ofNanos( elapsed ).toMillis() );
            }
        } catch ( final Throwable t ) {
            // LOG.error justified: the last line of the promotion thread; nothing above it would report the failure
            LOG.error( "Promotion at epoch {} failed outside its steps: {}", epoch, t.getMessage(), t );
        }
    }

    private boolean catchUp( final boolean structureLater ) {
        return catchUp == null || step( "final catch-up", () -> catchUp.runFinal( structureLater ) );
    }

    /**
     * After the deferred writes: tells the catch-up whether the structural persist rebuilt the index. Null
     * {@code failedTasks} (the deferred writes threw an {@code Error}) counts as that task having failed.
     */
    private boolean settleStructure( final boolean structureLater, final Set< String > failedTasks ) {
        if ( !structureLater ) {
            return true;
        }
        final boolean rebuilt = failedTasks != null && !failedTasks.contains( PromotionTasks.STRUCTURAL_INDEX_PERSIST );
        return step( "structural index settle", () -> catchUp.settleDeferredStructure( rebuilt ) );
    }

    private boolean markActive() {
        try {
            machine.markActive();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Promotion step 'mark active' failed: {}", e.getMessage(), e );
        }
        if ( machine.role() != HaRole.ACTIVE ) {
            LOG.info( "Promotion stopped at 'mark active': role is {} (epoch {})", machine.role(), machine.epoch() );
            return false;
        }
        return true;
    }

    private static void runLogged( final String name, final Runnable body ) {
        try {
            body.run();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Promotion step '{}' failed; promotion goes on: {}", name, e.getMessage(), e );
        } catch ( final Error e ) {
            // LOG.error justified: an Error mid-promotion; the remaining steps still run so the container goes active
            LOG.error( "Promotion step '{}' failed with an error; promotion goes on: {}", name, e.getMessage(), e );
        }
    }

    /**
     * Runs one step through {@link RoleMachine#runPromotionStep} (it does not start once the container began stopping,
     * and the lease is never handed back while it runs); a failure is logged with the step's name and the next step still
     * runs (an {@code Error} too, at ERROR: the container must not stay promoting while it holds the lease).
     *
     * @return whether promotion goes on: the role is still PROMOTING and the lease was not lost
     */
    private boolean step( final String name, final Runnable body ) {
        final boolean ran = machine.runPromotionStep( () -> runLogged( name, body ) );
        final HaRole role = machine.role();
        if ( !ran || leaseLost || stopped || role != HaRole.PROMOTING ) {
            LOG.info( "Promotion stopped after '{}': role is {} (epoch {})", name, role, machine.epoch() );
            return false;
        }
        return true;
    }
}
