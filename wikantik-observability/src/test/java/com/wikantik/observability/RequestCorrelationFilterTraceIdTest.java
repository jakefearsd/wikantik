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
package com.wikantik.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.ThreadContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RequestCorrelationFilterTraceIdTest {

    private static final String TID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String VALID_TP = "00-" + TID + "-00f067aa0ba902b7-01";

    private final RequestCorrelationFilter filter = new RequestCorrelationFilter();
    private HttpServletRequest request;
    private HttpServletResponse response;
    private FilterChain chain;

    @BeforeEach
    void setUp() {
        ThreadContext.clearAll();
        request = mock( HttpServletRequest.class );
        response = mock( HttpServletResponse.class );
        chain = mock( FilterChain.class );
        when( request.getMethod() ).thenReturn( "GET" );
        when( request.getRequestURI() ).thenReturn( "/x" );
        when( request.getRemoteAddr() ).thenReturn( "127.0.0.1" );
    }

    private String run( final String traceparent, final String correlationId ) throws Exception {
        when( request.getHeader( "traceparent" ) ).thenReturn( traceparent );
        when( request.getHeader( "X-Correlation-Id" ) ).thenReturn( correlationId );
        final AtomicReference< String > seen = new AtomicReference<>();
        doAnswer( inv -> {
            seen.set( ThreadContext.get( "trace.id" ) );
            return null;
        } ).when( chain ).doFilter( request, response );
        filter.doFilter( request, response, chain );
        assertEquals( seen.get(), captureHeader(), "response header matches trace.id" );
        return seen.get();
    }

    private String captureHeader() {
        final org.mockito.ArgumentCaptor< String > c = org.mockito.ArgumentCaptor.forClass( String.class );
        verify( response ).setHeader( eq( "X-Correlation-Id" ), c.capture() );
        return c.getValue();
    }

    private static void assertMinted( final String id ) {
        assertTrue( id.matches( "[0-9a-f]{32}" ), id );
        assertNotEquals( "0".repeat( 32 ), id );
    }

    @Test
    void validTraceparentWins() throws Exception {
        assertEquals( TID, run( VALID_TP, "other" ) );
    }

    @Test
    void uppercaseTraceparentIsAcceptedAndLowercased() throws Exception {
        assertEquals( TID, run( VALID_TP.toUpperCase(), null ) );
    }

    @Test
    void malformedTraceparentFallsThroughToCorrelationId() throws Exception {
        assertEquals( "abc-123", run( "garbage", "abc-123" ) );
    }

    @Test
    void allZeroTraceIdIsRejected() throws Exception {
        assertEquals( "corr", run( "00-" + "0".repeat( 32 ) + "-00f067aa0ba902b7-01", "corr" ) );
    }

    @Test
    void allZeroParentIdIsRejected() throws Exception {
        assertEquals( "corr", run( "00-" + TID + "-" + "0".repeat( 16 ) + "-01", "corr" ) );
    }

    @Test
    void versionFfIsRejected() throws Exception {
        assertEquals( "corr", run( "ff-" + TID + "-00f067aa0ba902b7-01", "corr" ) );
    }

    @Test
    void correlationIdIsTrimmedAndUsed() throws Exception {
        assertEquals( "a.b_c:d-1", run( null, "  a.b_c:d-1 " ) );
    }

    @Test
    void badCorrelationIdIsRejectedAndMinted() throws Exception {
        assertMinted( run( null, "bad id\nX" ) );
    }

    @Test
    void tooLongCorrelationIdIsRejectedAndMinted() throws Exception {
        assertMinted( run( null, "a".repeat( 129 ) ) );
    }

    @Test
    void emptyCorrelationIdIsMinted() throws Exception {
        assertMinted( run( null, "   " ) );
    }

    @Test
    void mintedWhenNothingSupplied() throws Exception {
        assertMinted( run( null, null ) );
    }

    @Test
    void clearedAfterRequest() throws Exception {
        run( VALID_TP, null );
        assertNull( ThreadContext.get( "trace.id" ) );
    }

    @Test
    void clearedAfterException() throws Exception {
        doThrow( new RuntimeException( "boom" ) ).when( chain ).doFilter( request, response );
        assertThrows( RuntimeException.class, () -> filter.doFilter( request, response, chain ) );
        assertNull( ThreadContext.get( "trace.id" ) );
    }
}
