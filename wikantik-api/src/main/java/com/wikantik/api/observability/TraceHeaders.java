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
package com.wikantik.api.observability;

import org.apache.logging.log4j.ThreadContext;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Outbound trace propagation headers for calls to other Simple Agility stack members (SA-6).
 * Reads the {@code trace.id} set per request by the correlation filter.
 */
public final class TraceHeaders {

    /** ThreadContext key carrying the request's trace id. */
    public static final String TRACE_ID_KEY = "trace.id";
    public static final String HEADER_CORRELATION_ID = "X-Correlation-Id";
    public static final String HEADER_TRACEPARENT = "traceparent";

    private TraceHeaders() {}

    /**
     * Headers to add to a call to another product of the suite, and to nothing else: a vendor or a crawled site must
     * not see the suite's trace ids (ICL-20). Work with no request behind it, so no trace id in scope, makes one. The
     * trace id travels as {@link #HEADER_CORRELATION_ID}; when it is 32 lower-case hex digits it also yields a W3C {@link #HEADER_TRACEPARENT}
     * (sampled flag set) with a fresh random span id on each call.
     *
     * @return an immutable map
     */
    public static Map< String, String > outbound() {
        final String inScope = ThreadContext.get( TRACE_ID_KEY );
        final String id = inScope == null || inScope.isEmpty() ? newTraceId() : inScope;
        if ( id.length() == 32 && isLowerHex( id ) ) {
            return Map.of( HEADER_CORRELATION_ID, id,
                    HEADER_TRACEPARENT, "00-" + id + "-" + randomSpanId() + "-01" );
        }
        return Map.of( HEADER_CORRELATION_ID, id );
    }

    /** A new random W3C trace id: 32 lower-case hex digits, never all zeros. */
    public static String newTraceId() {
        final ThreadLocalRandom rnd = ThreadLocalRandom.current();
        long hi;
        long lo;
        do {
            hi = rnd.nextLong();
            lo = rnd.nextLong();
        } while ( hi == 0L && lo == 0L );
        return String.format( "%016x%016x", hi, lo );
    }

    private static boolean isLowerHex( final String s ) {
        for ( int i = 0; i < s.length(); i++ ) {
            final char c = s.charAt( i );
            if ( !( c >= '0' && c <= '9' || c >= 'a' && c <= 'f' ) ) {
                return false;
            }
        }
        return true;
    }

    private static String randomSpanId() {
        long v;
        do {
            v = ThreadLocalRandom.current().nextLong();
        } while ( v == 0L );
        return String.format( "%016x", v );
    }
}
