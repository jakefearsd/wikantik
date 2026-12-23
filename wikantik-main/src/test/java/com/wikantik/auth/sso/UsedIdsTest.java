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

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** How long an id counts as used, and what happens when there are too many. */
class UsedIdsTest {

    private static final Duration KEPT = Duration.ofMinutes( 10 );

    private Instant now = Instant.parse( "2026-12-23T12:00:00Z" );
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone( final ZoneId zone ) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };
    private final UsedIds ids = new UsedIds( clock, KEPT, 3 );

    @Test
    void anIdIsUsedForTheWholeTime() {
        ids.use( "a" );
        now = now.plus( KEPT );
        assertThrows( IllegalArgumentException.class, () -> ids.use( "a" ) );
        now = now.plusMillis( 1 );
        assertDoesNotThrow( () -> ids.use( "a" ) );
    }

    /** Forgetting the oldest would let its message be used again. */
    @Test
    void aFullMemoryRefusesAndForgetsNothing() {
        ids.use( "a" );
        now = now.plusSeconds( 1 );
        ids.use( "b" );
        ids.use( "c" );
        assertThrows( IllegalStateException.class, () -> ids.use( "d" ) );
        for( final String known : new String[] { "a", "b", "c" } ) {
            assertThrows( IllegalArgumentException.class, () -> ids.use( known ), known );
        }
        now = now.plus( KEPT );
        assertDoesNotThrow( () -> ids.use( "d" ), "the first one's time is over" );
        assertThrows( IllegalArgumentException.class, () -> ids.use( "b" ) );
    }

    @Test
    void longIdsAreToldApart() {
        final String longId = "x".repeat( 1_000_000 );
        ids.use( longId );
        assertThrows( IllegalArgumentException.class, () -> ids.use( longId ) );
        assertDoesNotThrow( () -> ids.use( longId + "y" ) );
    }

    @Test
    void aMessageNeedsAnId() {
        assertThrows( IllegalArgumentException.class, () -> ids.use( null ) );
    }
}
