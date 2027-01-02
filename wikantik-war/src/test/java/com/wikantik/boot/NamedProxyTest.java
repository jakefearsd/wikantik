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
package com.wikantik.boot;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who counts as the proxy, while its container comes, goes and changes its address. */
class NamedProxyTest {

    private final AtomicReference< String > address = new AtomicReference<>( "172.18.0.5" );
    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicLong now = new AtomicLong( 1_000_000_000_000L );
    private final NamedProxy proxy = new NamedProxy( "proxy", name -> {
        lookups.incrementAndGet();
        if ( address.get() == null ) {
            throw new UnknownHostException( name );
        }
        return new InetAddress[] { InetAddress.getByName( address.get() ) };
    }, now::get );

    private void later( final int seconds ) {
        now.addAndGet( seconds * 1_000_000_000L );
    }

    @Test
    void itsAddressIsLookedUpOnceAndNotForEveryRequest() {
        for ( int i = 0; i < 100; i++ ) {
            assertTrue( proxy.is( "172.18.0.5" ) );
        }
        assertEquals( 1, lookups.get() );
    }

    @Test
    void strangersDoNotCauseALookupEach() {
        for ( int i = 0; i < 100; i++ ) {
            assertFalse( proxy.is( "172.18.0.9" ) );
        }
        assertTrue( lookups.get() <= 1, lookups.toString() );
    }

    @Test
    void aProxyThatComesBackUnderAnotherAddressIsBelievedAgainAndTheOldAddressIsNot() {
        assertTrue( proxy.is( "172.18.0.5" ) );
        address.set( "172.18.0.7" );
        later( 2 );
        assertTrue( proxy.is( "172.18.0.7" ) );
        assertFalse( proxy.is( "172.18.0.5" ) );
    }

    @Test
    void anOldAddressIsCheckedAgainAfterHalfAMinuteEvenWhenNobodyElseCalls() {
        assertTrue( proxy.is( "172.18.0.5" ) );
        address.set( "172.18.0.7" );
        later( 31 );
        assertFalse( proxy.is( "172.18.0.5" ), "another container may have it now" );
    }

    @Test
    void aFailedLookupKeepsTheLastKnownAddress() {
        assertTrue( proxy.is( "172.18.0.5" ) );
        address.set( null );
        later( 31 );
        assertTrue( proxy.is( "172.18.0.5" ) );
    }

    @Test
    void aProxyThatIsNotThereYetIsFoundLater() {
        address.set( null );
        assertFalse( proxy.is( "172.18.0.5" ) );
        address.set( "172.18.0.5" );
        later( 2 );
        assertTrue( proxy.is( "172.18.0.5" ) );
    }
}
