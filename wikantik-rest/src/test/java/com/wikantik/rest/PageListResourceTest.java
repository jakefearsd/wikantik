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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import com.wikantik.AuthoredPages;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class PageListResourceTest {

    // One engine per class: the three fixture pages are seeded once; every test that adds a page deletes it
    // (in a finally, or in the AfterEach for the author test).
    private static TestEngine engine;
    private PageListResource servlet;
    private final Gson gson = new Gson();

    @org.junit.jupiter.api.BeforeAll
    static void startEngine() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );
        engine.saveText( "RestListAlpha", "Alpha page." );
        engine.saveText( "RestListBeta", "Beta page." );
        engine.saveText( "RestListGamma", "Gamma page." );
    }

    @org.junit.jupiter.api.AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.deleteQuietly( "RestListAlpha", "RestListBeta", "RestListGamma" );
            engine.stop();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        servlet = RestTestSupport.initServlet( PageListResource::new, engine );
    }

    @AfterEach
    void deleteAuthoredPages() {
        engine.deleteQuietly( "RestListByLogin", "RestListByLegacy" );
    }

    @Test
    void testListPagesReturnsAll() throws Exception {
        final String json = doGetList( null, null, null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "pages" ) );
        assertTrue( obj.has( "total" ) );
        assertTrue( obj.get( "total" ).getAsInt() >= 3 );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertTrue( pages.size() >= 3 );
    }

    @Test
    void testListPagesWithPrefix() throws Exception {
        final String json = doGetList( "RestList", null, null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( 3, obj.get( "total" ).getAsInt() );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertEquals( 3, pages.size() );

        // Verify alphabetical order
        assertEquals( "RestListAlpha", pages.get( 0 ).getAsJsonObject().get( "name" ).getAsString() );
        assertEquals( "RestListBeta", pages.get( 1 ).getAsJsonObject().get( "name" ).getAsString() );
        assertEquals( "RestListGamma", pages.get( 2 ).getAsJsonObject().get( "name" ).getAsString() );
    }

    @Test
    void testListPagesWithPagination() throws Exception {
        final String json = doGetList( "RestList", "2", "0" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( 3, obj.get( "total" ).getAsInt() );
        assertEquals( 0, obj.get( "offset" ).getAsInt() );
        assertEquals( 2, obj.get( "limit" ).getAsInt() );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertEquals( 2, pages.size() );
    }

    @Test
    void testListPagesWithOffset() throws Exception {
        final String json = doGetList( "RestList", "10", "2" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( 3, obj.get( "total" ).getAsInt() );
        assertEquals( 2, obj.get( "offset" ).getAsInt() );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertEquals( 1, pages.size() );
        assertEquals( "RestListGamma", pages.get( 0 ).getAsJsonObject().get( "name" ).getAsString() );
    }

    @Test
    void testListPageEntryFields() throws Exception {
        final String json = doGetList( "RestListAlpha", null, null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertTrue( pages.size() >= 1 );

        final JsonObject entry = pages.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "name" ) );
        assertTrue( entry.has( "lastModified" ) );
        assertTrue( entry.has( "version" ) );
        assertTrue( entry.has( "author" ) );
    }

    /**
     * Cluster enrichment is best-effort: it reads the structural index, which
     * is not wired in this bare TestEngine harness. The resource must still
     * return the page list without erroring and simply omit {@code cluster}
     * when the index is unavailable (the null-guard in {@code loadClusterBySlug}).
     * The positive path — {@code cluster} populated from frontmatter — is
     * covered end-to-end by {@code ClusterTreeIT} against the wired WAR.
     */
    @Test
    void testListPageOmitsClusterGracefullyWhenIndexUnavailable() throws Exception {
        final String json = doGetList( "RestListAlpha", null, null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "missing structural index must not error the list" );
        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertTrue( pages.size() >= 1 );
        final JsonObject entry = pages.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "name" ) );
        assertFalse( entry.has( "cluster" ),
                "cluster is omitted (not null/blank) when the index has no entry" );
    }

    /**
     * Mirrors {@link #testListPageOmitsClusterGracefullyWhenIndexUnavailable} —
     * the structural index (which sources the derived flag alongside cluster)
     * is not wired in this bare TestEngine harness, so the resource must still
     * return the page list without erroring and simply omit {@code derived}.
     * The positive path — {@code derived} populated from frontmatter
     * {@code derived_from} — is covered at the index layer by
     * {@code DefaultStructuralIndexServiceTest}.
     */
    @Test
    void testListPageOmitsDerivedGracefullyWhenIndexUnavailable() throws Exception {
        final String json = doGetList( "RestListAlpha", null, null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "missing structural index must not error the list" );
        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertTrue( pages.size() >= 1 );
        final JsonObject entry = pages.get( 0 ).getAsJsonObject();
        assertFalse( entry.has( "derived" ),
                "derived is omitted (not false) when the index has no entry" );
    }

    private String doGetParams( final java.util.Map< String, String > params ) throws Exception {
        return doGetParams( servlet, params );
    }

    private String doGetParams( final PageListResource target, final java.util.Map< String, String > params ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        params.forEach( ( k, v ) -> Mockito.doReturn( v ).when( request ).getParameter( k ) );
        // Fresh anonymous session: HttpMockFactory's shared session is polluted by saveText().
        final jakarta.servlet.http.HttpSession sess = Mockito.mock( jakarta.servlet.http.HttpSession.class );
        Mockito.doReturn( "anon-pagelist-" + System.nanoTime() ).when( sess ).getId();
        Mockito.doReturn( sess ).when( request ).getSession();
        Mockito.doReturn( sess ).when( request ).getSession( Mockito.anyBoolean() );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        target.doGet( request, response );
        return sw.toString();
    }

    private java.util.List< String > names( final String json ) {
        final JsonArray pages = gson.fromJson( json, JsonObject.class ).getAsJsonArray( "pages" );
        final java.util.List< String > out = new java.util.ArrayList<>();
        pages.forEach( p -> out.add( p.getAsJsonObject().get( "name" ).getAsString() ) );
        return out;
    }

    @Test
    void qMatchesCaseInsensitiveSubstringRanked() throws Exception {
        engine.saveText( "QzxbetaRestList", "Prefix-ranked sibling." );
        engine.saveText( "RestListQzxbeta", "Substring-ranked sibling." );
        try {
            final java.util.List< String > got = names( doGetParams( java.util.Map.of( "q", "restlistqzxbeta" ) ) );
            assertEquals( java.util.List.of( "RestListQzxbeta" ), got );
            final java.util.List< String > ranked = names( doGetParams( java.util.Map.of( "q", "qzxbeta" ) ) );
            assertEquals( java.util.List.of( "QzxbetaRestList", "RestListQzxbeta" ), ranked,
                    "prefix match ranks before substring match" );
        } finally {
            engine.deleteQuietly( "QzxbetaRestList", "RestListQzxbeta" );
        }
    }

    @Test
    void namesReturnsOnlyExistingPages() throws Exception {
        final java.util.List< String > got = names( doGetParams(
                java.util.Map.of( "names", "RestListAlpha,NoSuchPageXyz,RestListGamma" ) ) );
        assertEquals( java.util.List.of( "RestListAlpha", "RestListGamma" ), got );
    }

    @Test
    void namesAboveCapIs400() throws Exception {
        final String many = java.util.stream.IntStream.rangeClosed( 1, 51 )
                .mapToObj( i -> "P" + i ).collect( java.util.stream.Collectors.joining( "," ) );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( many ).when( request ).getParameter( "names" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        assertTrue( gson.fromJson( sw.toString(), JsonObject.class ).get( "message" ).getAsString().contains( "50" ) );
    }

    @Test
    void qAndNamesHideRestrictedPagesFromAnonymous() throws Exception {
        engine.saveText( "RestListSecret", "[{ALLOW view Admin}]\nRestricted." );
        try {
            assertFalse( names( doGetParams( java.util.Map.of( "q", "RestListSecret" ) ) ).contains( "RestListSecret" ) );
            assertEquals( java.util.List.of(), names( doGetParams( java.util.Map.of( "names", "RestListSecret" ) ) ) );
        } finally {
            engine.deleteQuietly( "RestListSecret" );
        }
    }

    @Test
    void testListPagesWithInvalidLimit() throws Exception {
        final String json = doGetList( null, "not-a-number", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        // Invalid limit should fallback to default (100), not cause an error
        assertFalse( obj.has( "error" ), "Invalid limit should not cause an error" );
        assertTrue( obj.has( "pages" ) );
        assertEquals( 100, obj.get( "limit" ).getAsInt(),
                "Invalid limit should default to 100" );
    }

    @Test
    void testListPagesWithInvalidOffset() throws Exception {
        final String json = doGetList( null, null, "xyz" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Invalid offset should not cause an error" );
        assertTrue( obj.has( "pages" ) );
        assertEquals( 0, obj.get( "offset" ).getAsInt(),
                "Invalid offset should default to 0" );
    }

    @Test
    void testNegativeLimitReturns400() throws Exception {
        // D8: ?limit=-1 used to propagate to Stream.limit(-1) which throws and
        // surfaces as a 500 with a stack trace.
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( "-1" ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertTrue( obj.get( "message" ).getAsString().contains( "limit" ) );
    }

    @Test
    void testHugeLimitReturns400() throws Exception {
        // D8: limit beyond MAX_LIMIT must return 400, not allocate the world.
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( "999999999" ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
    }

    @Test
    void testZeroLimitReturnsEmptyArray() throws Exception {
        // D8: zero is a legal degenerate case — no results, no error.
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( "0" ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        // Should not error
        Mockito.verify( response, Mockito.never() ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 0, obj.getAsJsonArray( "pages" ).size() );
    }

    @Test
    void qMatchesAFrontmatterAlias() throws Exception {
        engine.saveText( "RestListAliasPage", "---\naliases: [zebra crossing]\n---\nBody." );
        try {
            final PageListResource aliasAware = indexAwareServlet();
            // name-only ranking cannot match "zebra crossing"; the alias can
            final String json = doGetListQ( aliasAware, "zebra crossing" );
            final JsonObject obj = gson.fromJson( json, JsonObject.class );
            final java.util.List< String > names = new java.util.ArrayList<>();
            obj.getAsJsonArray( "pages" ).forEach( p -> names.add( p.getAsJsonObject().get( "name" ).getAsString() ) );
            assertTrue( names.contains( "RestListAliasPage" ), names.toString() );
        } finally {
            engine.deleteQuietly( "RestListAliasPage" );
        }
    }

    @Test
    void resolveTrueMapsEachRequestedNameToItsPageOrNull() throws Exception {
        engine.saveText( "RestResolveTarget", "---\naliases: [zebra notes]\n---\nBody." );
        engine.saveText( "RestResolveSecret", "[{ALLOW view Admin}]\nSecret." );
        try {
            final String json = doGetParams( indexAwareServlet(), java.util.Map.of(
                    "names", "RestResolveTarget,restresolvetarget,zebra notes,RestNoSuch,RestResolveSecret",
                    "resolve", "true" ) );
            final JsonObject resolved = gson.fromJson( json, JsonObject.class ).getAsJsonObject( "resolved" );
            assertEquals( "RestResolveTarget", resolved.get( "RestResolveTarget" ).getAsString() );
            assertEquals( "RestResolveTarget", resolved.get( "restresolvetarget" ).getAsString() );
            assertEquals( "RestResolveTarget", resolved.get( "zebra notes" ).getAsString() );
            assertTrue( resolved.get( "RestNoSuch" ).isJsonNull() );
            assertTrue( resolved.get( "RestResolveSecret" ).isJsonNull(),
                    "anonymous caller must not learn a restricted page" );
        } finally {
            engine.deleteQuietly( "RestResolveTarget", "RestResolveSecret" );
        }
    }

    @Test
    void withoutResolveThereIsNoResolvedMap() throws Exception {
        assertFalse( gson.fromJson( doGetParams( servlet, java.util.Map.of( "names", "Anything" ) ),
                JsonObject.class ).has( "resolved" ) );
    }

    /**
     * The bare TestEngine wires no structural index; build a real one over its page manager and serve it to a
     * servlet through the subsystems seam.
     */
    private PageListResource indexAwareServlet() throws Exception {
        final com.wikantik.pagegraph.spine.DefaultStructuralIndexService index =
                new com.wikantik.pagegraph.spine.DefaultStructuralIndexService(
                        engine.getManager( com.wikantik.api.managers.PageManager.class ),
                        Mockito.mock( com.wikantik.pagegraph.spine.PageCanonicalIdsDao.class ) );
        index.rebuild();
        final com.wikantik.WikiSubsystems real = servlet.getSubsystems();
        final com.wikantik.WikiSubsystems subs = Mockito.mock( com.wikantik.WikiSubsystems.class,
                org.mockito.AdditionalAnswers.delegatesTo( real ) );
        final com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services pageGraph =
                Mockito.mock( com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services.class );
        Mockito.doReturn( index ).when( pageGraph ).structuralIndexService();
        Mockito.doReturn( pageGraph ).when( subs ).pageGraph();
        final PageListResource indexAware = new PageListResource() {
            @Override protected com.wikantik.WikiSubsystems getSubsystems() {
                return subs;
            }
        };
        final ServletConfig cfg = Mockito.mock( ServletConfig.class );
        Mockito.doReturn( engine.getServletContext() ).when( cfg ).getServletContext();
        indexAware.init( cfg );
        return indexAware;
    }

    @Test
    void entriesCarryTheFrontmatterTitleOnlyWhenItDiffersFromTheName() throws Exception {
        engine.saveText( "RestListTitled", "---\ntitle: Zebra Crossing Field Guide\n---\nBody." );
        try {
            final JsonArray pages = gson.fromJson( doGetListQ( indexAwareServlet(), "restlist" ), JsonObject.class )
                    .getAsJsonArray( "pages" );
            final java.util.Map< String, JsonObject > byName = new java.util.HashMap<>();
            pages.forEach( p -> byName.put( p.getAsJsonObject().get( "name" ).getAsString(), p.getAsJsonObject() ) );
            assertEquals( "Zebra Crossing Field Guide", byName.get( "RestListTitled" ).get( "title" ).getAsString() );
            assertFalse( byName.get( "RestListAlpha" ).has( "title" ),
                    "a page whose descriptor title is just its slug carries no title" );
        } finally {
            engine.deleteQuietly( "RestListTitled" );
        }
    }

    @Test
    void aRestrictedPagesTitleIsNotDisclosedToACallerWhoCannotViewIt() throws Exception {
        engine.saveText( "RestListSecretTitled",
                "---\ntitle: Classified Zebra Dossier\n---\n[{ALLOW view Admin}]\nRestricted." );
        try {
            // Fresh anonymous session (doGetParams): the ACL must drop the page before titles are attached.
            final String json = doGetParams( indexAwareServlet(), java.util.Map.of( "q", "restlist" ) );
            assertFalse( names( json ).contains( "RestListSecretTitled" ), json );
            assertFalse( json.contains( "Classified Zebra Dossier" ), json );
            assertTrue( names( json ).contains( "RestListAlpha" ), "viewable pages still listed: " + json );
        } finally {
            engine.deleteQuietly( "RestListSecretTitled" );
        }
    }

    private String doGetListQ( final PageListResource target, final String q ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( q ).when( request ).getParameter( "q" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        target.doGet( request, response );
        return sw.toString();
    }

    @Test
    void testListPages_authorsAreDisplayNames() throws Exception {
        AuthoredPages.save( engine, "RestListByLogin", "Body.", "janne" );
        AuthoredPages.save( engine, "RestListByLegacy", "Body.", "Legacy Person" );

        final JsonArray pages = gson.fromJson( doGetParams( java.util.Map.of( "prefix", "RestListBy" ) ),
                JsonObject.class ).getAsJsonArray( "pages" );

        assertEquals( 2, pages.size() );
        // alphabetical: RestListByLegacy, RestListByLogin
        assertEquals( "Legacy Person", pages.get( 0 ).getAsJsonObject().get( "author" ).getAsString() );
        assertEquals( "Janne Jalkanen", pages.get( 1 ).getAsJsonObject().get( "author" ).getAsString() );
    }

    // ----- Helper methods -----

    private String doGetList( final String prefix, final String limit, final String offset ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( prefix ).when( request ).getParameter( "prefix" );
        Mockito.doReturn( limit ).when( request ).getParameter( "limit" );
        Mockito.doReturn( offset ).when( request ).getParameter( "offset" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

}
