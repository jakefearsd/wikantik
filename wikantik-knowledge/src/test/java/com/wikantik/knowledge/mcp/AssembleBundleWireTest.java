/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.wikantik.knowledge.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.knowledge.currency.PageCurrency;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssembleBundleWireTest {

    private static BundleSection sec( final String slug, final List< String > path, final String text ) {
        return sec( slug, path, text, text, "h-" + slug );
    }

    private static BundleSection sec( final String slug, final List< String > path, final String text,
                                      final String span, final String hash ) {
        return new BundleSection( "id-" + slug, slug, path, text, 0.8,
            new CitationHandle( "id-" + slug, 7, path, span, hash ), "/wiki/" + slug );
    }

    private static BundleGate.Outcome outcome( final List< BundleSection > sections ) {
        return new BundleGate.Outcome( sections,
            new BundleCoverage( sections.size(), 1, 0.8, BundleCoverage.STRONG ), List.of() );
    }

    private static JsonObject wire( final BundleGate.Outcome o, final boolean citeFull ) {
        return JsonParser.parseString( KnowledgeMcpUtils.GSON.toJson(
            AssembleBundleWire.grouped( "q", o, citeFull, List.of(), 0, PageCurrency.NONE ) ) ).getAsJsonObject();
    }

    private static JsonObject wire( final List< BundleSection > sections ) {
        return wire( outcome( sections ), false );
    }

    private static JsonArray pages( final JsonObject w ) {
        return w.getAsJsonArray( "pages" );
    }

    private static List< String > strings( final JsonElement e ) {
        final List< String > out = new ArrayList<>();
        e.getAsJsonArray().forEach( x -> out.add( x.getAsString() ) );
        return out;
    }

    @Test
    void groupsByPageInFirstRankOrder() {
        final JsonObject w = wire( List.of( sec( "A", List.of( "A1" ), "a1" ), sec( "B", List.of( "B1" ), "b1" ),
            sec( "A", List.of( "A2" ), "a2" ), sec( "C", List.of( "C1" ), "c1" ) ) );
        assertEquals( 3, pages( w ).size() );
        assertEquals( "A", pages( w ).get( 0 ).getAsJsonObject().get( "slug" ).getAsString() );
        assertEquals( 2, pages( w ).get( 0 ).getAsJsonObject().getAsJsonArray( "sections" ).size() );
        assertEquals( "B", pages( w ).get( 1 ).getAsJsonObject().get( "slug" ).getAsString() );
        assertEquals( "C", pages( w ).get( 2 ).getAsJsonObject().get( "slug" ).getAsString() );
    }

    @Test
    void sharedFirstElementBecomesThePageTitle() {
        final JsonObject w = wire( List.of( sec( "A", List.of( "T", "X" ), "x" ),
            sec( "A", List.of( "T", "Y", "Z" ), "y" ) ) );
        final JsonObject page = pages( w ).get( 0 ).getAsJsonObject();
        assertEquals( "T", page.get( "title" ).getAsString() );
        final JsonArray s = page.getAsJsonArray( "sections" );
        assertEquals( List.of( "X" ), strings( s.get( 0 ).getAsJsonObject().get( "heading" ) ) );
        assertEquals( List.of( "Y", "Z" ), strings( s.get( 1 ).getAsJsonObject().get( "heading" ) ) );
    }

    @Test
    void h1OnlySectionHasPageTitleAndEmptyHeading() {
        final JsonObject page = pages( wire( List.of( sec( "A", List.of( "T" ), "t" ) ) ) ).get( 0 ).getAsJsonObject();
        assertEquals( "T", page.get( "title" ).getAsString() );
        assertEquals( 0, page.getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject().getAsJsonArray( "heading" ).size() );
    }

    @Test
    void noSharedFirstElementKeepsFullPaths() {
        final JsonObject page = pages( wire( List.of( sec( "A", List.of( "X" ), "x" ),
            sec( "A", List.of( "Y" ), "y" ) ) ) ).get( 0 ).getAsJsonObject();
        assertFalse( page.has( "title" ) );
        final JsonArray s = page.getAsJsonArray( "sections" );
        assertEquals( List.of( "X" ), strings( s.get( 0 ).getAsJsonObject().get( "heading" ) ) );
        assertEquals( List.of( "Y" ), strings( s.get( 1 ).getAsJsonObject().get( "heading" ) ) );
    }

    @Test
    void emptyPathHasNoTitle() {
        final JsonObject page = pages( wire( List.of( sec( "A", List.of(), "x" ) ) ) ).get( 0 ).getAsJsonObject();
        assertFalse( page.has( "title" ) );
        assertEquals( 0, page.getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject().getAsJsonArray( "heading" ).size() );
    }

    @Test
    void defaultOmitsCitationFields() {
        final String json = KnowledgeMcpUtils.GSON.toJson( AssembleBundleWire.grouped( "q",
            outcome( List.of( sec( "A", List.of( "T", "X" ), "x" ) ) ), false, List.of(), 0, PageCurrency.NONE ) );
        for ( final String banned : List.of( "canonicalId", "spanSha256", "\"url\"", "citation", "headingPath" ) ) {
            assertFalse( json.contains( banned ), banned );
        }
    }

    @Test
    void citeFullRoundTripsToTheServiceCitation() {
        final List< BundleSection > in = List.of( sec( "A", List.of( "T", "X" ), "x" ),
            sec( "A", List.of( "T", "Y" ), "y" ), sec( "B", List.of( "U" ), "u" ), sec( "C", List.of(), "c" ) );
        final JsonArray pages = pages( wire( outcome( in ), true ) );
        final List< JsonObject > out = new ArrayList<>();
        final List< JsonObject > owners = new ArrayList<>();
        for ( final JsonElement p : pages ) {
            for ( final JsonElement s : p.getAsJsonObject().getAsJsonArray( "sections" ) ) {
                out.add( s.getAsJsonObject() );
                owners.add( p.getAsJsonObject() );
            }
        }
        assertEquals( in.size(), out.size() );
        for ( int i = 0; i < in.size(); i++ ) {
            final BundleSection s = in.get( i );
            final JsonObject o = out.get( i );
            final JsonObject page = owners.get( i );
            assertEquals( s.canonicalId(), o.get( "canonicalId" ).getAsString() );
            assertEquals( s.url(), o.get( "url" ).getAsString() );
            assertEquals( s.citation().version(), o.getAsJsonObject( "citation" ).get( "version" ).getAsInt() );
            assertEquals( s.citation().spanSha256(), o.getAsJsonObject( "citation" ).get( "spanSha256" ).getAsString() );
            assertEquals( s.citation().version(), page.get( "version" ).getAsInt() );
            final List< String > path = new ArrayList<>();
            if ( page.has( "title" ) ) {
                path.add( page.get( "title" ).getAsString() );
            }
            path.addAll( strings( o.get( "heading" ) ) );
            assertEquals( s.headingPath(), path );
        }
    }

    @Test
    void carriageReturnsStrippedHashUntouched() {
        final JsonObject s = pages( wire( outcome( List.of( sec( "A", List.of( "X" ), "a\r\nb", "a\r\nb", "h1" ) ) ), true ) )
            .get( 0 ).getAsJsonObject().getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject();
        assertEquals( "a\nb", s.get( "text" ).getAsString() );
        assertEquals( "h1", s.getAsJsonObject( "citation" ).get( "spanSha256" ).getAsString() );
        assertFalse( s.getAsJsonObject( "citation" ).has( "span" ) );

        final JsonObject t = pages( wire( outcome( List.of( sec( "A", List.of( "X" ), "a 5\r\n", "a {v}\r\n", "h2" ) ) ), true ) )
            .get( 0 ).getAsJsonObject().getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject();
        assertEquals( "a 5\n", t.get( "text" ).getAsString() );
        assertEquals( "a {v}\n", t.getAsJsonObject( "citation" ).get( "span" ).getAsString() );
        assertEquals( "h2", t.getAsJsonObject( "citation" ).get( "spanSha256" ).getAsString() );
    }

    private static List< BundleSection > fromPages( final String... slugs ) {
        final List< BundleSection > out = new ArrayList<>();
        for ( int i = 0; i < slugs.length; i++ ) {
            out.add( sec( slugs[ i ], List.of( "H" + i ), "t" + i ) );
        }
        return out;
    }

    @Test
    void hintThreshold() {
        assertEquals( "3 of 6 sections are from A; read_pages may be cheaper",
            wire( fromPages( "A", "B", "A", "C", "A", "D" ) ).get( "hint" ).getAsString() );
        assertFalse( wire( fromPages( "A", "B", "A", "C", "D", "E" ) ).has( "hint" ) );
        assertFalse( wire( fromPages( "A", "A" ) ).has( "hint" ) );
        assertEquals( "2 of 4 sections are from A; read_pages may be cheaper",
            wire( fromPages( "A", "B", "A", "B" ) ).get( "hint" ).getAsString() );
    }

    @Test
    void coverageHasOnlyConfidenceAndTopSimilarity() {
        final BundleGate.Outcome o = new BundleGate.Outcome( List.of(),
            new BundleCoverage( 0, 0, 0.123456, BundleCoverage.WEAK ), List.of() );
        final JsonObject cov = wire( o, false ).getAsJsonObject( "coverage" );
        assertEquals( Set.of( "confidence", "topSimilarity" ), cov.keySet() );
        assertEquals( 0.123, cov.get( "topSimilarity" ).getAsDouble(), 0.0 );
        final BundleGate.Outcome unknown = new BundleGate.Outcome( List.of(), BundleCoverage.empty(), List.of() );
        assertEquals( -1.0, wire( unknown, false ).getAsJsonObject( "coverage" ).get( "topSimilarity" ).getAsDouble(), 0.0 );
    }

    @Test
    void gatedShapeHasEmptyPagesAndPointers() {
        final BundleGate.Outcome o = new BundleGate.Outcome( List.of(),
            new BundleCoverage( 0, 0, 0.2, BundleCoverage.WEAK ),
            List.of( new BundleGate.Pointer( "S", "L" ), new BundleGate.Pointer( "S2", null ) ) );
        final JsonObject w = wire( o, false );
        assertEquals( 0, pages( w ).size() );
        final JsonArray n = w.getAsJsonArray( "nearest" );
        assertEquals( "S", n.get( 0 ).getAsJsonObject().get( "slug" ).getAsString() );
        assertEquals( "L", n.get( 0 ).getAsJsonObject().get( "heading" ).getAsString() );
        assertEquals( "S2", n.get( 1 ).getAsJsonObject().get( "slug" ).getAsString() );
        assertFalse( n.get( 1 ).getAsJsonObject().has( "heading" ) );
        assertFalse( w.has( "hint" ) );
        assertEquals( List.of( "query", "coverage", "pages", "nearest" ), new ArrayList<>( w.keySet() ) );
    }

    @Test
    void scopeBlockOnlyWithClusters() {
        final BundleGate.Outcome o = outcome( List.of( sec( "A", List.of( "X" ), "x" ) ) );
        assertFalse( wire( o, false ).has( "scope" ) );
        final JsonObject scope = JsonParser.parseString( KnowledgeMcpUtils.GSON.toJson(
            AssembleBundleWire.grouped( "q", o, false, List.of( "c1" ), 4, PageCurrency.NONE ) ) ).getAsJsonObject().getAsJsonObject( "scope" );
        assertEquals( List.of( "c1" ), strings( scope.get( "clusters" ) ) );
        assertEquals( 4, scope.get( "outOfScopeDropped" ).getAsInt() );
    }

    private static void assertPlain( final Object v ) {
        if ( v instanceof Map< ?, ? > m ) {
            m.forEach( ( k, x ) -> {
                assertTrue( k instanceof String );
                assertPlain( x );
            } );
        } else if ( v instanceof List< ? > l ) {
            l.forEach( AssembleBundleWireTest::assertPlain );
        } else {
            assertNotNull( v );
            assertTrue( v instanceof String || v instanceof Number || v instanceof Boolean, v.getClass().getName() );
        }
    }

    @Test
    void wireHoldsOnlyPlainJavaValues() throws Exception {
        final Map< String, Object > map = AssembleBundleWire.grouped( "q", new BundleGate.Outcome(
            List.of( sec( "A", List.of( "T", "X" ), "x" ), sec( "A", List.of( "T", "Y" ), "y" ), sec( "B", List.of(), "b" ) ),
            new BundleCoverage( 3, 2, 0.8, BundleCoverage.STRONG ), List.of( new BundleGate.Pointer( "S", null ) ) ),
            true, List.of( "c" ), 1, PageCurrency.NONE );
        assertPlain( map );
        assertNotNull( new ObjectMapper().writeValueAsString( map ) );
    }

    @Test
    void nullDroppedCountOmitsTheKey() {
        final BundleGate.Outcome o = outcome( List.of( sec( "A", List.of( "X" ), "x" ) ) );
        final JsonObject scope = JsonParser.parseString( KnowledgeMcpUtils.GSON.toJson(
            AssembleBundleWire.grouped( "q", o, false, List.of( "c1" ), null, PageCurrency.NONE ) ) ).getAsJsonObject().getAsJsonObject( "scope" );
        assertEquals( List.of( "clusters" ), new ArrayList<>( scope.keySet() ) );
        assertEquals( List.of( "c1" ), strings( scope.get( "clusters" ) ) );
    }

    @Test
    void aSectionCarriesItsChangeNotesAndItsPageItsDates() {
        final com.wikantik.api.core.Page page = org.mockito.Mockito.mock( com.wikantik.api.core.Page.class );
        org.mockito.Mockito.when( page.getLastModified() ).thenReturn(
            java.util.Date.from( java.time.Instant.parse( "2026-12-27T10:00:00Z" ) ) );
        final com.wikantik.api.managers.PageManager pages = org.mockito.Mockito.mock( com.wikantik.api.managers.PageManager.class );
        org.mockito.Mockito.when( pages.getPageWithoutMetadata( org.mockito.ArgumentMatchers.eq( "Log" ),
            org.mockito.ArgumentMatchers.anyInt() ) ).thenReturn( page );
        org.mockito.Mockito.when( pages.getPureText( org.mockito.ArgumentMatchers.eq( "Log" ),
            org.mockito.ArgumentMatchers.anyInt() ) ).thenReturn( "# T\n\n## A\n\n> **Changed by SA-87**: moved.\n\nBody.\n\n## B\n\nFine.\n" );
        final JsonObject w = JsonParser.parseString( KnowledgeMcpUtils.GSON.toJson( AssembleBundleWire.grouped( "q",
            outcome( List.of( sec( "Log", List.of( "T", "A" ), "A later part." ),
                sec( "Log", List.of( "T", "A" ), "> **Changed by SA-87**: moved.\n\nBody." ),
                sec( "Log", List.of( "T", "B" ), "Fine." ) ) ), false, List.of(), 0,
            PageCurrency.of( pages, null, () -> null ) ) ) ).getAsJsonObject();

        final JsonObject log = pages( w ).get( 0 ).getAsJsonObject();
        assertEquals( "2026-12-27", log.get( "edited" ).getAsString() );
        assertFalse( log.has( "verified" ) );
        final JsonArray sections = log.getAsJsonArray( "sections" );
        assertEquals( List.of( "Changed by SA-87: moved." ), strings( sections.get( 0 ).getAsJsonObject().get( "notes" ) ) );
        assertFalse( sections.get( 1 ).getAsJsonObject().has( "notes" ), "the text already shows it" );
        assertFalse( sections.get( 2 ).getAsJsonObject().has( "notes" ) );
    }

    @Test
    void onlyATruncatedSectionSaysSo() {
        final BundleSection whole = sec( "A", List.of( "T", "X" ), "x" );
        final BundleSection cut = new BundleSection( "id-A", "A", List.of( "T", "Y" ), "y", 0.7, whole.citation(), null, true );
        final JsonArray s = pages( wire( List.of( whole, cut ) ) ).get( 0 ).getAsJsonObject().getAsJsonArray( "sections" );
        assertFalse( s.get( 0 ).getAsJsonObject().has( "truncated" ) );
        assertTrue( s.get( 1 ).getAsJsonObject().get( "truncated" ).getAsBoolean() );
    }
}
