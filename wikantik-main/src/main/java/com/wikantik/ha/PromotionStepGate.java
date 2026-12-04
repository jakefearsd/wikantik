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
import java.util.function.BooleanSupplier;

/**
 * The promotion steps of a {@link RoleMachine} and the hand-back an abandoned promotion owes: a step runs only while
 * the machine is PROMOTING, and the owed hand-back is made only when no step runs (a step may hold a writable
 * connection the write guard checked at checkout), at once, at the end of the step, or by a bounded wait. Logs under
 * the role machine's logger. Never throws (a step's own failure propagates to its caller).
 */
final class PromotionStepGate {

    private static final Logger LOG = LogManager.getLogger( RoleMachine.class );

    private final RunGate gate = new RunGate();
    private final LeaseGiveBack giveBack;
    private final BooleanSupplier promoting;

    PromotionStepGate( final LeaseGiveBack giveBack, final BooleanSupplier promoting ) {
        this.giveBack = giveBack;
        this.promoting = promoting;
    }

    /** Runs {@code step} if still promoting; then makes a hand-back owed meanwhile. True when the step ran. */
    boolean run( final Runnable step ) {
        final boolean[] ran = new boolean[ 1 ];
        gate.run( () -> {
            try {
                if ( promoting.getAsBoolean() ) {
                    step.run();
                    ran[ 0 ] = true;
                }
            } finally {
                giveBack.claimOwed();
            }
        } );
        return ran[ 0 ];
    }

    /** Makes the owed hand-back now if no step runs; otherwise the running step's end makes it. */
    void handBackWhenIdle() {
        if ( !gate.tryRun( giveBack::claimOwed ) ) {
            LOG.info( "A promotion step is running; the lease is handed back when it ends" );
        }
    }

    /**
     * Waits at most {@code max} for no step to run, then makes the owed hand-back. At the bound the owed hand-back is
     * dropped with a WARN: the lease is left to expire rather than released under an open step.
     *
     * @return true when no step ran within {@code max}
     */
    boolean settle( final Duration max ) {
        if ( gate.runWithin( max, giveBack::claimOwed ) ) {
            return true;
        }
        if ( giveBack.cancelOwed() ) {
            LOG.warn( "A promotion step was still running when the wait for it ended; the lease is not handed back under"
                    + " it and is left to expire" );
        }
        return false;
    }
}
