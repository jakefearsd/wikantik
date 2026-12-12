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
package com.wikantik.featured;

import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeaturedSelectionUpdateTest {

    private CurationConfig config;
    private int saves;
    private final Map< String, FeaturedPage > pages = new LinkedHashMap<>();
    private final Set< String > ineligible = new HashSet<>();
    private final List< AuditEntry > audits = new ArrayList<>();
    private FeaturedSelection selection;

    @BeforeEach
    void setUp() {
        for ( final String id : List.of( "A", "B", "C" ) ) {
            pages.put( id, new FeaturedPage( id, "Slug" + id, "Secret title " + id, "Summary " + id ) );
        }
        config = new CurationConfig( "curated", List.of( new CuratedEntry( "A", null, null ) ),
                new EngagementSettings( 10, "visitors", 2 ), null, null );
        final FeaturedCurationStore store = new FeaturedCurationStore() {
            @Override public CurationConfig load() { return config; }
            @Override public void save( final CurationConfig c ) { config = c; saves++; }
        };
        final PageCatalog catalog = new PageCatalog() {
            @Override public Optional< FeaturedPage > resolve( final String id ) { return Optional.ofNullable( pages.get( id ) ); }
            @Override public boolean eligible( final String slug ) { return !ineligible.contains( slug ); }
            @Override public Optional< String > canonicalIdOf( final String slug ) { return Optional.empty(); }
        };
        selection = new FeaturedSelection( store, catalog, Map.of( "curated", new CuratedSource() ), audits::add );
    }

    @Test
    void anUnknownIdIsRefusedAndNothingIsSaved() {
        final IllegalArgumentException e = assertThrows( IllegalArgumentException.class, () -> selection.update(
                new CurationUpdate( null, List.of( new CuratedEntry( "A", null, null ), new CuratedEntry( "X", null, null ),
                        new CuratedEntry( "Y", null, null ) ), null ), "janne", "rest" ) );
        assertEquals( "unknown canonical id(s): X, Y", e.getMessage() );
        assertEquals( 0, saves );
        assertTrue( audits.isEmpty() );
    }

    @Test
    void moreThan100CuratedEntriesAreRefused() {
        final List< CuratedEntry > many = new ArrayList<>();
        for ( int i = 0; i < 101; i++ ) {
            many.add( new CuratedEntry( "A", null, null ) );
        }
        final IllegalArgumentException e = assertThrows( IllegalArgumentException.class,
                () -> selection.update( new CurationUpdate( null, many, null ), "janne", "rest" ) );
        assertEquals( "at most 100 curated entries", e.getMessage() );
        assertEquals( 0, saves );
    }

    @Test
    void anOverlongTitleOrSummaryOverrideIsRefused() {
        final IllegalArgumentException t = assertThrows( IllegalArgumentException.class, () -> selection.update(
                new CurationUpdate( null, List.of( new CuratedEntry( "A", "x".repeat( 201 ), null ) ), null ), "j", "rest" ) );
        assertEquals( "a title override is at most 200 characters", t.getMessage() );
        final IllegalArgumentException m = assertThrows( IllegalArgumentException.class, () -> selection.update(
                new CurationUpdate( null, List.of( new CuratedEntry( "A", null, "x".repeat( 501 ) ) ), null ), "j", "rest" ) );
        assertEquals( "a summary override is at most 500 characters", m.getMessage() );
        assertEquals( 0, saves );
        selection.update( new CurationUpdate( null, List.of( new CuratedEntry( "A", "x".repeat( 200 ), "y".repeat( 500 ) ) ),
                null ), "j", "rest" );
        assertEquals( 1, saves );
    }

    @Test
    void anIneligibleIdIsAcceptedWithAWarning() {
        ineligible.add( "SlugB" );
        final FeaturedSelection.UpdateResult r = selection.update(
                new CurationUpdate( null, List.of( new CuratedEntry( "B", null, null ) ), null ), "janne", "rest" );
        assertEquals( List.of( "SlugB (B) is not eligible (not anonymously viewable, a system page, or a draft) and will be skipped" ),
                r.warnings() );
        assertEquals( "B", r.config().curated().get( 0 ).id() );
        assertEquals( 1, saves );
    }

    @Test
    void nullFieldsKeepTheCurrentValues() {
        final FeaturedSelection.UpdateResult r = selection.update(
                new CurationUpdate( "curated_then_engagement", null, null ), "janne", "mcp" );
        assertEquals( "curated_then_engagement", r.config().source() );
        assertEquals( List.of( new CuratedEntry( "A", null, null ) ), r.config().curated() );
        assertEquals( new EngagementSettings( 10, "visitors", 2 ), r.config().engagement() );
        assertEquals( "janne", config.updatedBy() );
        assertNotNull( config.updatedAt() );
    }

    @Test
    void anUpdateIsAuditedWithMetadataOnly() {
        selection.update( new CurationUpdate( null, List.of( new CuratedEntry( "A", "Custom title", null ),
                new CuratedEntry( "B", null, null ) ), null ), "janne", "rest" );
        assertEquals( 1, audits.size() );
        final AuditEntry a = audits.get( 0 );
        assertEquals( "featured.curation.update", a.eventType() );
        assertEquals( AuditCategory.ADMIN, a.category() );
        assertEquals( "janne", a.actorId() );
        assertEquals( "user", a.actorType() );
        assertEquals( "featured_curation", a.targetType() );
        assertEquals( "front", a.targetId() );
        assertEquals( AuditOutcome.SUCCESS, a.outcome() );
        assertTrue( a.detail().contains( "\"curatedCount\":2" ), a.detail() );
        assertTrue( a.detail().contains( "\"channel\":\"rest\"" ), a.detail() );
        assertFalse( a.detail().contains( "Custom" ) || a.detail().contains( "Secret" ), a.detail() );
    }

    @Test
    void anUpdateInvalidatesTheCachedSelection() {
        assertEquals( "A", selection.select( 10 ).get( 0 ).canonicalId() );
        selection.update( new CurationUpdate( null, List.of( new CuratedEntry( "C", null, null ) ), null ), "janne", "rest" );
        final List< FeaturedPage > after = selection.select( 10 );
        assertEquals( 1, after.size() );
        assertEquals( "C", after.get( 0 ).canonicalId() );
    }
}
