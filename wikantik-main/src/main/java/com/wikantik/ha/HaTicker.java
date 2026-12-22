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

import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** The one {@code wikantik-ha} thread: dispatches each tick by role and reschedules itself. */
final class HaTicker {

    private static final Logger LOG = LogManager.getLogger( HaTicker.class );

    private final RoleMachine machine;
    private final HaConfig config;
    /** Both fields are guarded by this ticker's monitor; {@link #stop} reads them under it too. */
    private ScheduledExecutorService executor;
    private boolean stopped;

    HaTicker( final RoleMachine machine, final HaConfig config ) {
        this.machine = machine;
        this.config = config;
    }

    /** Starts ticking; a no-op if already started or stopped. */
    synchronized void start() {
        if ( executor != null || stopped ) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-ha" );
            t.setDaemon( true );
            return t;
        } );
        schedule( 0 );
    }

    private synchronized void schedule( final long delayNanos ) {
        if ( stopped || executor == null ) {
            return;
        }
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
            if ( role != HaRole.EXITING ) {
                schedule( ( role == HaRole.STANDBY ? config.poll() : config.renew() ).toNanos() );
            }
        }
    }

    /** Stops the thread within 2 s (WARN otherwise). */
    void stop() {
        final ScheduledExecutorService ex;
        synchronized ( this ) {
            stopped = true;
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
}
