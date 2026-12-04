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

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The requests the role filter let through and that are still inside the chain, and among them those that can write
 * (not GET, HEAD or OPTIONS, or under {@code /api/collab}); a planned handover waits for the writes only, since a
 * draining container keeps serving reads. The filter's pass list (health, readiness, drain, metrics,
 * {@code /admin/ha}) is never counted, and neither is a parked async request (a co-editing long-poll) once it has left
 * the chain. Lives here rather than in the filter so the engine can hand it to {@link Drain} without depending on the
 * web layer.
 */
public final class InFlightRequests {

    private static final AtomicInteger ALL = new AtomicInteger();
    private static final AtomicInteger WRITES = new AtomicInteger();

    private InFlightRequests() {
    }

    /** A counted request entered the chain; {@code writes} when it can write. */
    public static void enter( final boolean writes ) {
        ALL.incrementAndGet();
        if ( writes ) {
            WRITES.incrementAndGet();
        }
    }

    /** A counted request left the chain; {@code writes} as given to {@link #enter}. */
    public static void leave( final boolean writes ) {
        if ( writes ) {
            WRITES.decrementAndGet();
        }
        ALL.decrementAndGet();
    }

    /** Every counted request in the chain. */
    public static int count() {
        return ALL.get();
    }

    /** The counted requests in the chain that can write. */
    public static int writes() {
        return WRITES.get();
    }
}
