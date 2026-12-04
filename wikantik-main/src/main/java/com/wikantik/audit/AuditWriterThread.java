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
package com.wikantik.audit;

import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Single consumer that drains the audit queue and persists batches. The
 *  repository's append() assigns seq + chain hashes atomically (under a Postgres
 *  advisory lock in the JDBC impl), so this thread is the only writer. */
public final class AuditWriterThread extends Thread {

    private static final Logger LOG = LogManager.getLogger( AuditWriterThread.class );
    private static final int MAX_BATCH = 256;
    private static final long POLL_MILLIS = 200;

    private final DefaultAuditService service;
    private final AuditRepository repository;
    static final int MAX_ATTEMPTS = 3;
    private static final long DEFAULT_BACKOFF_MILLIS = 250;

    private final long backoffMillis;
    /** Polling gate ({@code Ha::isActive} in production): while false, entries wait in the queue. */
    private final BooleanSupplier mayRun;
    /** Shutdown-drain gate ({@code Ha::mayWrite}): a planned drain still flushes before the lease is released. */
    private final BooleanSupplier mayDrain;
    private volatile boolean running = true;
    private volatile int inFlight;
    private final java.util.concurrent.atomic.AtomicInteger lostSinceShutdown = new java.util.concurrent.atomic.AtomicInteger();

    public AuditWriterThread( final DefaultAuditService service, final AuditRepository repository ) {
        this( service, repository, DEFAULT_BACKOFF_MILLIS );
    }

    AuditWriterThread( final DefaultAuditService service, final AuditRepository repository, final long backoffMillis ) {
        this( service, repository, backoffMillis, () -> true, () -> true );
    }

    /** As the public constructor, with the role gates: polling gates on {@code mayRun}, the shutdown drain on {@code mayDrain}. */
    public AuditWriterThread( final DefaultAuditService service, final AuditRepository repository,
                              final BooleanSupplier mayRun, final BooleanSupplier mayDrain ) {
        this( service, repository, DEFAULT_BACKOFF_MILLIS, mayRun, mayDrain );
    }

    AuditWriterThread( final DefaultAuditService service, final AuditRepository repository, final long backoffMillis,
                       final BooleanSupplier mayRun, final BooleanSupplier mayDrain ) {
        super( "audit-writer" );
        this.mayRun = mayRun;
        this.mayDrain = mayDrain;
        setDaemon( true );
        this.service = service;
        this.repository = repository;
        this.backoffMillis = backoffMillis;
    }

    /** Persists a batch, retrying with backoff; returns false if it had to be dropped. Order is kept
     *  because the whole batch is re-appended (the append is one transaction) before anything newer. */
    boolean persist( final List<AuditEntry> batch ) {
        RuntimeException last = null;
        boolean interrupted = false;
        inFlight = batch.size();
        for ( int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++ ) {
            try {
                repository.append( batch );
                inFlight = 0;
                restoreInterrupt( interrupted );
                return true;
            } catch ( final RuntimeException e ) {
                last = e;
                LOG.warn( "Audit writer failed to persist a batch of {} (attempt {}/{})",
                        batch.size(), attempt, MAX_ATTEMPTS, e );
            }
            if ( attempt < MAX_ATTEMPTS ) {
                // An interrupt (shutdown, or anything else) must not cost the batch its retries: note it,
                // finish the backoff with the flag cleared, and hand the flag back once the batch is settled.
                final long deadline = System.nanoTime() + backoffMillis * attempt * 1_000_000L;
                long left = backoffMillis * attempt;
                while ( left > 0 ) {
                    try {
                        Thread.sleep( left );
                    } catch ( final InterruptedException ie ) {
                        interrupted = true;
                    }
                    left = ( deadline - System.nanoTime() ) / 1_000_000L;
                }
            }
        }
        inFlight = 0;
        restoreInterrupt( interrupted );
        final AuditEntry first = batch.get( 0 );
        final AuditEntry end = batch.get( batch.size() - 1 );
        // LOG.error justified: audit entries are permanently lost after exhausting retries
        LOG.error( "Audit batch of {} entries DROPPED after retries; first={}@{} last={}@{}",
                batch.size(), first.eventType(), first.eventTime(), end.eventType(), end.eventTime(), last );
        if ( !running ) lostSinceShutdown.addAndGet( batch.size() );
        return false;
    }

    /** True once shutdown has been requested; for tests that must order a failure after it. */
    boolean isStopping() { return !running; }

    private static void restoreInterrupt( final boolean interrupted ) {
        if ( interrupted ) Thread.currentThread().interrupt();
    }

    @Override
    public void run() {
        while ( running ) {
            try {
                if ( !mayRun.getAsBoolean() ) {
                    // Standby: leave the entries queued (overflow is counted as dropped) until this container is active.
                    Thread.sleep( POLL_MILLIS );
                    continue;
                }
                final AuditEntry first = service.pollOne( POLL_MILLIS );
                if ( first == null ) continue;
                final List<AuditEntry> batch = new ArrayList<>();
                batch.add( first );
                service.drainTo( batch, MAX_BATCH - 1 );
                persist( batch );
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // Final drain: the whole queue, in batches. The interrupt flag is cleared so retries can back off.
        Thread.interrupted();
        if ( !mayDrain.getAsBoolean() ) {
            LOG.warn( "Audit writer not draining on shutdown: the write guard is closed, {} queued entries are left",
                    service.queued() );
            return;
        }
        try {
            while ( true ) {
                final List<AuditEntry> tail = new ArrayList<>();
                if ( service.drainTo( tail, MAX_BATCH ) == 0 ) break;
                persist( tail );
                Thread.interrupted();
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Audit writer failed final drain on shutdown", e );
        }
    }

    /** Legacy: asks the writer to stop and interrupts it, without waiting. Prefer
     *  {@link #shutdownAndDrain(Duration)}. */
    public void shutdownWriter() { running = false; interrupt(); }

    /**
     * Stops the writer without interrupting a write in progress, lets it write everything still queued
     * (in batches, retries intact) and waits up to {@code bound} for it to finish.
     *
     * @return true if every queued entry was written; false (after one ERROR naming how many are left)
     *         on timeout or when a batch had to be dropped
     */
    public boolean shutdownAndDrain( final Duration bound ) {
        running = false;
        try {
            if ( isAlive() ) join( Math.max( 1L, bound.toMillis() ) );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while waiting for the audit writer to drain" );
        }
        final int left = service.queued() + ( isAlive() ? inFlight : 0 );
        if ( !mayDrain.getAsBoolean() ) {
            // Logged by run(); a standby's closed guard refuses the write, so leaving the queue is not a loss to report.
            return left == 0;
        }
        final int lost = lostSinceShutdown.get();
        if ( isAlive() || left > 0 || lost > 0 ) {
            // LOG.error justified: audit entries are lost on this shutdown
            LOG.error( "Audit shutdown lost entries: {} not written within {} ms, {} dropped after retries",
                    left, bound.toMillis(), lost );
            return false;
        }
        return true;
    }
}
