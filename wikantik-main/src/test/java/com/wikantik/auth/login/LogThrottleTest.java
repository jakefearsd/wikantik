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
package com.wikantik.auth.login;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LogThrottleTest {

    private final AtomicLong now = new AtomicLong( 1_000L );
    private final LogThrottle throttle = new LogThrottle( Duration.ofMinutes( 1 ), now::get );

    private void advance( final Duration d ) {
        now.addAndGet( d.toNanos() );
    }

    @Test
    void theFirstOccurrenceIsPermittedWithNothingHeld() {
        assertEquals( 0, throttle.permit() );
    }

    @Test
    void occurrencesInsideTheMinuteAreHeldAndCountedInTheNextPermittedOne() {
        assertEquals( 0, throttle.permit() );
        advance( Duration.ofSeconds( 10 ) );
        assertEquals( LogThrottle.HELD, throttle.permit() );
        advance( Duration.ofSeconds( 49 ) );
        assertEquals( LogThrottle.HELD, throttle.permit() );
        advance( Duration.ofSeconds( 1 ) );
        assertEquals( 2, throttle.permit(), "a minute after the last permitted one: says how many were held" );
        assertEquals( LogThrottle.HELD, throttle.permit(), "and the next minute starts again" );
    }

    @Test
    void theCountStartsAgainAfterEachPermittedOne() {
        throttle.permit();
        throttle.permit();
        advance( Duration.ofMinutes( 1 ) );
        assertEquals( 1, throttle.permit() );
        advance( Duration.ofMinutes( 5 ) );
        assertEquals( 0, throttle.permit() );
    }

    @Test
    void resetPermitsTheNextOccurrence() {
        throttle.permit();
        throttle.reset();
        assertEquals( 0, throttle.permit() );
    }

    @Test
    void aClockNearOverflowStillCompares() {
        now.set( Long.MAX_VALUE - Duration.ofSeconds( 30 ).toNanos() );
        assertEquals( 0, throttle.permit() );
        advance( Duration.ofSeconds( 40 ) );   // wraps past Long.MAX_VALUE, like System.nanoTime may
        assertEquals( LogThrottle.HELD, throttle.permit() );
        advance( Duration.ofSeconds( 20 ) );
        assertEquals( 1, throttle.permit() );
    }
}
