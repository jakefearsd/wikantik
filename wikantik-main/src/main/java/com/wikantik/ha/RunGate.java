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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One piece of work at a time, and a way to wait for it: the {@link RoleMachine} runs each whole acquire (the call,
 * then the promotion or the hand-back) through one gate, and each promotion step through another, so a stopping
 * container can wait until neither is running before it hands the lease back. Never taken inside the role machine's
 * monitor.
 */
final class RunGate {

    private static final Logger LOG = LogManager.getLogger( RoleMachine.class );

    private final ReentrantLock lock = new ReentrantLock();

    /** Runs {@code work} while holding the gate. */
    void run( final Runnable work ) {
        lock.lock();
        try {
            work.run();
        } finally {
            lock.unlock();
        }
    }

    /** Runs {@code work} only if the gate is free now; true when it ran. */
    boolean tryRun( final Runnable work ) {
        if ( !lock.tryLock() ) {
            return false;
        }
        try {
            work.run();
        } finally {
            lock.unlock();
        }
        return true;
    }

    /**
     * Runs {@code work} once the gate is free, waiting at most {@code max}; true when it ran, false on timeout or an
     * interrupt (the flag is kept).
     */
    boolean runWithin( final Duration max, final Runnable work ) {
        try {
            if ( !lock.tryLock( max.toNanos(), TimeUnit.NANOSECONDS ) ) {
                return false;
            }
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while waiting for a lease acquire or promotion step to end: {}", e.getMessage() );
            return false;
        }
        try {
            work.run();
        } finally {
            lock.unlock();
        }
        return true;
    }

    /** True when nothing runs through the gate, waiting at most {@code max}. */
    boolean awaitIdle( final Duration max ) {
        return runWithin( max, () -> { } );
    }
}
