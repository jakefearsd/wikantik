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

import org.mockito.Mockito;

import java.net.URI;
import java.time.Duration;

/**
 * Installs a lease-mode runtime that stays standby: role STANDBY, write guard closed, active-only jobs off. For tests
 * in other packages that need {@link Ha#isActive()} false at wiring time. Close the result to put the single-mode
 * default back ({@link HaRuntime#resetForTests()}): a lease-mode runtime's own restore leaves writing closed for good.
 */
public final class StandbyHa {

    /** The installed standby; closing it resets the JVM to the single-mode default. */
    public static final class Installed implements AutoCloseable {
        private final HaRuntime runtime;

        private Installed( final HaRuntime runtime ) {
            this.runtime = runtime;
        }

        public HaRuntime runtime() {
            return runtime;
        }

        public PromotionTasks promotionTasks() {
            return runtime.promotionTasks();
        }

        @Override
        public void close() {
            runtime.close();
            HaRuntime.resetForTests();
        }
    }

    private StandbyHa() {
    }

    public static Installed install() {
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "test-standby", Duration.ofSeconds( 30 ),
                Duration.ofSeconds( 10 ), Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ),
                Duration.ofSeconds( 10 ), Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:1/api/health" ), Duration.ZERO );
        final RoleMachine machine = new RoleMachine( cfg, Mockito.mock( LeaseStore.class ), () -> true,
                MonotonicClock.SYSTEM, null, "test" );
        final HaRuntime runtime = HaRuntime.forMachine( cfg, machine );
        HaRuntime.install( runtime );
        return new Installed( runtime );
    }
}
