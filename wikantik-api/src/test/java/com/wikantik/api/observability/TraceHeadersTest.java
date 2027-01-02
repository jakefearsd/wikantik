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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TraceHeadersTest {

    @AfterEach
    void clear() {
        ThreadContext.remove( "trace.id" );
    }

    /** Work with no request behind it makes a trace id of its own (ICL-20). */
    @Test
    void withoutATraceIdInScopeOneIsMade() {
        final Map< String, String > h = TraceHeaders.outbound();
        final String id = h.get( "X-Correlation-Id" );
        assertTrue( id.matches( "[0-9a-f]{32}" ), id );
        assertTrue( h.get( "traceparent" ).startsWith( "00-" + id + "-" ), h.toString() );
        assertNotEquals( id, TraceHeaders.outbound().get( "X-Correlation-Id" ) );
        assertNull( ThreadContext.get( "trace.id" ), "the caller's log context is left alone" );
    }

    @Test
    void hexTraceIdYieldsCorrelationIdAndTraceparent() {
        final String id = "4bf92f3577b34da6a3ce929d0e0e4736";
        ThreadContext.put( "trace.id", id );
        final Map< String, String > h = TraceHeaders.outbound();
        assertEquals( id, h.get( "X-Correlation-Id" ) );
        assertTrue( h.get( "traceparent" ).matches( "00-" + id + "-[0-9a-f]{16}-01" ), h.get( "traceparent" ) );
        assertFalse( h.get( "traceparent" ).contains( "-0000000000000000-" ) );
    }

    @Test
    void nonHexTraceIdYieldsOnlyCorrelationId() {
        ThreadContext.put( "trace.id", "my-corr.id:1" );
        final Map< String, String > h = TraceHeaders.outbound();
        assertEquals( Map.of( "X-Correlation-Id", "my-corr.id:1" ), h );
    }

    @Test
    void uppercaseHexIsNotTreatedAsTraceparentId() {
        ThreadContext.put( "trace.id", "4BF92F3577B34DA6A3CE929D0E0E4736" );
        assertFalse( TraceHeaders.outbound().containsKey( "traceparent" ) );
    }

    @Test
    void sloBucketsAreFreshCopies() {
        final var a = LatencyBuckets.slo();
        assertEquals( 10, a.length );
        a[ 0 ] = null;
        assertNotNull( LatencyBuckets.slo()[ 0 ] );
    }
}
