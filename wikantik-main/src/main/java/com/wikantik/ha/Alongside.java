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

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;

/**
 * One piece of work run on its own daemon thread beside the caller's, joined without ever giving up: an interrupt
 * while joining is logged, the wait goes on, and the interrupt flag is set again afterwards. Used by promotion's
 * final catch-up, which must not return (and so let the write guard open) before the work beside it has finished.
 *
 * @param <T> what the work returns
 */
final class Alongside< T > {

    private static final Logger LOG = LogManager.getLogger( Alongside.class );

    private final FutureTask< T > task;
    private final String name;

    private Alongside( final String name, final Callable< T > work ) {
        this.name = name;
        this.task = new FutureTask<>( work );
    }

    /** Daemon threads named {@code name}. */
    static ThreadFactory daemonThreads( final String name ) {
        return r -> {
            final Thread t = new Thread( r, name );
            t.setDaemon( true );
            return t;
        };
    }

    /** Starts {@code work} on a daemon thread named {@code name}. */
    static < T > Alongside< T > start( final String name, final Callable< T > work ) {
        return start( name, work, daemonThreads( name ) );
    }

    /**
     * Starts {@code work} on a thread from {@code threads}. When no thread can be started (no native thread left, a
     * refused start) the work runs here, on the caller's thread, before this returns (WARN): slower, but done.
     */
    static < T > Alongside< T > start( final String name, final Callable< T > work, final ThreadFactory threads ) {
        final Alongside< T > a = new Alongside<>( name, work );
        try {
            threads.newThread( a.task ).start();
        } catch ( final OutOfMemoryError | RuntimeException e ) {
            LOG.warn( "Could not start the {} thread ({}); running it on this thread instead", name, e.getMessage(), e );
            a.task.run();
        }
        return a;
    }

    /** Waits for the work and returns its result; its throw is thrown here (a checked one wrapped). */
    T join() {
        try {
            return await();
        } catch ( final ExecutionException e ) {
            final Throwable cause = e.getCause();
            if ( cause instanceof RuntimeException r ) {
                throw r;
            }
            if ( cause instanceof Error err ) {
                throw err;
            }
            throw new IllegalStateException( name + " failed: " + cause.getMessage(), cause );
        }
    }

    /** Waits for the work while the caller is already failing with {@code primary}: a throw here is added to it. */
    void joinAfter( final Throwable primary ) {
        try {
            await();
        } catch ( final ExecutionException e ) {
            primary.addSuppressed( e.getCause() );
        }
    }

    private T await() throws ExecutionException {
        boolean interrupted = false;
        try {
            while ( true ) {
                try {
                    return task.get();
                } catch ( final InterruptedException e ) {
                    LOG.warn( "Interrupted while waiting for {}; still waiting: the caller must not go on before it "
                            + "finishes", name );
                    interrupted = true;
                }
            }
        } finally {
            if ( interrupted ) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
