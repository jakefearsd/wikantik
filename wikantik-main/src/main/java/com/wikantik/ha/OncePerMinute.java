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

/**
 * A log line (or the stack trace on it) that is written at most once a minute, measured on the monotonic clock the
 * caller passes in. Not thread-safe: each instance belongs to one thread (the HA tick thread).
 */
final class OncePerMinute {

    private static final long EVERY = Duration.ofMinutes( 1 ).toNanos();

    private boolean logged;
    private long last;

    /** True when nothing was logged yet, or a minute has passed since {@link #mark}. */
    boolean due( final long now ) {
        return !logged || now - last >= EVERY;
    }

    /** Records that it was logged at {@code now}. */
    void mark( final long now ) {
        logged = true;
        last = now;
    }
}
