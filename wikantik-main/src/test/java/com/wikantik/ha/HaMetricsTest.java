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

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HaMetricsTest {

    private static final HaConfig CFG = new HaConfig( HaMode.LEASE, "a", Duration.ofSeconds( 30 ),
            Duration.ofSeconds( 10 ), Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ),
            Duration.ofSeconds( 10 ), Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );

    private final FakeClock clock = new FakeClock();
    private final FakeLeaseStore store = new FakeLeaseStore( clock );
    private final MeterRegistry registry = new SimpleMeterRegistry();

    private double role( final String role ) {
        return registry.get( HaMetrics.ROLE ).tag( "role", role ).gauge().value();
    }

    @Test
    void gaugesReflectTheMachine() {
        final RoleMachine m = new RoleMachine( CFG, store, () -> true, clock, new RoleListener() {
            @Override public void acquired( final long epoch, final TakeoverKind kind ) { }
            @Override public void leaseLost() { }
        }, "test" );
        final HaRuntime runtime = HaRuntime.forMachine( CFG, m, store );
        HaMetrics.register( registry, runtime );

        assertEquals( 1.0, role( "standby" ) );
        assertEquals( 0.0, role( "active" ) );
        assertEquals( 0.0, registry.get( HaMetrics.EPOCH ).gauge().value() );
        assertTrue( Double.isNaN( registry.get( HaMetrics.SECONDS_SINCE_RENEW ).gauge().value() ),
                "a container that never held the lease has no renew age" );

        m.standbyTick();
        m.openForWrites();
        m.markActive();
        clock.advance( Duration.ofSeconds( 4 ) );

        assertEquals( 1.0, role( "active" ) );
        assertEquals( 0.0, role( "standby" ) );
        assertEquals( 1.0, registry.get( HaMetrics.EPOCH ).gauge().value() );
        assertEquals( 4.0, registry.get( HaMetrics.SECONDS_SINCE_RENEW ).gauge().value(), 0.001 );
        assertNotNull( registry.get( HaMetrics.REFUSED_WRITES ).functionCounter() );
    }

    @Test
    void holdAndPromotionMetersFollowTheMachine() {
        final RoleMachine m = new RoleMachine( CFG, store, () -> true, clock, new RoleListener() {
            @Override public void acquired( final long epoch, final TakeoverKind kind ) { }
            @Override public void leaseLost() { }
        }, "test" );
        HaMetrics.register( registry, HaRuntime.forMachine( CFG, m, store ) );
        assertEquals( 0.0, registry.get( HaMetrics.HOLD ).gauge().value() );
        assertEquals( 0.0, registry.get( HaMetrics.PROMOTIONS ).tag( "kind", "planned" ).functionCounter().count() );
        assertEquals( 0.0, registry.get( HaMetrics.PROMOTIONS ).tag( "kind", "unplanned" ).functionCounter().count() );

        m.standbyTick();                      // a never-held lease: a planned promotion, counted once ACTIVE
        assertEquals( 0.0, registry.get( HaMetrics.PROMOTIONS ).tag( "kind", "planned" ).functionCounter().count() );
        m.markActive();
        assertEquals( 1.0, registry.get( HaMetrics.PROMOTIONS ).tag( "kind", "planned" ).functionCounter().count() );

        final RoleMachine s = new RoleMachine( CFG, store, () -> true, clock, null, "test" );
        final MeterRegistry other = new SimpleMeterRegistry();
        HaMetrics.register( other, HaRuntime.forMachine( CFG, s, store ) );
        store.heldBy( "other", 7 );
        store.hold = true;
        s.standbyTick();
        assertEquals( 1.0, other.get( HaMetrics.HOLD ).gauge().value() );
    }

    @Test
    void notRegisteredInSingleMode() {
        HaMetrics.register( registry, HaRuntime.current() );
        assertTrue( registry.getMeters().isEmpty(), "single mode registers no HA meter" );
    }

    @Test
    void registeringTwiceOnOneRegistryKeepsOneMeterEach() {
        final RoleMachine m = new RoleMachine( CFG, store, () -> true, clock, null, "test" );
        final HaRuntime runtime = HaRuntime.forMachine( CFG, m, store );
        HaMetrics.register( registry, runtime );
        final int once = registry.getMeters().size();
        HaMetrics.register( registry, runtime );
        assertEquals( once, registry.getMeters().size() );
    }
}
