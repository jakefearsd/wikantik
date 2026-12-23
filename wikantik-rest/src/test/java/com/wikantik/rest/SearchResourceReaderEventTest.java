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
package com.wikantik.rest;

import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedPage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A submitted search emits one {@code search_performed} event; typeahead and failures emit none. */
class SearchResourceReaderEventTest {

    private static List< Map< String, String > > search( final String q, final String surface, final String typeahead )
            throws Exception {
        final ContextRetrievalService ctx = mock( ContextRetrievalService.class );
        when( ctx.retrieve( any(), any() ) ).thenReturn( new RetrievalResult( q,
                List.of( RetrievedPage.builder( "Alpha", 3.0 ).build(), RetrievedPage.builder( "Beta", 2.0 ).build(),
                         RetrievedPage.builder( "Hidden", 1.0 ).build() ), 0 ) );
        final SearchResource servlet = new SearchResource( null ) {
            @Override protected ContextRetrievalService retrievalService() { return ctx; }
            @Override protected Set< String > filterViewable( final HttpServletRequest r,
                    final java.util.Collection< String > pageNames ) {
                final Set< String > ok = new LinkedHashSet<>( pageNames );
                ok.remove( "Hidden" );
                return ok;
            }
        };
        final HttpServletRequest req = mock( HttpServletRequest.class );
        when( req.getParameter( "q" ) ).thenReturn( q );
        when( req.getParameter( "surface" ) ).thenReturn( surface );
        when( req.getParameter( "typeahead" ) ).thenReturn( typeahead );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        when( resp.getWriter() ).thenReturn( new PrintWriter( new StringWriter() ) );
        return ReaderEventCapture.capture( () -> servlet.doGet( req, resp ) );
    }

    @Test
    void aSubmittedSearchEmitsOnceWithTheViewableResultCountAndApiSurface() throws Exception {
        final List< Map< String, String > > out = search( "deploy  now", null, null );
        assertEquals( 1, out.size(), out.toString() );
        assertEquals( "search_performed", out.get( 0 ).get( "event.action" ) );
        assertEquals( "deploy now", out.get( 0 ).get( "search.query" ) );
        assertEquals( "2", out.get( 0 ).get( "search.results" ) );
        assertEquals( "api", out.get( 0 ).get( "search.surface" ) );
    }

    @Test
    void surfaceSpaIsReported() throws Exception {
        final List< Map< String, String > > out = search( "deploy", "spa", null );
        assertEquals( 1, out.size() );
        assertEquals( "spa", out.get( 0 ).get( "search.surface" ) );
    }

    @Test
    void anUnknownSurfaceFallsBackToApi() throws Exception {
        assertEquals( "api", search( "deploy", "bogus", null ).get( 0 ).get( "search.surface" ) );
    }

    @Test
    void aTypeaheadSearchEmitsNothing() throws Exception {
        assertTrue( search( "dep", "spa", "true" ).isEmpty() );
    }
}
