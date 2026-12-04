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

import com.wikantik.api.Release;
import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.guard.WriteGuards;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.naming.NamingException;
import javax.sql.DataSource;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Wires lease mode into the engine: the role machine, its write guard, and the one {@code wikantik-ha} thread
 * that drives it. In single mode it is inert: an open guard, role ACTIVE and no thread.
 */
public final class HaRuntime implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger( HaRuntime.class );

    /** Looks up the wiki's DataSource. */
    @FunctionalInterface
    public interface DataSourceSupplier {
        DataSource get() throws NamingException;
    }

    private static volatile HaRuntime current = singleMode( new HaConfig( com.wikantik.ha.HaMode.SINGLE, "single",
            Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ), Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ),
            Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ), Duration.ofMinutes( 30 ),
            java.net.URI.create( "http://127.0.0.1:8080/api/health" ) ) );

    private final HaConfig config;
    private final RoleMachine machine;
    private final PromotionTasks promotionTasks = new PromotionTasks();
    private final DelegatingListener listener = new DelegatingListener();
    private volatile boolean activeJobsAllowed;
    private ScheduledExecutorService executor;
    private WriteGuard previousGuard;
    private HaRuntime previous;
    private HaRuntime next;
    private boolean installed;
    private boolean watchingStopped;
    private boolean restored;

    private HaRuntime( final HaConfig config, final RoleMachine machine ) {
        this.config = config;
        this.machine = machine;
        this.activeJobsAllowed = machine == null;
    }

    private static HaRuntime singleMode( final HaConfig cfg ) {
        return new HaRuntime( cfg, null );
    }

    /**
     * @throws IllegalArgumentException on bad timings or mode, or lease mode without a database: a lease cannot
     *         exist without it, and falling back to single mode would allow two writers
     */
    public static HaRuntime create( final Properties props, final DataSourceSupplier ds ) {
        final HaConfig cfg = HaConfig.from( props );
        if ( cfg.mode() != HaMode.LEASE ) {
            return singleMode( cfg );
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
        final RoleMachine m = new RoleMachine( cfg, new JdbcLeaseStore( source ),
                new HttpSelfProbe( cfg.probeUrl(), Duration.ofSeconds( 2 ) ), MonotonicClock.SYSTEM, forwarding,
                Release.VERSTR );
        self[ 0 ] = new HaRuntime( cfg, m );
        return self[ 0 ];
    }

    /** The installed runtime; a single-mode one before {@link #install}. Never null. */
    public static HaRuntime current() {
        return current;
    }

    /** Makes {@code r} current and installs its guard; closing the result closes {@code r}. */
    public static synchronized AutoCloseable install( final HaRuntime r ) {
        r.previous = current;
        r.previousGuard = WriteGuards.current();
        current.next = r;
        WriteGuards.install( r.guard() );
        r.installed = true;
        current = r;
        return r;
    }

    /**
     * A runtime around an existing machine, for tests: they drive the tick loop directly, or (from other modules)
     * hand in a stubbed machine to put the web layer in a chosen role.
     */
    public static HaRuntime forMachine( final HaConfig cfg, final RoleMachine machine ) {
        return new HaRuntime( cfg, machine );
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

    public WriteGuard guard() {
        return machine == null ? WriteGuard.OPEN : machine;
    }

    public PromotionTasks promotionTasks() {
        return promotionTasks;
    }

    public boolean activeJobsAllowed() {
        return activeJobsAllowed;
    }

    public void setActiveJobsAllowed( final boolean allowed ) {
        this.activeJobsAllowed = allowed;
    }

    /** The listener the role machine reports to; exposed for tests. */
    RoleListener listener() {
        return listener;
    }

    /**
     * Starts the {@code wikantik-ha} thread (lease mode only).
     *
     * @param promotion told when this container acquires the lease; null installs a stand-in that opens the guard
     */
    public synchronized void startWatching( final RoleListener promotion ) {
        if ( machine == null || executor != null || watchingStopped ) {
            return;
        }
        listener.promotion = promotion != null ? promotion : new RoleListener() {
            @Override public void acquired( final long epoch, final TakeoverKind kind ) {
                LOG.info( "Lease acquired at epoch {} ({}); opening for writes", epoch, kind );
                machine.openForWrites();
                machine.markActive();
                setActiveJobsAllowed( true );
            }
            @Override public void leaseLost() {
                LOG.warn( "Lease lost" );
            }
        };
        executor = Executors.newSingleThreadScheduledExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-ha" );
            t.setDaemon( true );
            return t;
        } );
        schedule( 0 );
    }

    private void schedule( final long delayNanos ) {
        try {
            executor.schedule( this::tick, delayNanos, TimeUnit.NANOSECONDS );
        } catch ( final RejectedExecutionException e ) {
            LOG.debug( "HA tick not rescheduled; the runtime is closing" );
        }
    }

    private void tick() {
        HaRole role = machine.role();
        try {
            switch ( role ) {
                case PROMOTING, ACTIVE, DRAINING -> machine.activeTick();
                case STANDBY -> machine.standbyTick();
                case EXITING -> { }
            }
        } catch ( final Throwable t ) {
            // LOG.error justified: an Error here would otherwise stop lease renewal silently
            LOG.error( "HA tick failed in role {}: {}", role, t.getMessage(), t );
        } finally {
            role = machine.role();
            if ( role != HaRole.EXITING && !watchingStopped ) {
                schedule( ( role == HaRole.STANDBY ? config.poll() : config.renew() ).toNanos() );
            }
        }
    }

    /** Stops the {@code wikantik-ha} thread within 2 s (WARN otherwise); the machine's guard stays installed. */
    public void stopWatching() {
        final ScheduledExecutorService ex;
        synchronized ( this ) {
            watchingStopped = true;
            ex = executor;
        }
        if ( ex == null ) {
            return;
        }
        ex.shutdownNow();
        try {
            if ( !ex.awaitTermination( 2, TimeUnit.SECONDS ) ) {
                LOG.warn( "The wikantik-ha thread did not stop within 2 seconds" );
            }
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while stopping the wikantik-ha thread", e );
        }
    }

    /**
     * Unlinks this runtime and restores the guard that was current when it was installed. Safe out of order: a
     * runtime that is no longer the current one is unlinked without changing the current guard or runtime.
     */
    public void restore() {
        synchronized ( HaRuntime.class ) {
            if ( restored || !installed ) {
                return;
            }
            restored = true;
            if ( current == this ) {
                WriteGuards.install( previousGuard );
                current = previous;
                previous.next = null;
            } else {
                if ( next != null ) {
                    next.previous = previous;
                    next.previousGuard = previousGuard;
                }
                previous.next = next;
            }
        }
    }

    /** {@link #stopWatching} then {@link #restore}. */
    @Override
    public void close() {
        stopWatching();
        restore();
    }

    /** Forwards role events to the promotion listener, and leaves the JVM on a lease loss. */
    private static final class DelegatingListener implements RoleListener {
        volatile RoleListener promotion;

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
            HaExit.exit( HaExit.LEASE_LOST );
        }
    }
}
