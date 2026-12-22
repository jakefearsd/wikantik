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
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The {@code wikantik-ha-catchup} thread: runs the standby catch-up every {@code refresh}, and only while the
 * container is a standby. Apart from the {@code wikantik-ha} ticker, so a long structural rebuild never delays the
 * lease polls or a takeover.
 */
final class CatchUpTicker {

    private static final Logger LOG = LogManager.getLogger( CatchUpTicker.class );

    private final Supplier< HaRole > role;
    private final StandbyCatchUp catchUp;
    private final Duration every;
    /** Guarded by this ticker's monitor. */
    private ScheduledExecutorService executor;
    private volatile boolean stopped;

    CatchUpTicker( final Supplier< HaRole > role, final StandbyCatchUp catchUp, final Duration every ) {
        this.role = role;
        this.catchUp = catchUp;
        this.every = every;
    }

    /** Starts the thread, with a first run at once; a no-op if already started or stopped. */
    synchronized void start() {
        if ( executor != null || stopped ) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-ha-catchup" );
            t.setDaemon( true );
            return t;
        } );
        try {
            executor.scheduleWithFixedDelay( this::tick, 0, every.toNanos(), TimeUnit.NANOSECONDS );
        } catch ( final RejectedExecutionException e ) {
            LOG.debug( "Standby catch-up not scheduled; the runtime is closing" );
        }
    }

    private void tick() {
        if ( stopped ) {
            return;
        }
        try {
            // The role is checked again under the catch-up's lock: promotion's final pass may hold it.
            catchUp.runIfStandby( () -> role.get() == HaRole.STANDBY );
        } catch ( final Throwable t ) {
            // LOG.error justified: a throw here would cancel every later run, and the standby would go stale silently
            LOG.error( "Standby catch-up failed: {}", t.getMessage(), t );
        }
    }

    /**
     * Stops the thread within 2 s (WARN otherwise). A pass in progress is not interrupted (that would break Lucene
     * work mid-write): the catch-up is told to stop, skips its remaining steps, and the thread ends after it.
     */
    void stop() {
        final ScheduledExecutorService ex;
        synchronized ( this ) {
            stopped = true;
            ex = executor;
        }
        catchUp.requestStop();
        if ( ex == null ) {
            return;
        }
        ex.shutdown();
        try {
            if ( !ex.awaitTermination( 2, TimeUnit.SECONDS ) ) {
                LOG.warn( "The wikantik-ha-catchup thread did not stop within 2 seconds" );
            }
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while stopping the wikantik-ha-catchup thread", e );
        }
    }
}
