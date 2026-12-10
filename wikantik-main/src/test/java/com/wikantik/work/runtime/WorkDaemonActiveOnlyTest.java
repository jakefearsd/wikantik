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
package com.wikantik.work.runtime;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Audit row S3: the daemon loop runs a cycle only while active; the thread and schedule survive a role change. */
class WorkDaemonActiveOnlyTest {

    @Test
    void doesNothingWhileNotActive() throws Exception {
        final AtomicInteger cycles = new AtomicInteger();
        try( final WorkDaemon d = new WorkDaemon( "t-standby", Duration.ofMillis( 10 ), cycles::incrementAndGet, "stopped",
                org.apache.logging.log4j.LogManager.getLogger( WorkDaemonActiveOnlyTest.class ), () -> false ) ) {
            d.start();
            Thread.sleep( 200 ); // sleep kept: negative check, no cycle while not active
            assertEquals( 0, cycles.get() );
            assertTrue( d.alive(), "the thread keeps running on a standby" );
        }
    }

    @Test
    void runsWhenActive() throws Exception {
        final AtomicBoolean active = new AtomicBoolean( false );
        final CountDownLatch ran = new CountDownLatch( 1 );
        try( final WorkDaemon d = new WorkDaemon( "t-active", Duration.ofMillis( 10 ), ran::countDown, "stopped",
                org.apache.logging.log4j.LogManager.getLogger( WorkDaemonActiveOnlyTest.class ), active::get ) ) {
            d.start();
            Thread.sleep( 100 ); // sleep kept: negative check, no cycle before activation
            assertEquals( 1, ran.getCount(), "not yet active: no cycle" );
            active.set( true );
            assertTrue( ran.await( 5, TimeUnit.SECONDS ) );
        }
    }
}
