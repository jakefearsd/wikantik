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
package com.wikantik.featured;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Timer that recomputes the engagement ranking behind Featured: one daemon thread, first run
 * {@value #INITIAL_DELAY_MINUTES} minutes after start, then every {@code intervalHours}. Runs on every
 * blue/green slot, so a spare that becomes active already has a ranking. A tick never throws.
 */
public final class FeaturedEngagementScheduler implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger( FeaturedEngagementScheduler.class );

    static final String THREAD_NAME = "wikantik-featured-engagement";
    static final long INITIAL_DELAY_MINUTES = 10;

    private final Runnable task;
    private final long initialDelay;
    private final long period;
    private final TimeUnit unit;
    private ScheduledExecutorService executor;

    public FeaturedEngagementScheduler( final FeaturedSelection selection, final int intervalHours ) {
        this( () -> {
            selection.refreshEngagement();
            selection.invalidate();
        }, INITIAL_DELAY_MINUTES, Math.max( 1, intervalHours ) * 60L, TimeUnit.MINUTES );
    }

    FeaturedEngagementScheduler( final Runnable task, final long initialDelay, final long period, final TimeUnit unit ) {
        this.task = task;
        this.initialDelay = initialDelay;
        this.period = period;
        this.unit = unit;
    }

    public synchronized void start() {
        if ( executor != null ) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor( r -> {
            final Thread t = new Thread( r, THREAD_NAME );
            t.setDaemon( true );
            return t;
        } );
        executor.scheduleAtFixedRate( this::tick, initialDelay, period, unit );
        LOG.info( "featured engagement refresh scheduled (first run in {} {}, then every {} {})",
                initialDelay, unit, period, unit );
    }

    void tick() {
        try {
            task.run();
        } catch ( final Throwable t ) {   // an Error must not silently cancel the periodic task
            LOG.warn( "scheduled featured engagement refresh failed: {}", t.toString(), t );
        }
    }

    public synchronized void stop() {
        if ( executor != null ) {
            executor.shutdownNow();
            executor = null;
        }
    }

    @Override
    public void close() {
        stop();
    }
}
