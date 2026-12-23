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

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Lets a repeated log line through at most once per period and counts the ones it held back, so a failure any caller
 * can trigger (a made-up cookie during a database outage) cannot grow the log at that caller's rate.
 */
public final class LogThrottle {

    /** {@link #permit()} returns this when the occurrence is to be held back. */
    public static final long HELD = -1;

    private final long periodNanos;
    private final LongSupplier nanoClock;
    private boolean permittedBefore;
    private long nextPermitted;
    private long held;

    public LogThrottle( final Duration period, final LongSupplier nanoClock ) {
        this.periodNanos = period.toNanos();
        this.nanoClock = nanoClock;
    }

    /**
     * Records one occurrence.
     *
     * @return {@link #HELD} when it falls inside the period after the last permitted one; otherwise how many were held
     *         back since then (to say in the line that is now logged)
     */
    public synchronized long permit() {
        final long now = nanoClock.getAsLong();
        if( permittedBefore && now - nextPermitted < 0 ) {
            held++;
            return HELD;
        }
        final long count = held;
        held = 0;
        permittedBefore = true;
        nextPermitted = now + periodNanos;
        return count;
    }

    /** Forgets every occurrence, so the next one is permitted. */
    synchronized void reset() {
        permittedBefore = false;
        held = 0;
    }
}
