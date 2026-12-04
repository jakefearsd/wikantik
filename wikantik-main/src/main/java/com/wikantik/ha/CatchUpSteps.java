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

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.function.BooleanSupplier;

/**
 * Runs one catch-up area's work on its collaborator, never throwing: a failure is logged and reported as false, so the
 * area stays owed and is retried on the next run. Shared by {@link StandbyCatchUp} and {@link SharedTablesCatchUp}.
 * Stateless apart from the stop flag it reads, so it has no lock of its own.
 */
final class CatchUpSteps {

    private static final Logger LOG = LogManager.getLogger( StandbyCatchUp.class );

    /** One area's work on its collaborator; false (or a throw) means it failed and is owed. */
    @FunctionalInterface
    interface Step< T > {
        boolean run( T target ) throws Exception;
    }

    private final BooleanSupplier stopping;

    CatchUpSteps( final BooleanSupplier stopping ) {
        this.stopping = stopping;
    }

    /**
     * Runs {@code action} on {@code target}; true when it succeeded or the area is not wired (null target). A failure
     * is logged, never thrown. Once a stop is requested, nothing runs and the area stays owed.
     */
    < T > boolean step( final String what, final T target, final Step< T > action ) {
        return step( what, target, action, Level.WARN );
    }

    /** As {@link #step(String, Object, Step)}, logging a failure at {@code level}. */
    < T > boolean step( final String what, final T target, final Step< T > action, final Level level ) {
        if ( target == null ) {
            return true;
        }
        if ( stopping.getAsBoolean() ) {
            return false;
        }
        try {
            if ( action.run( target ) ) {
                return true;
            }
            LOG.log( level, "Standby catch-up: {} did not complete; retried on the next run", what );
        } catch ( final Exception e ) {
            LOG.log( level, "Standby catch-up: {} failed; retried on the next run: {}", what, e.getMessage(), e );
        }
        return false;
    }
}
