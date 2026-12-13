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
package com.wikantik.its;

import org.junit.jupiter.api.function.ThrowingSupplier;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Predicate;

/**
 * The one bounded poll for integration tests that wait on asynchronous server work (an index catching up, an audit
 * row being written). It checks first, sleeps only between attempts, and on timeout fails with what it was waiting
 * for and the last value seen, so a red run says what the server answered.
 */
public final class Await {

    private Await() {
    }

    /**
     * Calls {@code probe} until {@code done} accepts its result or {@code budget} has elapsed, sleeping
     * {@code interval} between attempts (never after the last one the budget allows). The probe runs at least once.
     * An exception from the probe is not fatal: it is remembered and the probe is retried; an {@link Error} (an
     * assertion in the probe, say) propagates at once. An interrupt restores the thread's interrupt flag and fails.
     *
     * @param what    what is awaited, completing "waiting for ..." in the failure message
     * @param budget  the longest the wait may take
     * @param interval the pause between attempts
     * @param probe   fetches the current value
     * @param done    whether the value is the one awaited
     * @return the first value {@code done} accepted
     * @throws AssertionError when the budget elapses first; the message carries the last value and, when the probe
     *                        threw on its last attempt, that exception is the cause
     */
    public static < T > T until( final String what, final Duration budget, final Duration interval,
                                 final ThrowingSupplier< T > probe, final Predicate< T > done ) {
        final long deadline = System.nanoTime() + budget.toNanos();
        T last = null;
        Throwable lastFailure = null;
        while ( true ) {
            try {
                last = probe.get();
                lastFailure = null;
                if ( done.test( last ) ) {
                    return last;
                }
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new AssertionError( "Interrupted while waiting for " + what + "; last=" + describe( last ), e );
            } catch ( final Error e ) {
                throw e;
            } catch ( final Throwable e ) {
                lastFailure = e;
            }
            if ( System.nanoTime() + interval.toNanos() >= deadline ) {
                break;
            }
            try {
                Thread.sleep( interval.toMillis() );
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new AssertionError( "Interrupted while waiting for " + what + "; last=" + describe( last ), e );
            }
        }
        throw new AssertionError( "Timed out after " + seconds( budget ) + " waiting for " + what + "; last="
            + describe( last ) + ( lastFailure == null ? "" : "; the last probe attempt threw " + lastFailure ),
            lastFailure );
    }

    private static String seconds( final Duration budget ) {
        final long ms = budget.toMillis();
        return ms % 1000 == 0 ? ( ms / 1000 ) + "s" : ms + "ms";
    }

    /** An HTTP response reads as its status and body; anything else as its {@code toString}. */
    private static String describe( final Object value ) {
        if ( value instanceof HttpResponse< ? > r ) {
            return r.statusCode() + " " + r.body();
        }
        return String.valueOf( value );
    }
}
