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
        assertEquals( Duration.ofSeconds( 5 ), c.poll() );
        assertEquals( Duration.ofSeconds( 30 ), c.refresh() );
        assertEquals( Duration.ofSeconds( 10 ), c.drain() );
        assertEquals( Duration.ofMinutes( 30 ), c.holdWindow() );
        assertEquals( URI.create( "http://127.0.0.1:8080/api/health" ), c.probeUrl() );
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

    @Test
    void blankHolderIdIsHostPlusRandom() {
        final String a = HaConfig.from( new Properties() ).holderId();
        final String b = HaConfig.from( new Properties() ).holderId();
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
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.lease.deadlineSeconds", "30" );
        assertNamesBothKeys( p );
    }

    @Test
    void renewNotBelowDeadlineIsRefused() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.lease.renewSeconds", "20" );
        assertNamesBothKeys( p );
    }

    private static void assertNamesBothKeys( final Properties p ) {
        final String msg = assertThrows( IllegalArgumentException.class, () -> HaConfig.from( p ) ).getMessage();
        assertTrue( msg.contains( "wikantik.ha.lease.renewSeconds" ), msg );
        assertTrue( msg.contains( "wikantik.ha.lease.deadlineSeconds" ), msg );
        assertTrue( msg.contains( "wikantik.ha.lease.seconds" ), msg );
    }
}
