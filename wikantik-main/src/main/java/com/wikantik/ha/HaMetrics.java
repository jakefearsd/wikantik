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

import com.wikantik.jdbc.guard.WriteGuards;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Locale;

/**
 * The lease-mode meters, registered only in lease mode (single mode registers nothing). Registering again on one
 * registry returns the meters already there, so engines sharing a registry in one JVM do not duplicate them (the
 * first runtime's gauges then stay the ones read).
 */
public final class HaMetrics {

    public static final String ROLE = "wikantik_ha_role";
    public static final String EPOCH = "wikantik_ha_epoch";
    public static final String SECONDS_SINCE_RENEW = "wikantik_ha_seconds_since_renew";
    public static final String REFUSED_WRITES = "wikantik_ha_refused_writes_total";
    public static final String HOLD = "wikantik_ha_hold";
    public static final String PROMOTIONS = "wikantik_ha_promotions_total";

    private HaMetrics() {
    }

    /** Registers the HA meters for {@code runtime} on {@code registry}; a no-op in single mode or with no registry. */
    public static void register( final MeterRegistry registry, final HaRuntime runtime ) {
        if ( registry == null || !runtime.leaseMode() ) {
            return;
        }
        final RoleMachine machine = runtime.machine();
        for ( final HaRole role : HaRole.values() ) {
            Gauge.builder( ROLE, runtime, r -> r.role() == role ? 1.0 : 0.0 )
                    .tag( "role", role.name().toLowerCase( Locale.ROOT ) )
                    .strongReference( true )
                    .description( "1 for this container's current HA role, 0 for the others" )
                    .register( registry );
        }
        Gauge.builder( EPOCH, machine, m -> (double) m.epoch() )
                .strongReference( true )
                .description( "The lease epoch this container holds, or last held (0: never)" )
                .register( registry );
        Gauge.builder( SECONDS_SINCE_RENEW, machine, HaMetrics::secondsSinceRenew )
                .strongReference( true )
                .baseUnit( "seconds" )
                .description( "Seconds since this container last renewed the lease; NaN when it does not hold it" )
                .register( registry );
        Gauge.builder( HOLD, machine, m -> m.lastSeenHold() ? 1.0 : 0.0 )
                .strongReference( true )
                .description( "1 when the last lease row this standby read had the failover hold set" )
                .register( registry );
        for ( final TakeoverKind kind : TakeoverKind.values() ) {
            FunctionCounter.builder( PROMOTIONS, machine, m -> (double) m.promotions( kind ) )
                    .tag( "kind", kind.column() )
                    .description( "Promotions this container made, by takeover kind" )
                    .register( registry );
        }
        FunctionCounter.builder( REFUSED_WRITES, WriteGuards.class, c -> (double) WriteGuards.refusals() )
                .description( "Shared writes the write guard refused" )
                .register( registry );
    }

    private static double secondsSinceRenew( final RoleMachine m ) {
        final long nanos = m.nanosSinceRenew();
        final HaRole role = m.role();
        final boolean holds = role == HaRole.ACTIVE || role == HaRole.PROMOTING || role == HaRole.DRAINING;
        return nanos < 0 || !holds ? Double.NaN : nanos / 1_000_000_000.0;
    }
}
