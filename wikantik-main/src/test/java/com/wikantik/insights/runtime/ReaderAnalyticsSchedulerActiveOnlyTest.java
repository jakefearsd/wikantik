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
package com.wikantik.insights.runtime;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Audit row S5. */
class ReaderAnalyticsSchedulerActiveOnlyTest {

    @Test
    void doesNothingWhileNotActive() {
        final AtomicInteger runs = new AtomicInteger();
        final ReaderAnalyticsScheduler s = new ReaderAnalyticsScheduler( runs::incrementAndGet, 5, 5, TimeUnit.MINUTES );
        s.setMayRun( () -> false );
        s.tick();
        assertEquals( 0, runs.get() );
    }

    @Test
    void runsWhenActive() {
        final AtomicInteger runs = new AtomicInteger();
        final AtomicBoolean active = new AtomicBoolean( false );
        final ReaderAnalyticsScheduler s = new ReaderAnalyticsScheduler( runs::incrementAndGet, 5, 5, TimeUnit.MINUTES );
        s.setMayRun( active::get );
        s.tick();
        active.set( true );
        s.tick();
        assertEquals( 1, runs.get() );
    }
}
