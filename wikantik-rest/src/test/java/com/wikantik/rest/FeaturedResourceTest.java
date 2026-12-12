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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.WikiEngine;
import com.wikantik.core.registry.EngineServiceRegistry;
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FeaturedResourceTest {

    private FeaturedSelection selection;
    private WikiEngine engine;
    private FeaturedResource resource;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private StringWriter body;

    @BeforeEach
    void setUp() throws Exception {
        selection = mock( FeaturedSelection.class );
        engine = mock( WikiEngine.class );
        final EngineServiceRegistry registry = new EngineServiceRegistry();
        registry.put( FeaturedSelection.class, selection );
        when( engine.serviceRegistry() ).thenReturn( registry );
        when( selection.fingerprint() ).thenReturn( "abc12345" );
        resource = new FeaturedResource();
        resource.setEngine( engine );
        req = mock( HttpServletRequest.class );
        resp = mock( HttpServletResponse.class );
        body = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( body, true ) );
    }

    private static List< FeaturedPage > pages( final int n ) {
        return IntStream.range( 0, n ).mapToObj( i -> new FeaturedPage( "id" + i, "Slug" + i, "T" + i, "S" + i ) ).toList();
    }

    private JsonObject json() {
        return JsonParser.parseString( body.toString() ).getAsJsonObject();
    }

    @Test
    void returnsTheSelectionCappedAtTwentyFive() throws Exception {
        when( req.getParameter( "max" ) ).thenReturn( "500" );
        when( selection.select( anyInt() ) ).thenAnswer( i -> pages( Math.min( 25, (int) i.getArgument( 0 ) ) ) );
        resource.doGet( req, resp );
        verify( selection ).select( 25 );
        assertEquals( 25, json().get( "count" ).getAsInt() );
        assertEquals( "Slug0", json().getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject().get( "slug" ).getAsString() );
        assertEquals( "id0", json().getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject().get( "canonicalId" ).getAsString() );
        verify( resp ).setHeader( "ETag", "W/\"f-abc12345\"" );
    }

    @Test
    void defaultMaxIsTen() throws Exception {
        when( selection.select( 10 ) ).thenReturn( pages( 10 ) );
        resource.doGet( req, resp );
        verify( selection ).select( 10 );
        assertEquals( 10, json().get( "count" ).getAsInt() );
    }

    @Test
    void maxBelowOneOrNotANumberMeansTheDefault() throws Exception {
        for ( final String raw : List.of( "0", "-3", "abc" ) ) {
            when( req.getParameter( "max" ) ).thenReturn( raw );
            when( selection.select( 10 ) ).thenReturn( pages( 10 ) );
            resource.doGet( req, resp );
        }
        verify( selection, org.mockito.Mockito.times( 3 ) ).select( 10 );
        verify( selection, never() ).select( 1 );
    }

    @Test
    void matchingIfNoneMatchGives304() throws Exception {
        when( req.getHeader( "If-None-Match" ) ).thenReturn( "W/\"f-abc12345\"" );
        resource.doGet( req, resp );
        verify( resp ).setStatus( HttpServletResponse.SC_NOT_MODIFIED );
        verify( resp ).setHeader( "Cache-Control", "public, no-cache" );
        assertEquals( "", body.toString() );
    }

    @Test
    void noServiceGivesAnEmptyList() throws Exception {
        when( engine.serviceRegistry() ).thenReturn( new EngineServiceRegistry() );
        resource.doGet( req, resp );
        assertEquals( 0, json().get( "count" ).getAsInt() );
        assertEquals( 0, json().getAsJsonArray( "pages" ).size() );
    }

    @Test
    void aFailingSelectionStillGivesAnEmptyList() throws Exception {
        when( selection.fingerprint() ).thenThrow( new IllegalStateException( "db down" ) );
        resource.doGet( req, resp );
        assertEquals( 0, json().get( "count" ).getAsInt() );
    }

    @Test
    void aFailingSelectLeavesNoETag() throws Exception {
        when( selection.select( anyInt() ) ).thenThrow( new IllegalStateException( "db down" ) );
        resource.doGet( req, resp );
        verify( resp, never() ).setHeader( eq( "ETag" ), any() );
        assertEquals( 0, json().get( "count" ).getAsInt() );
    }
}
