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
package com.wikantik.plugin;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.spi.Wiki;
import com.wikantik.audit.AuditEntry;
import com.wikantik.featured.CuratedEntry;
import com.wikantik.featured.CuratedSource;
import com.wikantik.featured.CurationConfig;
import com.wikantik.featured.CurationSource;
import com.wikantik.featured.EngagementSettings;
import com.wikantik.featured.FeaturedCurationStore;
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;
import com.wikantik.featured.PageCatalog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeaturedPagesTest {

    private TestEngine engine;
    private Context context;
    private final Map< String, FeaturedPage > pages = new LinkedHashMap<>();
    private boolean catalogFails;

    private final PageCatalog catalog = new PageCatalog() {
        @Override public Optional< FeaturedPage > resolve( final String id ) {
            if ( catalogFails ) {
                throw new IllegalStateException( "catalog down" );
            }
            return Optional.ofNullable( pages.get( id ) );
        }
        @Override public boolean eligible( final String slug ) { return true; }
        @Override public Optional< String > canonicalIdOf( final String slug ) { return Optional.empty(); }
    };

    @BeforeEach
    void setUp() {
        engine = TestEngine.build( with( "wikantik.cache.enable", "false" ) );
        context = Wiki.context().create( engine, Wiki.contents().page( engine, "CurrentPage" ) );
    }

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    private void register( final int count ) {
        final List< CuratedEntry > entries = new ArrayList<>();
        for ( int i = 0; i < count; i++ ) {
            final String id = "P" + i;
            pages.put( id, new FeaturedPage( id, "Slug" + i, "Title " + i, "Summary " + i ) );
            entries.add( new CuratedEntry( id, null, null ) );
        }
        final CurationConfig config = new CurationConfig( "curated", entries, EngagementSettings.defaults(), null, null );
        final FeaturedCurationStore store = new FeaturedCurationStore() {
            @Override public CurationConfig load() { return config; }
            @Override public void save( final CurationConfig c ) { }
        };
        final Map< String, CurationSource > sources = Map.of( "curated", new CuratedSource() );
        engine.setManager( FeaturedSelection.class,
                new FeaturedSelection( store, catalog, sources, ( AuditEntry e ) -> { } ) );
    }

    private static int items( final String html ) {
        return html.split( "<li>", -1 ).length - 1;
    }

    @Test
    void rendersTheSelectionAsALinkedList() throws Exception {
        register( 2 );
        final String html = new FeaturedPages().execute( context, Map.of() );
        assertTrue( html.contains( "<ul class=\"featured-pages\">" ), html );
        assertEquals( 2, items( html ), html );
        assertTrue( html.matches( "(?s).*<a class=\"wikipage\" href=\"[^\"]*Slug0\">Title 0</a> — Summary 0.*" ), html );
        assertTrue( html.matches( "(?s).*href=\"[^\"]*Slug1\".*" ), html );
    }

    @Test
    void maxArgumentIsHonouredAndCapped() throws Exception {
        register( 30 );
        assertEquals( 1, items( new FeaturedPages().execute( context, Map.of( "max", "1" ) ) ) );
        assertEquals( 25, items( new FeaturedPages().execute( context, Map.of( "max", "500" ) ) ) );
        assertEquals( 10, items( new FeaturedPages().execute( context, Map.of( "max", "abc" ) ) ) );
        assertEquals( 10, items( new FeaturedPages().execute( context, Map.of( "max", "0" ) ) ) );
        assertEquals( 10, items( new FeaturedPages().execute( context, Map.of( "max", "-3" ) ) ) );
        assertEquals( 10, items( new FeaturedPages().execute( context, Map.of() ) ) );
    }

    @Test
    void titlesAndSummariesAreEscaped() throws Exception {
        pages.put( "E", new FeaturedPage( "E", "Evil", "<script>x</script> [a](b) [{Bad}]", "<b>s</b> [{Bad}]" ) );
        final CurationConfig config = new CurationConfig( "curated", List.of( new CuratedEntry( "E", null, null ) ),
                EngagementSettings.defaults(), null, null );
        engine.setManager( FeaturedSelection.class, new FeaturedSelection( new FeaturedCurationStore() {
            @Override public CurationConfig load() { return config; }
            @Override public void save( final CurationConfig c ) { }
        }, catalog, Map.of( "curated", new CuratedSource() ), e -> { } ) );
        final String html = new FeaturedPages().execute( context, Map.of() );
        assertTrue( html.contains( "&lt;script&gt;" ), html );
        assertFalse( html.contains( "<script>" ), html );
        assertFalse( html.contains( "<b>" ), html );
    }

    @Test
    void noServiceOrEmptySelectionRendersNothing() throws Exception {
        assertEquals( "", new FeaturedPages().execute( context, Map.of() ) );
        register( 0 );
        assertEquals( "", new FeaturedPages().execute( context, Map.of() ) );
    }

    @Test
    void aFailingSelectionRendersNothingInsteadOfThrowing() throws Exception {
        register( 2 );
        catalogFails = true;
        assertEquals( "", new FeaturedPages().execute( context, Map.of() ) );
    }
}
