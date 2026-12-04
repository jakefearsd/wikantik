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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntSupplier;

/**
 * The planned handover (design C7): the active container drains, closes its co-editing sessions, flushes the audit
 * queue, releases the lease and (for a step-down) exits, so the standby sees {@code released} and takes over at once
 * as a planned takeover. The steps, in this fixed order:
 * <ol>
 *   <li>{@link RoleMachine#beginDrain()}: readiness answers {@code 503 draining}; the role filter refuses new writes
 *       and co-editing requests, and still serves reads.</li>
 *   <li>Wait until no counted request is in flight, bounded by {@code wikantik.ha.drain.seconds} (WARN with the count
 *       left). The HTTP triggers ({@code /api/health/drain}, {@code /admin/ha/*}) are on the role filter's pass list and
 *       never counted, so a drain started by a request does not wait for itself.</li>
 *   <li>Co-editing: every live session stores its draft markers and every parked pull is answered.</li>
 *   <li>Active-only jobs off.</li>
 *   <li>The audit queue drains (gated on {@code Ha::mayWrite}, so it must run before the release closes the guard).</li>
 *   <li>{@link RoleMachine#release()}: the guard closes, the lease is handed back (a release that is not recorded is a
 *       WARN and the handover goes on: the standby then waits out the lease).</li>
 *   <li>{@code ha.stepped_down}.</li>
 *   <li>For a step-down, {@code HaExit.exit(0)}; a SIGTERM drain returns, as Tomcat is already stopping.</li>
 * </ol>
 * A failing step is logged by name and never stops the ones after it: the lease must still be released. It runs
 * once per container; later calls answer {@link Outcome#ALREADY_DRAINING}.
 */
public final class Drain {

    private static final Logger LOG = LogManager.getLogger( Drain.class );
    private static final long POLL_MILLIS = 50;

    /** What a call to {@link #stepDown} did. */
    public enum Outcome { DRAINED, NOT_ACTIVE, HOLD_SET, ALREADY_DRAINING, SINGLE_MODE }

    /**
     * What a drain works on.
     *
     * @param machine the role machine; null in single mode, where nothing drains
     * @param store the lease row, read for the hold
     * @param drain how long to wait for in-flight requests
     * @param inFlight the requests still inside the role filter's chain ({@link InFlightRequests#count()})
     * @param collab stores the co-editing markers and answers the parked pulls
     * @param jobsOff stops the active-only jobs
     * @param audit drains the audit queue
     * @param clock measures the drain bound
     */
    public record Deps( RoleMachine machine, LeaseStore store, Duration drain, IntSupplier inFlight, Runnable collab,
                        Runnable jobsOff, Runnable audit, MonotonicClock clock ) {
        public Deps {
            Objects.requireNonNull( drain, "drain" );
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

    public Drain( final Deps deps ) {
        this.deps = Objects.requireNonNull( deps, "deps" );
    }

    /**
     * The drain of {@code runtime}: its machine, lease store, drain bound and jobs switch, with the in-flight count
     * of {@link InFlightRequests}.
     *
     * @param collab stores the co-editing markers and answers the parked pulls (a no-op when co-editing is not wired)
     * @param audit drains the audit queue (a no-op when audit is not wired)
     */
    public static Drain forRuntime( final HaRuntime runtime, final Runnable collab, final Runnable audit ) {
        return new Drain( new Deps( runtime.machine(), runtime.leaseStore(), runtime.config().drain(),
                InFlightRequests::count, collab, () -> runtime.setActiveJobsAllowed( false ), audit,
                MonotonicClock.SYSTEM ) );
    }

    /**
     * Hands the lease over, synchronously; see the class comment for the steps.
     *
     * @param reason {@code step_down} (an operator's request) or {@code sigterm} (the process is stopping)
     * @param exitAfter leave the JVM with {@link HaExit#STEPPED_DOWN} at the end
     * @return {@link Outcome#DRAINED} once the lease was handed back (or its release failed, logged); otherwise why
     *         nothing was done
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
        final String holder = machine.holder();
        final long epoch = machine.epoch();
        LOG.info( "Stepping down ({}): draining at epoch {}", reason, epoch );
        step( "begin the drain", machine::beginDrain );
        step( "wait for in-flight requests", this::awaitInFlight );
        step( "close co-editing", deps.collab() );
        step( "active-only jobs off", deps.jobsOff() );
        step( "drain the audit queue", deps.audit() );
        step( "release the lease", () -> {
            if ( !machine.release() ) {
                LOG.warn( "The lease release was not recorded (holder {}, epoch {}); the standby takes over once the "
                        + "lease expires", holder, epoch );
            }
        } );
        HaEvents.steppedDown( holder, epoch, reason );
        if ( exitAfter ) {
            HaExit.exit( HaExit.STEPPED_DOWN );
        }
        return Outcome.DRAINED;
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

    private void awaitInFlight() {
        final long bound = deps.drain().toNanos();
        final long start = deps.clock().nanoTime();
        int left = deps.inFlight().getAsInt();
        while ( left > 0 && deps.clock().nanoTime() - start < bound ) {
            try {
                Thread.sleep( POLL_MILLIS );
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
                LOG.warn( "Interrupted while waiting for {} requests in flight; the handover goes on", left );
                return;
            }
            left = deps.inFlight().getAsInt();
        }
        if ( left > 0 ) {
            LOG.warn( "{} requests still in flight after {} ms; the handover goes on", left, deps.drain().toMillis() );
        }
    }

    private static void step( final String name, final Runnable body ) {
        try {
            body.run();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Handover step '{}' failed; the handover goes on: {}", name, e.getMessage(), e );
        }
    }
}
