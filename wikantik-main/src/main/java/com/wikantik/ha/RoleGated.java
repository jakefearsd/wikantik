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

import java.util.function.BooleanSupplier;

/** Wraps a scheduled tick so that it does nothing while the container's role gate is false (blue/green stage C). */
public final class RoleGated {

    private static final Logger LOG = LogManager.getLogger( RoleGated.class );

    private RoleGated() {
    }

    /**
     * A {@link Runnable} that runs {@code tick} only while {@code mayRun} is true and otherwise logs at DEBUG. The
     * timer that calls it keeps its schedule: a role change never stops, restarts or reschedules it.
     */
    public static Runnable tick( final BooleanSupplier mayRun, final Runnable tick, final String what ) {
        return () -> {
            if ( mayRun.getAsBoolean() ) {
                tick.run();
            } else {
                LOG.debug( "{} skipped: container is not active", what );
            }
        };
    }
}
