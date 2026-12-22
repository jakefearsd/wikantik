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

import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * The planned handover (design C7): the active container drains, closes its co-editing sessions, flushes the audit
 * queue, releases the lease and (for a step-down) exits, so the standby sees {@code released} and takes over at once
 * as a planned takeover. The steps, in this fixed order:
 * <ol>
 *   <li>{@link RoleMachine#withdrawReadiness()}: readiness answers {@code 503 draining} while the role stays ACTIVE,
 *       so writes are still served; then the readiness grace ({@code wikantik.ha.drain.readinessGraceMillis}), long
 *       enough for the proxy to stop routing here, so no request it still sends is refused (stage E, item 7). The
 *       container holds the lease throughout: one writer. A lease lost during the grace ends the handover
 *       ({@link Outcome#LEASE_LOST}); an interrupt ends the grace (WARN).</li>
 *   <li>{@link RoleMachine#beginDrain()}: the role filter refuses new writes and co-editing requests, and still
 *       serves reads.</li>
 *   <li>Wait until no request that can write is in flight ({@link InFlightRequests#writes()}: not GET, HEAD or
 *       OPTIONS, or under {@code /api/collab}), bounded by {@code wikantik.ha.drain.seconds} counted from the drain's
 *       start, so the grace and this wait together stay within it (the grace is capped at it; WARN with the count
 *       left). Reads keep being served and are not waited for. The HTTP triggers ({@code /api/health/drain},
 *       {@code /admin/ha/*}) are on the role filter's pass list and never counted, so a drain started by a request
 *       does not wait for itself. If the lease was lost meanwhile (the machine turned EXITING), the handover stops
 *       here with {@link Outcome#LEASE_LOST}: no release, no event, no exit(0); the ticker's exit(3) leaves.</li>
 *   <li>Co-editing: every live session stores its draft markers and every parked pull is answered.</li>
 *   <li>Active-only jobs off.</li>
 *   <li>The audit queue drains (gated on {@code Ha::mayWrite}, so it must run before the release closes the guard).</li>
 *   <li>{@link RoleMachine#release()}: the guard closes, the lease is handed back. A release that is not recorded
 *       (the row no longer names this holder at this epoch, or the database did not answer) is a lost lease: WARN,
 *       {@code ha.lease_lost}, no {@code ha.stepped_down}, {@link Outcome#LEASE_LOST}, and for a step-down
 *       {@code HaExit.exit(3)}.</li>
 *   <li>{@code ha.stepped_down}.</li>
 *   <li>Only if the in-flight wait ended with no write left and the lease was neither lost nor unreleased: the page
 *       listing the indexes reflect is captured just before the release (afterwards the other slot may promote and write
 *       the shared store; the capture adds a listing of the page store to the write pause) and saved after it, for the
 *       next start's catch-up ({@link StandbyCatchUp#saveCurrentListing}), so the takeover is never delayed by the
 *       save. It gets what remains of the drain bound, at most {@code MAX_LISTING_SAVE} (5 s). Residual window: an
 *       active-only job already running when the jobs flag was cleared can store a page between the listing's capture
 *       and its own enqueue; the guard, closed by the release, bounds it. A skipped save leaves the older file, which
 *       is always safe.</li>
 *   <li>For a step-down, {@code HaExit.exit(0)}; a SIGTERM drain returns, as Tomcat is already stopping.</li>
 * </ol>
 * A failing step, an {@code Error} included, is logged by name and never stops the ones after it, and the release,
 * the event and the exit run in a {@code finally}: a container left DRAINING would renew the lease for ever. An
 * interrupt is kept aside while the steps run (so the audit drain's join still waits) and re-asserted at the end. It
 * runs once per container; later calls answer {@link Outcome#ALREADY_DRAINING}.
 */
public final class Drain {

    private static final Logger LOG = LogManager.getLogger( Drain.class );
    private static final long POLL_MILLIS = 50;
    private static final long SLOW_CAPTURE_MILLIS = 2_000;
    /** The most time the page-listing save may take, whatever is left of the drain bound. */
    private static final Duration MAX_LISTING_SAVE = Duration.ofSeconds( 5 );

    /** What a call to {@link #stepDown} did. */
    public enum Outcome { DRAINED, NOT_ACTIVE, HOLD_SET, ALREADY_DRAINING, SINGLE_MODE, LEASE_LOST }

    /**
     * What a drain works on.
     *
     * @param machine the role machine; null in single mode, where nothing drains
     * @param store the lease row, read for the hold
     * @param drain the drain bound: the readiness grace and the wait for in-flight requests together
     * @param readinessGrace how long, after readiness turns 503, writes are still served before the drain refuses
     *        them (so the proxy stops routing here first); capped at {@code drain}
     * @param inFlight the requests that can write still inside the role filter's chain
     *        ({@link InFlightRequests#writes()})
     * @param collab stores the co-editing markers and answers the parked pulls
     * @param jobsOff stops the active-only jobs
     * @param audit drains the audit queue
     * @param listing captures the page listing the indexes reflect (before the release) and returns the saver to run
     *        after it (lease mode, D3.7)
     * @param clock measures the drain bound
     */
    public record Deps( RoleMachine machine, LeaseStore store, Duration drain, Duration readinessGrace,
                        IntSupplier inFlight, Runnable collab, Runnable jobsOff, Runnable audit,
                        Supplier< Consumer< Duration > > listing,
                        MonotonicClock clock ) {

        /** A drain that saves no page listing, with no readiness grace. */
        public Deps( final RoleMachine machine, final LeaseStore store, final Duration drain,
                     final IntSupplier inFlight, final Runnable collab, final Runnable jobsOff, final Runnable audit,
                     final MonotonicClock clock ) {
            this( machine, store, drain, Duration.ZERO, inFlight, collab, jobsOff, audit, () -> budget -> { },
                    clock );
        }

        public Deps {
            Objects.requireNonNull( listing, "listing" );
            Objects.requireNonNull( drain, "drain" );
            Objects.requireNonNull( readinessGrace, "readinessGrace" );
            Objects.requireNonNull( inFlight, "inFlight" );
            Objects.requireNonNull( collab, "collab" );
            Objects.requireNonNull( jobsOff, "jobsOff" );
            Objects.requireNonNull( audit, "audit" );
            Objects.requireNonNull( clock, "clock" );
            if ( machine != null ) {
                Objects.requireNonNull( store, "lease mode needs the lease store" );
            }
        }
    }

    private final Deps deps;
    private final AtomicBoolean started = new AtomicBoolean();
    /** Released when {@link #stepDown} ends, on every exit path of the drain that won {@link #started}. */
    private final CountDownLatch finished = new CountDownLatch( 1 );
    /** An interrupt seen during the sequence (only the one thread that won {@link #started} runs it). */
    private boolean interrupted;
    /** Set by {@link #awaitInFlight}: no request that can write was left when the wait ended. Same thread only. */
    private boolean writesStopped;
    /** The {@link MonotonicClock} reading at the drain's start, from which the drain bound counts. Same thread only. */
    private long drainStartNanos;

    public Drain( final Deps deps ) {
        this.deps = Objects.requireNonNull( deps, "deps" );
    }

    /**
     * The drain of {@code runtime}: its machine, lease store, drain bound and jobs switch, with the in-flight writes
     * of {@link InFlightRequests}. Needs a runtime from {@link HaRuntime#create} (a {@link HaRuntime#forMachine} one
     * has no lease store).
     *
     * @param collab stores the co-editing markers and answers the parked pulls (a no-op when co-editing is not wired)
     * @param audit drains the audit queue (a no-op when audit is not wired)
     */
    public static Drain forRuntime( final HaRuntime runtime, final Runnable collab, final Runnable audit ) {
        return forRuntime( runtime, runtime.leaseStore(), collab, audit );
    }

    /** As {@link #forRuntime(HaRuntime, Runnable, Runnable)} over {@code store}; for tests. */
    static Drain forRuntime( final HaRuntime runtime, final LeaseStore store, final Runnable collab,
                             final Runnable audit ) {
        return new Drain( new Deps( runtime.machine(), store, runtime.config().drain(),
                runtime.config().readinessGrace(), InFlightRequests::writes, collab, () -> runtime.setActiveJobsAllowed( false ), audit,
                () -> runtime.catchUp().map( StandbyCatchUp::captureListingForSave ).orElse( budget -> { } ), MonotonicClock.SYSTEM ) );
    }

    /**
     * Hands the lease over, synchronously; see the class comment for the steps.
     *
     * @param reason {@code step_down} (an operator's request) or {@code sigterm} (the process is stopping)
     * @param exitAfter leave the JVM with {@link HaExit#STEPPED_DOWN} at the end
     * @return {@link Outcome#DRAINED} once the lease was handed back; {@link Outcome#LEASE_LOST} when the lease was
     *         lost while draining or its release was not recorded; otherwise why nothing was done
     */
    public Outcome stepDown( final String reason, final boolean exitAfter ) {
        final RoleMachine machine = deps.machine();
        if ( machine == null ) {
            return Outcome.SINGLE_MODE;
        }
        final Optional< Outcome > refused = refusal( machine );
        if ( refused.isPresent() ) {
            LOG.info( "Not stepping down ({}): {} (role {}, epoch {})", reason, refused.get(), machine.role(),
                    machine.epoch() );
            return refused.get();
        }
        if ( !started.compareAndSet( false, true ) ) {
            return Outcome.ALREADY_DRAINING;
        }
        boolean lost = false;
        boolean released = false;
        String holder = "unknown";
        long epoch = -1;
        try {
            holder = machine.holder();
            epoch = machine.epoch();
            LOG.info( "Stepping down ({}): draining at epoch {}", reason, epoch );
            drainStartNanos = deps.clock().nanoTime();
            step( "withdraw readiness", machine::withdrawReadiness );
            step( "readiness grace", () -> awaitReadinessGrace( machine ) );
            lost = leaseGone( machine, "the readiness grace" );
            if ( !lost ) {
                step( "begin the drain", machine::beginDrain );
                step( "wait for in-flight writes", this::awaitInFlight );
                lost = leaseGone( machine, "the wait" );
            }
            if ( !lost ) {
                step( "close co-editing", deps.collab() );
                step( "active-only jobs off", deps.jobsOff() );
                step( "drain the audit queue", deps.audit() );
                lost = leaseGone( machine, "the audit drain" );
            }
        } finally {
            // Whatever happened above, even an Error: a container left DRAINING would renew the lease for ever.
            try {
                if ( !lost ) {
                    released = finish( machine, holder, epoch, reason, exitAfter, writesStopped );
                }
            } finally {
                if ( interrupted ) {
                    Thread.currentThread().interrupt();
                }
                finished.countDown();
            }
        }
        return lost || !released ? Outcome.LEASE_LOST : Outcome.DRAINED;
    }

    /**
     * Release, {@code ha.stepped_down}, then the exit; each on its own, so a failure never skips the ones after. A
     * release that was not recorded is a lost lease: {@code ha.lease_lost}, no {@code ha.stepped_down}, and a
     * step-down leaves with the lease-lost code (the ticker no longer runs once the machine is EXITING, so it would not
     * exit for us).
     *
     * @return true when the database recorded the release
     */
    private boolean finish( final RoleMachine machine, final String holder, final long epoch, final String reason,
                            final boolean exitAfter, final boolean saveListing ) {
        final boolean[] released = new boolean[ 1 ];
        // Captured before the release: afterwards the other slot may promote and write the shared store.
        final Consumer< Duration >[] saver = newSaverHolder();
        if ( saveListing ) {
            captureListing( saver );
        }
        step( "release the lease", () -> released[ 0 ] = machine.release() );
        if ( !released[ 0 ] ) {
            LOG.warn( "The lease release was not recorded (holder {}, epoch {}); handled as a lost lease: no "
                    + "ha.stepped_down{}", holder, epoch, exitAfter ? ", exit " + HaExit.LEASE_LOST : "" );
            // Exit 3 always comes with ha.lease_lost (SA-38). Only this path logs it: release() already set EXITING,
            // so a later renew that finds the lease taken returns early in RoleMachine.loseLease without the event.
            step( "log ha.lease_lost", () -> HaEvents.leaseLost( holder, epoch ) );
            if ( exitAfter ) {
                step( "exit", () -> HaExit.exit( HaExit.LEASE_LOST ) );
            }
            return false;
        }
        step( "log ha.stepped_down", () -> HaEvents.steppedDown( holder, epoch, reason ) );
        saveListing( saver[ 0 ] );
        if ( exitAfter ) {
            step( "exit", () -> HaExit.exit( HaExit.STEPPED_DOWN ) );
        }
        return true;
    }

    /** Captures the page listing into {@code saver[0]}, timing it: a slow capture lengthens the write pause. */
    private void captureListing( final Consumer< Duration >[] saver ) {
        final long captureStart = deps.clock().nanoTime();
        step( "capture the page listing", () -> saver[ 0 ] = deps.listing().get() );
        final long captureMillis = ( deps.clock().nanoTime() - captureStart ) / 1_000_000L;
        if ( captureMillis > SLOW_CAPTURE_MILLIS ) {
            LOG.warn( "The page listing capture took {} ms, which lengthened the write pause (writes are refused "
                    + "from the drain's start until the lease is released)", captureMillis );
        } else {
            LOG.debug( "The page listing capture took {} ms", captureMillis );
        }
    }

    /**
     * Saves a captured listing within what is left of the drain bound (at most {@code MAX_LISTING_SAVE}); a null
     * {@code saver} means none was captured.
     */
    private void saveListing( final Consumer< Duration > saver ) {
        if ( saver == null ) {
            LOG.warn( "Not saving the page listing: writes may still have been in flight or the capture failed; "
                    + "the older listing stays" );
            return;
        }
        final Duration remaining = deps.drain().minusNanos( deps.clock().nanoTime() - drainStartNanos );
        if ( remaining.isNegative() || remaining.isZero() ) {
            LOG.warn( "Not saving the page listing: the drain bound is used up; the older listing stays" );
            return;
        }
        step( "save the page listing", () -> saver.accept(
                remaining.compareTo( MAX_LISTING_SAVE ) > 0 ? MAX_LISTING_SAVE : remaining ) );
    }

    @SuppressWarnings( "unchecked" )
    private static Consumer< Duration >[] newSaverHolder() {
        return new Consumer[ 1 ];
    }

    /**
     * True when the lease was lost while draining: the role machine turned EXITING (only a lost renew does that
     * before the release). The remaining steps and {@code ha.stepped_down} are skipped; the ticker's exit(3) leaves.
     */
    private static boolean leaseGone( final RoleMachine machine, final String after ) {
        if ( machine.role() != HaRole.EXITING ) {
            return false;
        }
        LOG.warn( "The lease was lost during {} (epoch {}); the handover stops here and the process exits as for a "
                + "lost lease", after, machine.epoch() );
        return true;
    }

    /**
     * Waits for the drain in progress to end ({@link #stepDown} returned, whatever its outcome).
     *
     * @param max the longest to wait
     * @return true when the drain finished within {@code max}, or none was started; false on timeout
     * @throws InterruptedException if the wait is interrupted
     */
    public boolean awaitFinished( final Duration max ) throws InterruptedException {
        return !started.get() || finished.await( max.toNanos(), TimeUnit.NANOSECONDS );
    }

    /**
     * Why {@link #stepDown} would refuse now, without starting anything; empty when it would drain. An endpoint that
     * answers before the drain (and runs it on its own thread) checks this first; {@code stepDown} checks again, so a
     * lost race still answers {@link Outcome#ALREADY_DRAINING}. An unreadable lease row reads as {@link
     * Outcome#HOLD_SET} (logged): releasing with a hold set would leave both containers standing by.
     */
    public Optional< Outcome > refusal() {
        final RoleMachine machine = deps.machine();
        return machine == null ? Optional.of( Outcome.SINGLE_MODE ) : refusal( machine );
    }

    private Optional< Outcome > refusal( final RoleMachine machine ) {
        final HaRole role = machine.role();
        if ( started.get() || role == HaRole.DRAINING ) {
            return Optional.of( Outcome.ALREADY_DRAINING );
        }
        if ( role != HaRole.ACTIVE ) {
            return Optional.of( Outcome.NOT_ACTIVE );
        }
        try {
            return deps.store().read().hold() ? Optional.of( Outcome.HOLD_SET ) : Optional.empty();
        } catch ( final SQLException e ) {
            LOG.warn( "Not stepping down: the lease row could not be read, so the hold is unknown: {}", e.getMessage(),
                    e );
            return Optional.of( Outcome.HOLD_SET );
        }
    }

    /**
     * Waits for the requests that can write (reads go on being served while draining and are never waited for). An
     * interrupt ends the wait; the flag is kept aside so the audit drain's join still waits, and handed back at the end.
     */
    private void awaitInFlight() {
        final long bound = deps.drain().toNanos();
        final long start = drainStartNanos;
        int left = deps.inFlight().getAsInt();
        writesStopped = left == 0;
        while ( left > 0 && deps.clock().nanoTime() - start < bound ) {
            try {
                Thread.sleep( POLL_MILLIS );
            } catch ( final InterruptedException e ) {
                interrupted = true;
                LOG.warn( "Interrupted while waiting for {} requests in flight; the handover goes on", left );
                writesStopped = false;
                return;
            }
            left = deps.inFlight().getAsInt();
        }
        writesStopped = left == 0;
        if ( left > 0 ) {
            LOG.warn( "{} requests still in flight after {} ms; the handover goes on", left, deps.drain().toMillis() );
        }
    }

    /**
     * The readiness grace: writes are still served while the proxy notices the 503 and stops routing here. Capped at
     * the drain bound; ends early when the lease is lost (the role turned EXITING) or on an interrupt (kept aside and
     * handed back at the end, as in {@link #awaitInFlight}).
     */
    private void awaitReadinessGrace( final RoleMachine machine ) {
        final long grace = Math.min( deps.readinessGrace().toNanos(), deps.drain().toNanos() );
        final long start = deps.clock().nanoTime();
        long left = grace;
        while ( left > 0 && machine.role() != HaRole.EXITING ) {
            try {
                Thread.sleep( Math.max( 1L, Math.min( POLL_MILLIS, left / 1_000_000L ) ) );
            } catch ( final InterruptedException e ) {
                interrupted = true;
                LOG.warn( "Interrupted during the readiness grace ({} ms left); the drain begins now",
                        left / 1_000_000L );
                return;
            }
            left = grace - ( deps.clock().nanoTime() - start );
        }
    }

    /**
     * Runs one step with the interrupt flag clear (an interrupt is kept aside and handed back at the end); a failure,
     * an {@code Error} too, is logged with the step's name and the next step still runs.
     */
    private void step( final String name, final Runnable body ) {
        if ( Thread.interrupted() ) {
            interrupted = true;
        }
        try {
            body.run();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Handover step '{}' failed; the handover goes on: {}", name, e.getMessage(), e );
        } catch ( final Error e ) {
            // An Error mid-handover: the lease must still be released, or the container stays DRAINING and renews it.
            // LOG.error justified: an Error mid-handover; the steps after it still run
            LOG.error( "Handover step '{}' failed with an error; the handover goes on: {}", name, e.getMessage(), e );
        }
    }
}
