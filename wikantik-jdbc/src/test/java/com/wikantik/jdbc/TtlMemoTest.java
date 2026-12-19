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
package com.wikantik.jdbc;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TtlMemoTest {

    private final AtomicLong clock = new AtomicLong();
    private final AtomicInteger loads = new AtomicInteger();

    @Test
    void loadsOncePerKeyUntilTheTtlElapsesThenAgain() {
        final TtlMemo< String, Integer > memo = new TtlMemo<>( Duration.ofSeconds( 30 ), 8, clock::get );
        assertEquals( 1, memo.get( "a", loads::incrementAndGet ) );
        assertEquals( 1, memo.get( "a", loads::incrementAndGet ) );
        assertEquals( 2, memo.get( "b", loads::incrementAndGet ), "keys are independent" );
        clock.addAndGet( Duration.ofSeconds( 31 ).toNanos() );
        assertEquals( 3, memo.get( "a", loads::incrementAndGet ), "after the TTL it is computed again" );
        assertEquals( 3, memo.get( "a", loads::incrementAndGet ) );
    }

    @Test
    void invalidateAllForcesAReload() {
        final TtlMemo< String, Integer > memo = new TtlMemo<>( Duration.ofSeconds( 30 ), 8, clock::get );
        assertEquals( 1, memo.get( "a", loads::incrementAndGet ) );
        memo.invalidateAll();
        assertEquals( 2, memo.get( "a", loads::incrementAndGet ) );
    }

    @Test
    void aFailedLoadCachesNothing() {
        final TtlMemo< String, Integer > memo = new TtlMemo<>( Duration.ofSeconds( 30 ), 8, clock::get );
        assertThrows( IllegalStateException.class, () -> memo.get( "a", () -> { throw new IllegalStateException( "db down" ); } ) );
        assertEquals( 1, memo.get( "a", loads::incrementAndGet ) );
    }

    @Test
    void aLoadThatStartedBeforeAnInvalidationIsNotServedAfterIt() {
        final TtlMemo< String, Integer > memo = new TtlMemo<>( Duration.ofSeconds( 30 ), 8, clock::get );
        // The loader itself invalidates (a write landing mid-load): its result must not outlive that write.
        assertEquals( 1, memo.get( "a", () -> {
            memo.invalidateAll();
            return loads.incrementAndGet();
        } ) );
        assertEquals( 2, memo.get( "a", loads::incrementAndGet ) );
    }

    @Test
    void isBounded() {
        final TtlMemo< Integer, Integer > memo = new TtlMemo<>( Duration.ofSeconds( 30 ), 2, clock::get );
        memo.get( 1, loads::incrementAndGet );
        memo.get( 2, loads::incrementAndGet );
        memo.get( 3, loads::incrementAndGet );   // clears, then holds only 3
        assertEquals( 4, memo.get( 1, loads::incrementAndGet ), "the oldest entries were dropped at the bound" );
    }

    @Test
    void rejectsNonsenseBounds() {
        assertThrows( IllegalArgumentException.class, () -> new TtlMemo<>( Duration.ofSeconds( 1 ), 0 ) );
    }
}
