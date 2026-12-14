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
package com.wikantik.testing;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Runs one seeded generator test's cases on several streams at once. A long generator test otherwise holds one of the
 * module's forks after every other class has finished; a deep run ({@link Fuzz#deep()}) therefore splits its cases over
 * {@link #STREAMS} streams, and the gate runs one stream. Stream 0 uses the seed the test wrote, stream {@code n} that
 * seed + {@code n} (pass {@code Fuzz.seed( written + stream )}), so the gate's case set is the one it always was.
 * Everything a stream touches must be created inside its body (generators, {@code Random}, builders) or be immutable or
 * thread-safe; the body gets only its stream index and its share of the cases.
 */
public final class FuzzStreams {

    /**
     * Streams in a deep run. Two, not more: the module runs 0.5C forks and runOrder=balanced starts the longest
     * classes, these among them, together, so 8 forks x 2 streams fill the cores; at 4 the oversubscription broke
     * the wall-clock linear-time budgets running beside them.
     */
    public static final int STREAMS_DEEP = 2;

    /** The number of streams for this run: {@link #STREAMS_DEEP} when deep, one in the gate. */
    public static final int STREAMS = Fuzz.deep() ? STREAMS_DEEP : 1;

    private FuzzStreams() {
    }

    /** One stream's work: check {@code share} cases on stream {@code stream}; return what it found. */
    @FunctionalInterface
    public interface Body< R > {
        R run( int stream, int share ) throws Exception;
    }

    /** Runs {@code body} on {@link #STREAMS} streams with {@code cases} split between them; results in stream order. */
    public static < R > List< R > run( final int cases, final Body< R > body ) {
        return run( STREAMS, cases, body );
    }

    /**
     * Runs {@code body} on {@code streams} streams at once, stream {@code s} with its share of {@code cases} (the
     * shares differ by at most one and sum to {@code cases}). A stream's failure is rethrown here naming the stream
     * and {@link Fuzz#reproduce()}, with the stream's own exception as the cause.
     */
    public static < R > List< R > run( final int streams, final int cases, final Body< R > body ) {
        try ( ExecutorService pool = Executors.newFixedThreadPool( streams ) ) {
            final List< Future< R > > running = new ArrayList<>();
            for ( int s = 0; s < streams; s++ ) {
                final int stream = s;
                final int share = cases / streams + ( s < cases % streams ? 1 : 0 );
                running.add( pool.submit( () -> body.run( stream, share ) ) );
            }
            final List< R > out = new ArrayList<>();
            for ( int s = 0; s < streams; s++ ) {
                try {
                    out.add( running.get( s ).get() );
                } catch ( final InterruptedException e ) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException( "interrupted waiting for stream " + s, e );
                } catch ( final ExecutionException e ) {
                    final Throwable cause = e.getCause();
                    final String what = "stream " + s + " of " + streams + " failed (" + Fuzz.reproduce() + "): " + cause;
                    if ( cause instanceof AssertionError ) {
                        throw new AssertionError( what, cause );
                    }
                    if ( cause instanceof Error err ) {
                        throw err;
                    }
                    throw new IllegalStateException( what, cause );
                }
            }
            return out;
        }
    }

    /** The index of the first case of stream {@code stream} when {@code cases} are split as {@link #run(int, Body)} does. */
    public static int firstCase( final int stream, final int cases ) {
        return stream * ( cases / STREAMS ) + Math.min( stream, cases % STREAMS );
    }

    /** A bounded, merged problem list: at most {@code limit} entries kept, in stream order, however many were found. */
    public static List< String > merge( final List< List< String > > perStream, final int limit ) {
        final List< String > out = new ArrayList<>();
        for ( final List< String > problems : perStream ) {
            for ( final String p : problems ) {
                if ( out.size() < limit ) {
                    out.add( p );
                }
            }
        }
        return out;
    }
}
