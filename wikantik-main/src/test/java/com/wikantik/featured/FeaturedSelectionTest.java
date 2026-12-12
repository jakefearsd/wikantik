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

import com.wikantik.audit.AuditEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeaturedSelectionTest {

    private CurationConfig config;
    private final Map< String, FeaturedPage > pages = new LinkedHashMap<>();
    private final Set< String > ineligible = new HashSet<>();
    private List< String > engagementIds = new ArrayList<>();
    private boolean engagementFails;
    private boolean invalidateDuringResolve;

    private final FeaturedCurationStore store = new FeaturedCurationStore() {
        @Override public CurationConfig load() { return config; }
        @Override public void save( final CurationConfig c ) { config = c; }
    };

    private final PageCatalog catalog = new PageCatalog() {
        @Override public Optional< FeaturedPage > resolve( final String id ) {
            if ( invalidateDuringResolve ) {
                invalidateDuringResolve = false;
                selection.invalidate();
            }
            return Optional.ofNullable( pages.get( id ) ); }
        @Override public boolean eligible( final String slug ) { return !ineligible.contains( slug ); }
        @Override public Optional< String > canonicalIdOf( final String slug ) {
            return pages.values().stream().filter( p -> p.slug().equals( slug ) ).map( FeaturedPage::canonicalId ).findFirst();
        }
    };

    private FeaturedSelection selection;

    @BeforeEach
    void setUp() {
        for ( final String id : List.of( "A", "B", "C", "D", "X" ) ) {
            pages.put( id, new FeaturedPage( id, "Slug" + id, "Title " + id, "Summary " + id ) );
        }
        pages.remove( "X" );
        config = curated( "curated_then_engagement", "A", "B" );
        engagementIds = List.of( "C", "A", "D" );
        selection = build();
    }

    private FeaturedSelection build() {
        final EngagementSource engagement = new EngagementSource( ( h, d, m, v, l ) -> {
            if ( engagementFails ) {
                throw new IllegalStateException( "boom" );
            }
            return engagementIds;
        }, "host" );
        final CuratedSource curatedSource = new CuratedSource();
        final Map< String, CurationSource > sources = new HashMap<>();
        sources.put( "curated", curatedSource );
        sources.put( "engagement", engagement );
        sources.put( "curated_then_engagement", new CuratedThenEngagementSource( curatedSource, engagement ) );
        return new FeaturedSelection( store, catalog, sources, ( AuditEntry e ) -> { } );
    }

    private static CurationConfig curated( final String source, final String... ids ) {
        final List< CuratedEntry > entries = new ArrayList<>();
        for ( final String id : ids ) {
            entries.add( new CuratedEntry( id, null, null ) );
        }
        return new CurationConfig( source, entries, EngagementSettings.defaults(), null, null );
    }

    private static List< String > slugs( final List< FeaturedPage > l ) {
        return l.stream().map( FeaturedPage::slug ).toList();
    }

    @Test
    void curatedComeFirstThenEngagementFills() {
        assertEquals( List.of( "SlugA", "SlugB", "SlugC", "SlugD" ), slugs( selection.select( 10 ) ) );
    }

    @Test
    void curatedLongerThanMaxIsTruncated() {
        final List< CuratedEntry > entries = new ArrayList<>();
        for ( int i = 0; i < 30; i++ ) {
            final String id = "P" + i;
            pages.put( id, new FeaturedPage( id, "Slug" + id, "T" + id, "S" + id ) );
            entries.add( new CuratedEntry( id, null, null ) );
        }
        config = new CurationConfig( "curated", entries, EngagementSettings.defaults(), null, null );
        selection.invalidate();
        assertEquals( 10, selection.select( 10 ).size() );
        assertEquals( 1, selection.select( 0 ).size() );
        assertEquals( 1, selection.select( -3 ).size() );
        assertEquals( 25, selection.select( 99 ).size() );
    }

    @Test
    void overridesReplaceTitleAndSummary() {
        config = new CurationConfig( "curated", List.of( new CuratedEntry( "A", "Custom", null ) ),
                EngagementSettings.defaults(), null, null );
        selection.invalidate();
        final FeaturedPage p = selection.select( 10 ).get( 0 );
        assertEquals( "Custom", p.title() );
        assertEquals( "Summary A", p.summary() );
    }

    @Test
    void ineligibleAndMissingPagesAreSkipped() {
        config = curated( "curated", "A", "B", "X", "C" );
        ineligible.add( "SlugB" );
        selection.invalidate();
        assertEquals( List.of( "SlugA", "SlugC" ), slugs( selection.select( 10 ) ) );
    }

    @Test
    void aPageMadeIneligibleLeavesAfterInvalidate() {
        assertTrue( slugs( selection.select( 10 ) ).contains( "SlugA" ) );
        ineligible.add( "SlugA" );
        assertTrue( slugs( selection.select( 10 ) ).contains( "SlugA" ) );
        selection.invalidate();
        assertTrue( !slugs( selection.select( 10 ) ).contains( "SlugA" ) );
    }

    @Test
    void engagementFailureFallsBackToCurated() {
        engagementFails = true;
        selection.invalidate();
        assertDoesNotThrow( () -> selection.select( 10 ) );
        assertEquals( List.of( "SlugA", "SlugB" ), slugs( selection.select( 10 ) ) );
    }

    @Test
    void nothingAtAllGivesAnEmptyList() {
        config = curated( "curated_then_engagement" );
        engagementIds = List.of();
        selection.invalidate();
        assertEquals( List.of(), selection.select( 10 ) );
        assertEquals( "0", selection.fingerprint() );
    }

    @Test
    void fingerprintChangesWithTheSelection() {
        final String before = selection.fingerprint();
        assertEquals( 8, before.length() );
        selection.invalidate();
        assertEquals( before, selection.fingerprint() );
        config = curated( "curated", "B", "A" );
        selection.invalidate();
        assertNotEquals( before, selection.fingerprint() );
    }

    @Test
    void invalidateDuringComputationIsNotOverwrittenByStaleResult() {
        invalidateDuringResolve = true;
        assertEquals( List.of( "SlugA", "SlugB", "SlugC", "SlugD" ), slugs( selection.select( 10 ) ) );
        ineligible.add( "SlugA" );
        assertTrue( !slugs( selection.select( 10 ) ).contains( "SlugA" ) );
    }

    @Test
    void canonicalIdOfDelegatesToCatalog() {
        assertEquals( Optional.of( "A" ), selection.canonicalIdOf( "SlugA" ) );
        assertEquals( Optional.empty(), selection.canonicalIdOf( "Nope" ) );
    }
}
