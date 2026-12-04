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
package com.wikantik.jdbc.guard;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicLong;

/** Process-wide holder of the installed {@link WriteGuard}, plus the refusal counter. */
public final class WriteGuards {

    /** What {@link #install} returns: an {@link AutoCloseable} whose {@code close()} throws nothing. */
    public interface Installed extends AutoCloseable {
        @Override
        void close();
    }

    private static volatile WriteGuard current = WriteGuard.OPEN;
    private static final AtomicLong REFUSALS = new AtomicLong();

    private WriteGuards() {
    }

    /** The installed guard; {@link WriteGuard#OPEN} unless lease mode installed one. */
    public static WriteGuard current() {
        return current;
    }

    /** Installs {@code g}; closing the result restores the previous guard. */
    public static Installed install( final WriteGuard g ) {
        final WriteGuard previous;
        synchronized ( WriteGuards.class ) {
            previous = current;
            current = g;
        }
        return () -> {
            synchronized ( WriteGuards.class ) {
                current = previous;
            }
        };
    }

    /** {@code ds} itself in single mode or if already guarded; otherwise a guarded wrapper over it. */
    public static DataSource wrap( final DataSource ds ) {
        final WriteGuard g = current;
        if ( g == WriteGuard.OPEN || ds instanceof GuardedDataSource ) {
            return ds;
        }
        return new GuardedDataSource( ds, g );
    }

    /** Refused writes counted so far, by either the statement check or the server. */
    public static long refusals() {
        return REFUSALS.get();
    }

    /** Counts one refused write. */
    public static void countRefusal() {
        REFUSALS.incrementAndGet();
    }
}
