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
import java.util.concurrent.atomic.AtomicReference;

/**
 * Gives a lease back from a {@link RoleMachine} that must not keep it: a stranded acquire (it committed, its answer was
 * lost) and a lease taken by a container that began stopping. Logs under the role machine's logger. Never throws.
 */
final class LeaseGiveBack {

    private static final Logger LOG = LogManager.getLogger( RoleMachine.class );

    private final LeaseStore store;
    private final String holder;
    private volatile boolean handedBack;
    /** A hand-back owed by an abandoned promotion, waiting for its step in progress to end. */
    private final AtomicReference< Owed > owed = new AtomicReference<>();
    /** Tick-thread only: the stranded epoch already warned about. */
    private long strandedWarned = -1;

    LeaseGiveBack( final LeaseStore store, final String holder ) {
        this.store = store;
        this.holder = holder;
    }

    private record Owed( long epoch, String previousVersion ) { }

    /** Records a hand-back to make once no promotion step is running ({@link #claimOwed}). */
    void owe( final long epoch, final String previousVersion ) {
        owed.set( new Owed( epoch, previousVersion ) );
    }

    /** Makes the owed hand-back, if any; exactly one caller gets it. Call it only with no promotion step running. */
    void claimOwed() {
        final Owed o = owed.getAndSet( null );
        if ( o != null ) {
            whileStopping( o.epoch(), o.previousVersion() );
        }
    }

    /** Drops the owed hand-back (the lease is left to expire); true when one was owed. */
    boolean cancelOwed() {
        return owed.getAndSet( null ) != null;
    }

    /** Whether a lease taken while stopping was handed back and the database recorded it. */
    boolean handedBack() {
        return handedBack;
    }

    /**
     * A lease taken by a container that began stopping (an acquire that committed after the stop, or a promotion the
     * stop abandoned): hand it straight back, conditional on holder and epoch, with the row's previous
     * {@code holder_version}, so the other slot takes it as planned instead of waiting out a lease held by a container
     * that is going away, and a reboot still prefers the version that was last active.
     */
    void whileStopping( final long acquired, final String before ) {
        try {
            if ( store.handBack( holder, acquired, before ) ) {
                handedBack = true;
                LOG.info( "Handed back the lease taken at epoch {} while stopping; the row names version {} again",
                        acquired, before );
            } else {
                LOG.warn( "Could not hand back the lease taken at epoch {} while stopping: the row no longer names {}"
                        + " at that epoch", acquired, holder );
            }
        } catch ( final SQLException | RuntimeException e ) {
            LOG.warn( "Took the lease at epoch {} while stopping and could not hand it back; it frees itself on"
                    + " expiry: {}", acquired, e.getMessage(), e );
        }
    }

    /**
     * The row names this standby as holder: an acquire committed but its answer was lost. Hand it back so the next
     * poll takes it at once as planned, rather than waiting out the lease and recording an unplanned takeover.
     */
    void stranded( final long stranded ) {
        if ( stranded != strandedWarned ) {
            LOG.warn( "The lease row names this standby ({}) as holder at epoch {}: an acquire committed but its"
                    + " answer was lost; releasing it", holder, stranded );
            strandedWarned = stranded;
        }
        final boolean released;
        try {
            released = store.release( holder, stranded );
        } catch ( final SQLException e ) {
            LOG.warn( "Could not release the stranded lease at epoch {}; will retry: {}", stranded, e.getMessage(), e );
            return;
        }
        if ( released ) {
            LOG.info( "Released the stranded lease at epoch {}; the next poll takes it as planned", stranded );
        } else {
            LOG.warn( "The stranded lease at epoch {} was not released: the row no longer names {} at that epoch; the"
                    + " next poll reads it again", stranded, holder );
        }
    }
}
