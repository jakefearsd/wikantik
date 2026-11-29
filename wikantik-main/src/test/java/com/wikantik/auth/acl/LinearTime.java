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
package com.wikantik.auth.acl;

import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * The one linear-time guard for scanners under test: whether {@code run} costs about {@code FACTOR}x more on
 * {@code FACTOR}x the input (linear) rather than {@code FACTOR}^2 x (quadratic). It compares ratios, never absolute
 * milliseconds: a warm-up of both sizes first, the two sizes timed alternately (a slow stretch slows both), the best of
 * {@code ROUNDS} kept per size, and the bound is {@code FACTOR^1.5}, the geometric midpoint between the two. Load can still
 * skew one measurement either way (JIT code arriving mid-measurement once made a quadratic scan look linear in a parallel
 * gate run), so each verdict takes up to {@link #ATTEMPTS} measurements and needs only one clean one: {@link #assertLinear}
 * the lowest ratio, {@link #maxRatio} the highest. Only a generous overall cap ({@link #HANG_GUARD}) is absolute, and it is
 * there to stop a hang, not to measure.
 */
final class LinearTime {

    static final int FACTOR = 4;
    static final int ROUNDS = 5;
    static final int ATTEMPTS = 3;
    static final Duration HANG_GUARD = Duration.ofSeconds( 120 );
    /** A cost under this is timer noise; the ratio is taken against at least this much. */
    private static final double FLOOR_MS = 0.5;

    private LinearTime() {
    }

    /** @return {@code cost(FACTOR * small) / cost(small)}, each the best of {@link #ROUNDS} interleaved runs of {@code run} */
    static double ratio( final IntFunction< String > make, final int small, final Consumer< String > run ) {
        final String a = make.apply( small );
        final String b = make.apply( small * FACTOR );
        // Warm up on both sizes: class loading and JIT are not the cost, and code compiled for one size only must not
        // land mid-measurement and flatter the other.
        for ( int i = 0; i < 2; i++ ) {
            run.accept( a );
            run.accept( b );
        }
        double bestA = Double.MAX_VALUE;
        double bestB = Double.MAX_VALUE;
        for ( int i = 0; i < ROUNDS; i++ ) {
            bestA = Math.min( bestA, millis( run, a ) );
            bestB = Math.min( bestB, millis( run, b ) );
        }
        return bestB / Math.max( bestA, FLOOR_MS );
    }

    static double bound() {
        return Math.pow( FACTOR, 1.5 );
    }

    /** The highest of up to {@link #ATTEMPTS} ratios, stopping at the first over the bound. */
    static double maxRatio( final IntFunction< String > make, final int small, final Consumer< String > run ) {
        double worst = 0;
        for ( int i = 0; i < ATTEMPTS && worst < bound(); i++ ) {
            worst = Math.max( worst, ratio( make, small, run ) );
        }
        return worst;
    }

    /** The lowest of up to {@link #ATTEMPTS} ratios, stopping at the first under the bound. */
    static double minRatio( final IntFunction< String > make, final int small, final Consumer< String > run ) {
        double best = Double.MAX_VALUE;
        for ( int i = 0; i < ATTEMPTS && best >= bound(); i++ ) {
            best = Math.min( best, ratio( make, small, run ) );
        }
        return best;
    }

    /** Fails when {@code run} costs more than linear in the number of units {@code make} repeats. */
    static void assertLinear( final String what, final IntFunction< String > make, final int small, final Consumer< String > run ) {
        final double ratio = assertTimeoutPreemptively( HANG_GUARD, () -> minRatio( make, small, run ) );
        org.junit.jupiter.api.Assertions.assertTrue( ratio < bound(),
                what + ": " + FACTOR + "x the input cost " + ratio + "x the time (linear is about " + FACTOR + ", bound " + bound() + ")" );
    }

    private static double millis( final Consumer< String > run, final String text ) {
        final long start = System.nanoTime();
        run.accept( text );
        return ( System.nanoTime() - start ) / 1e6;
    }
}
