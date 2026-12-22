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
package com.wikantik.auth.sso;

import com.wikantik.auth.sso.OidcDiscoverySelfCheck.FetchResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whether the provider answers, asked before a browser is sent there and remembered briefly. */
class SsoProviderCheckTest {

    private final AtomicInteger fetches = new AtomicInteger();
    private final AtomicBoolean down = new AtomicBoolean();
    private final AtomicInteger status = new AtomicInteger( 200 );
    private final AtomicLong now = new AtomicLong( -5 );
    private final SsoProviderCheck check = new SsoProviderCheck( "https://idp.example", uri -> {
        fetches.incrementAndGet();
        if( down.get() ) {
            throw new IOException( "refused" );
        }
        return new FetchResult( status.get(), "{}" );
    }, now::get );

    @Test
    void anAnsweringProviderIsAskedOncePerMinute() {
        assertTrue( check.isReachable() );
        assertTrue( check.isReachable() );
        assertEquals( 1, fetches.get() );
        now.addAndGet( Duration.ofSeconds( 61 ).toNanos() );
        assertTrue( check.isReachable() );
        assertEquals( 2, fetches.get() );
    }

    @Test
    void anOutageIsRememberedForAFewSecondsAndThenAskedAgain() {
        down.set( true );
        assertFalse( check.isReachable() );
        assertEquals( 2, fetches.get(), "one retry, so a single dropped connection is not an outage" );
        assertFalse( check.isReachable() );
        assertEquals( 2, fetches.get() );
        down.set( false );
        now.addAndGet( Duration.ofSeconds( 16 ).toNanos() );
        assertTrue( check.isReachable() );
    }

    @Test
    void anErrorAnswerIsAnOutage() {
        status.set( 503 );
        assertFalse( check.isReachable() );
    }

    /** One slow provider must not tie up a request thread per waiting reader. */
    @Test
    void whileOneRequestAsksTheOthersDoNotWait() throws Exception {
        final var asked = new java.util.concurrent.CountDownLatch( 1 );
        final var answer = new java.util.concurrent.CountDownLatch( 1 );
        final SsoProviderCheck slow = new SsoProviderCheck( "https://idp.example", uri -> {
            fetches.incrementAndGet();
            asked.countDown();
            answer.await();
            return new FetchResult( 200, "{}" );
        }, now::get );
        final Thread first = Thread.ofVirtual().start( slow::isReachable );
        asked.await();

        assertTrue( org.junit.jupiter.api.Assertions.assertTimeoutPreemptively( Duration.ofSeconds( 5 ), slow::isReachable ) );
        assertEquals( 1, fetches.get() );
        answer.countDown();
        first.join();
    }
}
