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
package com.wikantik.knowledge.eval;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Audit row S7: no bundle-eval row is written while the container is not active. */
class BundleEvalSchedulerActiveOnlyTest {

    private static final Path CORPUS = Path.of( "..", "eval", "bundle-corpus", "queries.csv" );
    private static final BundleEvalThresholds FLOORS = new BundleEvalThresholds( 0.35, 0.30, 0.40, 0.45 );

    private final AtomicInteger written = new AtomicInteger();

    private BundleEvalScheduler scheduler() {
        return new BundleEvalScheduler( q -> List.of(), CORPUS, FLOORS, run -> written.incrementAndGet(), "t", 5, 0 );
    }

    @Test
    void doesNothingWhileNotActive() {
        final BundleEvalScheduler s = scheduler();
        s.setMayRun( () -> false );
        s.runOnce();
        assertEquals( 0, written.get() );
    }

    @Test
    void runsWhenActive() {
        final AtomicBoolean active = new AtomicBoolean( false );
        final BundleEvalScheduler s = scheduler();
        s.setMayRun( active::get );
        s.runOnce();
        active.set( true );
        s.runOnce();
        assertEquals( 1, written.get() );
    }
}
