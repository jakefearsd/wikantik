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

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class HaConfigTest {

    @Test
    void defaultsAreSingleModeAndTheSpecValues() {
        final HaConfig c = HaConfig.from( new Properties() );
        assertEquals( HaMode.SINGLE, c.mode() );
        assertEquals( Duration.ofSeconds( 30 ), c.lease() );
        assertEquals( Duration.ofSeconds( 10 ), c.renew() );
        assertEquals( Duration.ofSeconds( 20 ), c.deadline() );
        assertEquals( Duration.ofSeconds( 1 ), c.poll(), "a 1 s poll keeps a planned handover's wait short" );
        assertEquals( Duration.ofSeconds( 30 ), c.refresh() );
        assertEquals( Duration.ofSeconds( 10 ), c.drain() );
        assertEquals( Duration.ofMinutes( 30 ), c.holdWindow() );
        assertEquals( URI.create( "http://127.0.0.1:8080/api/health" ), c.probeUrl() );
    }

    @Test
    void theVersionOverrideDefaultsToTheReleaseVersion() {
        assertEquals( com.wikantik.api.Release.VERSTR, HaConfig.version( new Properties() ) );
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.version", "   " );
        assertEquals( com.wikantik.api.Release.VERSTR, HaConfig.version( p ), "blank means the release version" );
        p.setProperty( "wikantik.ha.version", " 9.9.9-e2e " );
        assertEquals( "9.9.9-e2e", HaConfig.version( p ) );
    }

    @Test
    void leaseModeDefaultsToAOneSecondPoll() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "lease" );
        p.setProperty( "wikantik.ha.holderId", "x" );
        assertEquals( Duration.ofSeconds( 1 ), HaConfig.from( p ).poll() );
    }

    @Test
    void theReadinessGraceDefaultsToTwoSecondsAndIsParsed() {
        assertEquals( Duration.ofMillis( 2_000 ), HaConfig.from( new Properties() ).readinessGrace() );
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "lease" );
        p.setProperty( "wikantik.ha.holderId", "x" );
        assertEquals( Duration.ofMillis( 2_000 ), HaConfig.from( p ).readinessGrace() );
        p.setProperty( "wikantik.ha.drain.readinessGraceMillis", "750" );
        assertEquals( Duration.ofMillis( 750 ), HaConfig.from( p ).readinessGrace() );
        p.setProperty( "wikantik.ha.drain.readinessGraceMillis", "0" );
        assertEquals( Duration.ZERO, HaConfig.from( p ).readinessGrace(), "0 turns the grace off" );
        p.setProperty( "wikantik.ha.drain.readinessGraceMillis", "-1" );
        assertThrows( IllegalArgumentException.class, () -> HaConfig.from( p ) );
        p.setProperty( "wikantik.ha.drain.readinessGraceMillis", "soon" );
        assertThrows( IllegalArgumentException.class, () -> HaConfig.from( p ) );
    }

    @Test
    void leaseModeIsParsed() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "Lease" );
        assertEquals( HaMode.LEASE, HaConfig.from( p ).mode() );
    }

    @Test
    void unknownModeIsRefused() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "cluster" );
        assertTrue( assertThrows( IllegalArgumentException.class, () -> HaConfig.from( p ) )
                .getMessage().contains( "wikantik.ha.mode" ) );
    }

    private static Properties lease() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "lease" );
        return p;
    }

    @Test
    void blankHolderIdIsHostPlusRandom() {
        final String a = HaConfig.from( lease() ).holderId();
        final String b = HaConfig.from( lease() ).holderId();
        assertTrue( a.matches( "^.+-[0-9a-f]{8}$" ), a );
        assertNotEquals( a, b );
    }

    @Test
    void configuredHolderIdIsAPrefixWithAFreshSuffixAtEveryStart() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "lease" );
        p.setProperty( "wikantik.ha.holderId", " blue " );
        final String a = HaConfig.from( p ).holderId();
        final String b = HaConfig.from( p ).holderId();
        assertTrue( a.matches( "^blue-[0-9a-f]{8}$" ), a );
        assertTrue( b.matches( "^blue-[0-9a-f]{8}$" ), b );
        assertNotEquals( a, b, "two containers (or two starts) with the same configured id are different holders" );
    }

    @Test
    void deadlineNotBelowLeaseIsRefused() {
        final Properties p = lease();
        p.setProperty( "wikantik.ha.lease.deadlineSeconds", "30" );
        assertNamesBothKeys( p );
    }

    @Test
    void renewNotBelowDeadlineIsRefused() {
        final Properties p = lease();
        p.setProperty( "wikantik.ha.lease.renewSeconds", "20" );
        assertNamesBothKeys( p );
    }

    // ---- final review M-2: single mode does no lease-mode work ---------------------------------------------------

    @Test
    void singleModeIgnoresBadLeaseSettings() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.lease.deadlineSeconds", "40" );     // not below the lease
        p.setProperty( "wikantik.ha.standby.pollSeconds", "soon" );     // not a number
        p.setProperty( "wikantik.ha.probeUrl", "http://bad host/x" );   // not a URI
        final HaConfig c = assertDoesNotThrow( () -> HaConfig.from( p ) );
        assertEquals( HaMode.SINGLE, c.mode() );
        assertEquals( Duration.ofSeconds( 20 ), c.deadline(), "single mode keeps the defaults" );
    }

    @Test
    void leaseModeStillRefusesABadProbeUrl() {
        final Properties p = lease();
        p.setProperty( "wikantik.ha.probeUrl", "http://bad host/x" );
        assertThrows( IllegalArgumentException.class, () -> HaConfig.from( p ) );
    }

    @Test
    void singleModeNeverLooksUpTheHostName() {
        final java.util.concurrent.atomic.AtomicInteger lookups = new java.util.concurrent.atomic.AtomicInteger();
        final HaConfig.HostName counting = () -> {
            lookups.incrementAndGet();
            return "host";
        };
        HaConfig.from( new Properties(), counting );
        assertEquals( 0, lookups.get(), "InetAddress.getLocalHost() can block on DNS" );
        assertTrue( HaConfig.from( lease(), counting ).holderId().startsWith( "host-" ) );
        assertEquals( 1, lookups.get() );
    }

    private static void assertNamesBothKeys( final Properties p ) {
        final String msg = assertThrows( IllegalArgumentException.class, () -> HaConfig.from( p ) ).getMessage();
        assertTrue( msg.contains( "wikantik.ha.lease.renewSeconds" ), msg );
        assertTrue( msg.contains( "wikantik.ha.lease.deadlineSeconds" ), msg );
        assertTrue( msg.contains( "wikantik.ha.lease.seconds" ), msg );
    }
}
