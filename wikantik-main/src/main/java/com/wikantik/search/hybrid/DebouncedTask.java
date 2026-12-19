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
package com.wikantik.search.hybrid;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a task on one daemon thread after a delay, coalescing requests: while one run is pending further
 * {@link #schedule()} calls are no-ops, and a request made while the task is running schedules the next run.
 */
final class DebouncedTask {

    private static final Logger LOG = LogManager.getLogger( DebouncedTask.class );

    private final String threadName;
    private final Runnable task;
    private final AtomicBoolean pending = new AtomicBoolean();
    private volatile long delayMillis;
    private volatile ScheduledExecutorService executor;

    DebouncedTask( final String threadName, final long delayMillis, final Runnable task ) {
        this.threadName = threadName;
        this.delayMillis = delayMillis;
        this.task = task;
    }

    void setDelayMillis( final long delayMillis ) {
        this.delayMillis = delayMillis;
    }

    /** Requests a run after the delay; coalesces with one already pending. */
    void schedule() {
        if ( !pending.compareAndSet( false, true ) ) return;
        try {
            executor().schedule( this::run, delayMillis, TimeUnit.MILLISECONDS );
        } catch ( final RejectedExecutionException e ) {
            pending.set( false );   // closed
        }
    }

    private void run() {
        pending.set( false );   // before the task: a request that lands mid-run schedules the next one
        task.run();
    }

    private synchronized ScheduledExecutorService executor() {
        if ( executor == null ) {
            final ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor( 1, r -> {
                final Thread t = new Thread( r, threadName );
                t.setDaemon( true );
                return t;
            } );
            ex.setRemoveOnCancelPolicy( true );
            executor = ex;
        }
        return executor;
    }

    /** Cancels a pending run, interrupts a running one and waits up to a minute for it to stop. Idempotent. */
    void close() {
        final ScheduledExecutorService ex = executor;
        if ( ex == null ) return;
        ex.shutdownNow();
        try {
            if ( !ex.awaitTermination( 60, TimeUnit.SECONDS ) ) {
                LOG.warn( "{}: task still running 60s after close", threadName );
            }
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
        }
    }
}
