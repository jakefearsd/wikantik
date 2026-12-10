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
package com.wikantik.rest;

import com.github.benmanes.caffeine.cache.Ticker;
import com.wikantik.auth.SlidingWindowCounter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the password-reset throttle: 3 accepted per email per hour, case-insensitive, sliding one-hour window. */
class PasswordResetFlowThrottleTest {

    private final AtomicLong nanos = new AtomicLong();
    private final Ticker ticker = nanos::get;

    @BeforeEach
    void installClock() {
        PasswordResetFlow.useAttemptsForTest( new SlidingWindowCounter( Duration.ofHours( 1 ), ticker ) );
    }

    @AfterEach
    void restoreClock() {
        PasswordResetFlow.useAttemptsForTest( new SlidingWindowCounter( Duration.ofHours( 1 ) ) );
    }

    private void advance( final long amount, final TimeUnit unit ) {
        nanos.addAndGet( unit.toNanos( amount ) );
    }

    @Test
    void theFourthRequestWithinTheHourIsRefused() {
        for( int i = 0; i < 3; i++ ) {
            assertTrue( PasswordResetFlow.admitAttempt( "a@example.com" ), "request " + ( i + 1 ) );
        }
        assertFalse( PasswordResetFlow.admitAttempt( "a@example.com" ) );
        assertTrue( PasswordResetFlow.admitAttempt( "b@example.com" ), "another email has its own budget" );
    }

    @Test
    void theEmailKeyIsCaseInsensitive() {
        assertTrue( PasswordResetFlow.admitAttempt( "Mixed@Example.com" ) );
        assertTrue( PasswordResetFlow.admitAttempt( "mixed@example.COM" ) );
        assertTrue( PasswordResetFlow.admitAttempt( "MIXED@EXAMPLE.COM" ) );
        assertFalse( PasswordResetFlow.admitAttempt( "mixed@example.com" ) );
    }

    @Test
    void aRefusedRequestIsNotCountedAndOldAttemptsAgeOut() {
        assertTrue( PasswordResetFlow.admitAttempt( "a@example.com" ) );
        advance( 30, TimeUnit.MINUTES );
        assertTrue( PasswordResetFlow.admitAttempt( "a@example.com" ) );
        assertTrue( PasswordResetFlow.admitAttempt( "a@example.com" ) );
        assertFalse( PasswordResetFlow.admitAttempt( "a@example.com" ) );

        advance( 30, TimeUnit.MINUTES );        // the first attempt is exactly an hour old: still counts
        assertFalse( PasswordResetFlow.admitAttempt( "a@example.com" ) );
        advance( 1, TimeUnit.MILLISECONDS );    // now it is strictly older than an hour
        assertTrue( PasswordResetFlow.admitAttempt( "a@example.com" ) );
        assertFalse( PasswordResetFlow.admitAttempt( "a@example.com" ) );
    }
}
