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

import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.guard.WriteGuards;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.naming.NamingException;
import javax.sql.DataSource;
import java.time.Duration;
import java.util.Properties;

/**
 * Wires lease mode into the engine: the role machine, its write guard, and the one {@code wikantik-ha} thread
 * that drives it. In single mode it is inert: an open guard, role ACTIVE and no thread.
 */
public final class HaRuntime implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger( HaRuntime.class );
    private static final Duration STOP_BOUND = Duration.ofSeconds( 2 );
    /** How long the active container's self-probe waits for {@code /api/health} (design C3). */
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds( 5 );
    /** The guard left behind by a runtime whose lease was released or lost: closed for good. */
    private static final WriteGuard LEASE_GONE = new WriteGuard() {
        @Override public boolean isOpen() {
            return false;
        }
        @Override public String describe() {
            return "lease released or lost; this container never writes again";
        }
    };

    /** Looks up the wiki's DataSource. */
    @FunctionalInterface
    public interface DataSourceSupplier {
        DataSource get() throws NamingException;
    }


    private final HaConfig config;
    private final RoleMachine machine;
    private final LeaseStore leaseStore;
    private final PromotionTasks promotionTasks = new PromotionTasks();
    private final DelegatingListener listener = new DelegatingListener( this );
    private volatile boolean activeJobsAllowed;
    private final HaTicker ticker;
    private volatile StandbyCatchUp catchUp;
    private volatile Drain drain;
    /** Guarded by this runtime's monitor, with {@link #watchingStopped}. */
    private CatchUpTicker catchUpTicker;
    /** Set by {@link #stopWatching}: {@link #startWatching} then starts no catch-up thread. */
    private boolean watchingStopped;
    // The chain links below are read and written only under Chain's lock (see Chain).
    /** The guard that was installed when this runtime was, restored when it is removed from the chain. */
    private WriteGuard previousGuard;
    private HaRuntime previous;
    private HaRuntime next;
    private boolean installed;
    private boolean restored;
    /** Set by {@link #restore} in lease mode: the machine retired (role EXITING, guard closed), jobs off for good. */
    private volatile boolean retired;

    private HaRuntime( final HaConfig config, final RoleMachine machine, final LeaseStore leaseStore ) {
        this.config = config;
        this.machine = machine;
        this.leaseStore = leaseStore;
        this.activeJobsAllowed = machine == null;
        this.ticker = machine == null ? null : new HaTicker( machine, config );
    }

    /**
     * @throws IllegalArgumentException on bad timings or mode, or lease mode without a database: a lease cannot
     *         exist without it, and falling back to single mode would allow two writers
     */
    public static HaRuntime create( final Properties props, final DataSourceSupplier ds ) {
        final HaConfig cfg = HaConfig.from( props );
        if ( cfg.mode() != HaMode.LEASE ) {
            return new HaRuntime( cfg, null, null );
        }
        final DataSource source;
        try {
            source = ds.get();
        } catch ( final NamingException e ) {
            throw new IllegalArgumentException( HaConfig.KEY_MODE + "=lease needs the database, which could not be "
                    + "looked up: " + e.getMessage(), e );
        }
        final HaRuntime[] self = new HaRuntime[ 1 ];
        final RoleListener forwarding = new RoleListener() {
            @Override public void acquired( final long epoch, final TakeoverKind kind ) {
                self[ 0 ].listener.acquired( epoch, kind );
            }
            @Override public void leaseLost() {
                self[ 0 ].listener.leaseLost();
            }
        };
        final LeaseStore store = new JdbcLeaseStore( source );
        final RoleMachine m = new RoleMachine( cfg, store,
                new HttpSelfProbe( cfg.probeUrl(), PROBE_TIMEOUT ), MonotonicClock.SYSTEM, forwarding,
                HaConfig.version( props ) );
        self[ 0 ] = new HaRuntime( cfg, m, store );
        return self[ 0 ];
    }

    /**
     * For tests only: makes a fresh single-mode runtime current and installs the open guard, whatever was installed
     * before. A lease-mode runtime's {@link #restore} leaves writing closed for good (as production needs), so tests
     * that installed one put the JVM back with this.
     */
    public static void resetForTests() {
        Chain.reset();
    }

    /** The installed runtime; a single-mode one before {@link #install}. Never null. */
    public static HaRuntime current() {
        return Chain.current;
    }

    /** Makes {@code r} current and installs its guard; closing the result closes {@code r}. */
    public static AutoCloseable install( final HaRuntime r ) {
        Chain.install( r );
        return r;
    }

    /**
     * A runtime around an existing machine, for tests: they drive the tick loop directly, or (from other modules)
     * hand in a stubbed machine to put the web layer in a chosen role. It has no lease store ({@link #leaseStore()} is
     * null), so {@link Drain#forRuntime(HaRuntime, Runnable, Runnable)} cannot be used with it.
     */
    public static HaRuntime forMachine( final HaConfig cfg, final RoleMachine machine ) {
        return new HaRuntime( cfg, machine, null );
    }

    /** As {@link #forMachine(HaConfig, RoleMachine)} with a lease store, so {@link #leaseStore()} answers; for tests. */
    public static HaRuntime forMachine( final HaConfig cfg, final RoleMachine machine, final LeaseStore store ) {
        return new HaRuntime( cfg, machine, store );
    }

    public HaConfig config() {
        return config;
    }

    public HaRole role() {
        return machine == null ? HaRole.ACTIVE : machine.role();
    }

    public boolean leaseMode() {
        return machine != null;
    }

    /** The role machine; null in single mode. */
    public RoleMachine machine() {
        return machine;
    }

    /** The shared lease row; null in single mode and for {@link #forMachine} runtimes. */
    public LeaseStore leaseStore() {
        return leaseStore;
    }

    public WriteGuard guard() {
        return machine == null ? WriteGuard.OPEN : machine;
    }

    public PromotionTasks promotionTasks() {
        return promotionTasks;
    }

    /**
     * Whether the active-only jobs may run; false for good once {@link #restore} retired a lease-mode runtime, and
     * whenever the machine is EXITING (a released, lost or handed-back lease: a promotion step that set the flag after
     * the hand-back cannot turn them on).
     */
    public boolean activeJobsAllowed() {
        return activeJobsAllowed && !retired && ( machine == null || machine.role() != HaRole.EXITING );
    }

    public void setActiveJobsAllowed( final boolean allowed ) {
        this.activeJobsAllowed = allowed;
    }

    /** Hands over the standby catch-up; call before {@link #startWatching}, which schedules it in lease mode. */
    public void setCatchUp( final StandbyCatchUp catchUp ) {
        this.catchUp = catchUp;
    }

    /** The standby catch-up, if the engine handed one over; promotion runs a final pass of it. */
    public java.util.Optional< StandbyCatchUp > catchUp() {
        return java.util.Optional.ofNullable( catchUp );
    }

    /** Hands over the planned handover ({@link Drain#forRuntime}); the engine sets it once it is wired. */
    public void setDrain( final Drain drain ) {
        this.drain = drain;
    }

    /** The planned handover, once the engine wired it; {@code /api/health/drain} and {@code /admin/ha} use it. */
    public java.util.Optional< Drain > drain() {
        return java.util.Optional.ofNullable( drain );
    }

    /** The listener the role machine reports to; exposed for tests. */
    RoleListener listener() {
        return listener;
    }

    /** The promotion listener {@link #startWatching} installed, or null; for tests. */
    RoleListener promotionListener() {
        return listener.promotion;
    }

    /**
     * Starts the {@code wikantik-ha} thread, and the {@code wikantik-ha-catchup} thread when a catch-up was handed
     * over (lease mode only). Call it once: a second call would swap the listener under a running ticker.
     *
     * @param promotion told when this container acquires the lease (a {@link Promotion}); required in lease mode,
     *        ignored in single mode
     * @throws IllegalStateException on a second call in lease mode
     */
    public synchronized void startWatching( final RoleListener promotion ) {
        if ( machine == null ) {
            return;
        }
        java.util.Objects.requireNonNull( promotion, "lease mode needs a promotion listener" );
        if ( listener.promotion != null ) {
            throw new IllegalStateException( "startWatching was already called; the promotion listener is set" );
        }
        listener.promotion = promotion;
        HaMetrics.register( com.wikantik.api.observability.MeterRegistryHolder.get(), this );
        ticker.start();
        final StandbyCatchUp c = catchUp;
        if ( c != null && catchUpTicker == null && !watchingStopped ) {
            catchUpTicker = new CatchUpTicker( this::role, c, config.refresh() );
            catchUpTicker.start();
        }
    }

    /** The process is stopping (the SIGTERM drain request): from here on this container never takes the lease. */
    public void beginStopping() {
        if ( machine != null ) {
            machine.stopAcquiring();
        }
    }

    /**
     * Stops the {@code wikantik-ha} thread, then an in-flight {@code wikantik-ha-promotion} (its remaining steps are
     * skipped; the running one is waited for, never interrupted), then the {@code wikantik-ha-catchup} thread: within
     * 2 s each (WARN otherwise), so a promotion does not go on writing while the engine shuts down. The machine's
     * guard stays installed. First of all the machine stops acquiring ({@link #beginStopping}), so a tick still
     * running cannot take the lease for a container that is going away.
     */
    public void stopWatching() {
        beginStopping();
        if ( ticker != null ) {
            ticker.stop();
        }
        if ( listener.promotion instanceof Promotion p ) {
            p.stop( STOP_BOUND );
        }
        final CatchUpTicker c;
        synchronized ( this ) {
            watchingStopped = true;
            c = catchUpTicker;
        }
        if ( c != null ) {
            c.stop();
        }
    }

    /**
     * Ends this runtime's hold on the process. In single mode it unlinks this runtime and restores the guard that was
     * current when it was installed; safe out of order: a runtime that is no longer the current one is unlinked without
     * changing the current guard or runtime.
     *
     * <p>In lease mode, whatever the role, writing never reopens: the machine is retired (its guard closed, role
     * EXITING), this runtime turns terminal (role EXITING, active-only jobs off) and stays current, and a closed guard
     * is installed, here or for the runtime installed after this one. The background threads that outlive the engine's
     * shutdown must not write: the standby may already be active (design C3: a container that stopped being active
     * never writes again). Tests put the JVM back with {@link #resetForTests()}.
     */
    public void restore() {
        Chain.restore( this );
    }

    /** {@link #stopWatching} then {@link #restore}. */
    @Override
    public void close() {
        stopWatching();
        restore();
    }

    /**
     * The process-wide chain of installed runtimes: which one is current, and the guard each one took over from the
     * one before it. Every change happens under this class's lock.
     */
    private static final class Chain {
        static volatile HaRuntime current = new HaRuntime( HaConfig.SINGLE_MODE, null, null );

        private Chain() {
        }

        static synchronized void install( final HaRuntime r ) {
            r.previous = current;
            r.previousGuard = WriteGuards.current();
            current.next = r;
            WriteGuards.install( r.guard() );
            r.installed = true;
            current = r;
        }

        static synchronized void reset() {
            current = new HaRuntime( HaConfig.SINGLE_MODE, null, null );
            WriteGuards.install( WriteGuard.OPEN );
        }

        /** See {@link HaRuntime#restore()}. */
        static synchronized void restore( final HaRuntime r ) {
            if ( r.restored || !r.installed ) {
                return;
            }
            r.restored = true;
            if ( r.machine != null ) {
                retire( r );
            } else if ( current == r ) {
                WriteGuards.install( r.previousGuard );
                current = r.previous;
                r.previous.next = null;
            } else {
                if ( r.next != null ) {
                    r.next.previous = r.previous;
                    r.next.previousGuard = r.previousGuard;
                }
                r.previous.next = r.next;
            }
        }

        /** Lease mode: {@code r} stays in the chain, terminal for good, and so is the guard after it. */
        private static void retire( final HaRuntime r ) {
            r.machine.retire();
            r.retired = true;
            if ( current == r ) {
                WriteGuards.install( LEASE_GONE );
            } else if ( r.next != null ) {
                r.next.previousGuard = LEASE_GONE;
            }
        }
    }

    /**
     * Forwards role events to the promotion listener, and leaves the JVM on a lease loss: the active-only jobs are
     * turned off first, so none starts writing while the exit thread runs the shutdown.
     */
    private static final class DelegatingListener implements RoleListener {
        private final HaRuntime runtime;
        volatile RoleListener promotion;

        DelegatingListener( final HaRuntime runtime ) {
            this.runtime = runtime;
        }

        @Override
        public void acquired( final long epoch, final TakeoverKind kind ) {
            final RoleListener p = promotion;
            if ( p != null ) {
                p.acquired( epoch, kind );
            } else {
                LOG.warn( "Lease acquired at epoch {} before the engine finished starting; ignored", epoch );
            }
        }

        @Override
        public void leaseLost() {
            final RoleListener p = promotion;
            try {
                if ( p != null ) {
                    p.leaseLost();
                }
            } catch ( final RuntimeException e ) {
                LOG.warn( "Promotion listener failed on lease loss: {}", e.getMessage(), e );
            }
            runtime.setActiveJobsAllowed( false );
            HaExit.exit( HaExit.LEASE_LOST );
        }
    }
}
