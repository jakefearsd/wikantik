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
import com.wikantik.featured.CuratedEntry;
import com.wikantik.featured.CurationConfig;
import com.wikantik.featured.CurationUpdate;
import com.wikantik.featured.EngagementSettings;
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminFeaturedResourceTest {

    private static final CurationConfig CONFIG = new CurationConfig( "curated",
            List.of( new CuratedEntry( "id1", "Hand title", null ) ), new EngagementSettings( 14, "visitors", 5 ),
            "janne", Instant.parse( "2026-12-12T00:00:00Z" ) );

    private FeaturedSelection selection;
    private WikiEngine engine;
    private AdminFeaturedResource resource;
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
        when( selection.config() ).thenReturn( CONFIG );
        when( selection.select( anyInt() ) ).thenReturn( List.of( new FeaturedPage( "id1", "Slug1", "T1", "S1" ) ) );
        resource = new AdminFeaturedResource();
        resource.setEngine( engine );
        req = mock( HttpServletRequest.class );
        resp = mock( HttpServletResponse.class );
        body = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( body, true ) );
        final Principal janne = () -> "janne";
        when( req.getUserPrincipal() ).thenReturn( janne );
    }

    private void putBody( final String json ) throws Exception {
        when( req.getReader() ).thenReturn( new BufferedReader( new StringReader( json ) ) );
        when( req.getInputStream() ).thenReturn( null );
    }

    private JsonObject json() {
        return JsonParser.parseString( body.toString() ).getAsJsonObject();
    }

    @Test
    void getReturnsConfigAndSelection() throws Exception {
        resource.doGet( req, resp );
        final JsonObject cfg = json().getAsJsonObject( "config" );
        assertEquals( "curated", cfg.get( "source" ).getAsString() );
        assertEquals( "id1", cfg.getAsJsonArray( "curated" ).get( 0 ).getAsJsonObject().get( "id" ).getAsString() );
        assertEquals( 14, cfg.getAsJsonObject( "engagement" ).get( "days" ).getAsInt() );
        assertEquals( "visitors", cfg.getAsJsonObject( "engagement" ).get( "metric" ).getAsString() );
        assertEquals( 5, cfg.getAsJsonObject( "engagement" ).get( "minVisitors" ).getAsInt() );
        assertEquals( "janne", cfg.get( "updatedBy" ).getAsString() );
        assertEquals( 1, json().getAsJsonArray( "selection" ).size() );
        verify( selection ).select( 25 );
    }

    @Test
    void putBySlugStoresTheCanonicalId() throws Exception {
        when( selection.canonicalIdOf( "Slug9" ) ).thenReturn( Optional.of( "id9" ) );
        when( selection.update( any(), any(), any() ) )
                .thenReturn( new FeaturedSelection.UpdateResult( CONFIG, List.of() ) );
        putBody( "{\"curated\":[{\"slug\":\"Slug9\",\"title\":\"X\"},{\"id\":\"id2\",\"summary\":\"Y\"}]}" );
        resource.doPut( req, resp );
        final ArgumentCaptor< CurationUpdate > c = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( selection ).update( c.capture(), any(), any() );
        assertEquals( List.of( new CuratedEntry( "id9", "X", null ), new CuratedEntry( "id2", null, "Y" ) ),
                c.getValue().curated() );
        assertNull( c.getValue().source() );
        assertNull( c.getValue().engagement() );
        assertEquals( 1, json().getAsJsonArray( "selection" ).size() );
    }

    @Test
    void blankTitleSummaryAndSourceMeanNoOverrideAndKeep() throws Exception {
        when( selection.update( any(), any(), any() ) )
                .thenReturn( new FeaturedSelection.UpdateResult( CONFIG, List.of() ) );
        putBody( "{\"source\":\"  \",\"curated\":[{\"id\":\"id2\",\"title\":\"\",\"summary\":\" \"}]}" );
        resource.doPut( req, resp );
        final ArgumentCaptor< CurationUpdate > c = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( selection ).update( c.capture(), any(), any() );
        assertNull( c.getValue().source() );
        assertEquals( List.of( new CuratedEntry( "id2", null, null ) ), c.getValue().curated() );
    }

    @Test
    void anEntryWithNeitherIdNorSlugGives400WithTheSharedMessage() throws Exception {
        putBody( "{\"curated\":[{\"title\":\"orphan\"}]}" );
        resource.doPut( req, resp );
        verify( resp ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        verify( selection, never() ).update( any(), any(), any() );
        assertEquals( "each curated entry needs an id or a slug", json().get( "message" ).getAsString() );
    }

    @Test
    void putWithAnUnknownSlugGives400() throws Exception {
        when( selection.canonicalIdOf( "Nope" ) ).thenReturn( Optional.empty() );
        putBody( "{\"curated\":[{\"slug\":\"Nope\"}]}" );
        resource.doPut( req, resp );
        verify( resp ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        verify( selection, never() ).update( any(), any(), any() );
        assertTrue( json().get( "message" ).getAsString().contains( "Nope" ) );
    }

    @Test
    void putWithAnUnknownIdGives400AndSavesNothing() throws Exception {
        when( selection.update( any(), any(), any() ) ).thenThrow( new IllegalArgumentException( "unknown page id: zz" ) );
        putBody( "{\"curated\":[{\"id\":\"zz\"}]}" );
        resource.doPut( req, resp );
        verify( resp ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        assertEquals( "unknown page id: zz", json().get( "message" ).getAsString() );
    }

    @Test
    void putReturnsWarningsForIneligiblePages() throws Exception {
        when( selection.update( any(), any(), any() ) )
                .thenReturn( new FeaturedSelection.UpdateResult( CONFIG, List.of( "id1 is private and will be skipped" ) ) );
        putBody( "{\"source\":\"curated\"}" );
        resource.doPut( req, resp );
        assertEquals( "id1 is private and will be skipped", json().getAsJsonArray( "warnings" ).get( 0 ).getAsString() );
        assertTrue( json().has( "config" ) );
    }

    @Test
    void putPassesTheCallerAsActor() throws Exception {
        when( selection.update( any(), any(), any() ) )
                .thenReturn( new FeaturedSelection.UpdateResult( CONFIG, List.of() ) );
        putBody( "{\"source\":\"engagement\",\"engagement\":{\"days\":7}}" );
        resource.doPut( req, resp );
        final ArgumentCaptor< CurationUpdate > c = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( selection ).update( c.capture(), eq( "janne" ), eq( "rest" ) );
        assertEquals( "engagement", c.getValue().source() );
        // unset engagement fields keep the saved values
        assertEquals( new EngagementSettings( 7, "visitors", 5 ), c.getValue().engagement() );
    }

    @Test
    void badEngagementBoundsGive400() throws Exception {
        putBody( "{\"engagement\":{\"days\":500}}" );
        resource.doPut( req, resp );
        verify( resp ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        verify( selection, never() ).update( any(), any(), any() );
        assertTrue( json().get( "message" ).getAsString().contains( "days" ) );
    }

    @Test
    void noServiceGives503() throws Exception {
        when( engine.serviceRegistry() ).thenReturn( new EngineServiceRegistry() );
        resource.doGet( req, resp );
        verify( resp ).setStatus( HttpServletResponse.SC_SERVICE_UNAVAILABLE );
    }
}
