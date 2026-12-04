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

import java.time.Duration;

/** A monotonic clock the test moves by hand; starts far from zero so no code can lean on an origin. */
final class FakeClock implements MonotonicClock {

    static final long ORIGIN = 1_000_000_000_000L;

    private long nanos = ORIGIN;

    @Override
    public synchronized long nanoTime() {
        return nanos;
    }

    synchronized void advance( final Duration d ) {
        nanos += d.toNanos();
    }

    /** Moves to {@code s} seconds after the origin. */
    synchronized void at( final long s ) {
        final long target = ORIGIN + Duration.ofSeconds( s ).toNanos();
        if ( target < nanos ) throw new IllegalStateException( "a monotonic clock never goes back" );
        nanos = target;
    }

    synchronized long seconds() {
        return Duration.ofNanos( nanos - ORIGIN ).toSeconds();
    }
}
