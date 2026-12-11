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

import java.time.Duration;
import static org.awaitility.Awaitility.await;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.MetadataValue;
import com.wikantik.api.knowledge.PageList;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.search.SearchResult;
import com.wikantik.search.FrontmatterMetadataCache;
import com.wikantik.search.SearchManager;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class SearchResourceTest {

    private static TestEngine engine;
    private static SearchResource servlet;
    private static ContextRetrievalService bridgingCrs;
    private final Gson gson = new Gson();

    // Per-class engine (see RestTestSupport javadoc). RestSearchAlpha/Beta are
    // static, read-only fixtures shared by every test; RestSearchFrontmatter /
    // RestSearchFmFields / SecSearchRestricted are created + cleaned up by their
    // own tests (see the try/finally blocks below and restoreCrs()).
    //
    // Identity: no test in this class needs an anonymous shared-session id via
    // the default HttpMockFactory helpers — every doSearch()-based test already
    // ran authenticated as admin even before this migration (engine.saveText()
    // below authenticates HttpMockFactory.SHARED_SESSION_ID, and setUp() used to
    // call saveText() before every test too, so the "doSearch" tests never
    // exercised anonymous behavior). The one test that requires genuine
    // anonymity, crsResultsFilteredByViewPermissionForAnonymous, builds its own
    // isolated mock HttpSession with a unique id rather than relying on
    // SHARED_SESSION_ID, so it is unaffected by shared-session state either way.
    @BeforeAll
    static void startEngine() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        // Without these the LuceneUpdater background thread waits INITIAL_DELAY
        // (60 s) before its first cycle — reindexPage() queues were never
        // processed inside the tests' retry budgets, so the searches returned
        // empty and the guarded assertions silently never ran (vacuous pass).
        // Same settings as LuceneSearchProviderTest/SearchManagerTest.
        props.setProperty( "wikantik.lucene.indexdelay", "0" );
        props.setProperty( "wikantik.lucene.initialdelay", "0" );
        engine = new TestEngine( props );

        // Create test pages for searching
        engine.saveText( "RestSearchAlpha", "Alpha page content for search testing." );
        engine.saveText( "RestSearchBeta", "Beta page content for search testing." );

        // Force reindex; the polling loops in the tests below wait for the
        // background indexer to catch up.
        final SearchManager sm = engine.getManager( SearchManager.class );
        final PageManager pmSetup = engine.getManager( PageManager.class );
        sm.reindexPage( pmSetup.getPage( "RestSearchAlpha" ) );
        sm.reindexPage( pmSetup.getPage( "RestSearchBeta" ) );

        // Register a ContextRetrievalService that delegates to the real SearchManager
        // so tests exercise the full HTTP layer without requiring pgvector or embeddings.
        bridgingCrs = new BridgingContextRetrievalService( engine );
        engine.setManager( ContextRetrievalService.class, bridgingCrs );

        servlet = new SearchResource();
        final ServletConfig config = Mockito.mock( ServletConfig.class );
        Mockito.doReturn( engine.getServletContext() ).when( config ).getServletContext();
        servlet.init( config );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    // Several tests below swap the ContextRetrievalService manager for a mock or
    // throwing stub. Restore the real bridging one after every test so later
    // tests — which rely on the live, per-class Lucene index — see it again.
    // Also clean up SecSearchRestricted, the one ad hoc page whose creator test
    // (crsResultsFilteredByViewPermissionForAnonymous) doesn't already wrap it in
    // a try/finally; deleteQuietly is a harmless no-op for every other test, the
    // same way the old per-method tearDown() called it unconditionally every time.
    @AfterEach
    void restoreEngineState() {
        engine.setManager( ContextRetrievalService.class, bridgingCrs );
        engine.deleteQuietly( "SecSearchRestricted" );
    }

    @Test
    void testSearchWithResults() throws Exception {
        final String json = doSearch( "Alpha", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "Alpha", obj.get( "query" ).getAsString() );
        assertTrue( obj.has( "results" ) );
        assertTrue( obj.has( "total" ) );
        assertTrue( obj.get( "results" ).isJsonArray() );
    }

    @Test
    void testSearchEmptyQueryReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( null ).when( request ).getParameter( "q" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testSearchBlankQueryReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( "   " ).when( request ).getParameter( "q" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testSearchNoResults() throws Exception {
        final String json = doSearch( "xyznonexistent99999", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "xyznonexistent99999", obj.get( "query" ).getAsString() );
        assertTrue( obj.has( "results" ) );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertEquals( 0, results.size() );
        assertEquals( 0, obj.get( "total" ).getAsInt() );
    }

    @Test
    void testSearchResultFields() throws Exception {
        final JsonArray results = awaitSearchResults( "Alpha" );

        final JsonObject entry = results.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "name" ), "search result entry should carry a name field" );
        assertTrue( entry.has( "score" ), "search result entry should carry a score field" );
    }

    @Test
    void testSearchWithLimit() throws Exception {
        final String json = doSearch( "search", "1" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "search", obj.get( "query" ).getAsString() );
        assertTrue( obj.has( "results" ) );
        assertTrue( obj.has( "total" ) );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertTrue( results.size() <= 1,
                "Results should be limited to 1 by the limit parameter" );
    }

    @Test
    void testSearchWithInvalidLimitUsesDefault() throws Exception {
        final String json = doSearch( "Alpha", "not-a-number" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        // Invalid limit should not cause an error; it should use the default
        assertFalse( obj.has( "error" ), "Invalid limit should not cause error" );
        assertEquals( "Alpha", obj.get( "query" ).getAsString() );
        assertTrue( obj.has( "results" ) );
    }

    @Test
    void testSearchResultsWithFrontmatter() throws Exception {
        // Create a page with frontmatter that the search will find
        engine.saveText( "RestSearchFrontmatter",
                "---\nsummary: A test summary\ntags: [search, test]\ncluster: TestCluster\n---\nFrontmatter search content." );
        try {
            final JsonArray results = awaitSearchResults( "Frontmatter" );

            // Find our specific page — it MUST be among the results.
            JsonObject entry = null;
            for ( int i = 0; i < results.size(); i++ ) {
                final JsonObject e = results.get( i ).getAsJsonObject();
                if ( "RestSearchFrontmatter".equals( e.get( "name" ).getAsString() ) ) {
                    entry = e;
                    break;
                }
            }
            assertNotNull( entry, "RestSearchFrontmatter should be indexed and found" );
            assertTrue( entry.has( "score" ), "Result should have score" );
            assertTrue( entry.get( "score" ).getAsDouble() > 0, "Score should be positive" );
            if ( entry.has( "summary" ) ) {
                assertEquals( "A test summary", entry.get( "summary" ).getAsString() );
            }
        } finally {
            try { engine.getManager( PageManager.class ).deletePage( "RestSearchFrontmatter" ); }
            catch ( final Exception e ) { /* ignore */ }
        }
    }

    @Test
    void testSearchResultHasCorrectFields() throws Exception {
        // We expect at least one result for "Alpha" since we created RestSearchAlpha.
        final JsonArray results = awaitSearchResults( "Alpha" );
        final JsonObject entry = results.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "name" ), "Result should have 'name'" );
        assertTrue( entry.has( "score" ), "Result should have 'score'" );
        assertFalse( entry.get( "name" ).getAsString().isEmpty(),
                "Name should not be empty" );
    }

    @Test
    void testSearchEmptyStringQueryReturns400() throws Exception {
        final String json = doSearch( "", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testSearchResultsContainExpectedPageFields() throws Exception {
        // Lucene indexing is asynchronous; poll until the indexer catches up.
        final JsonArray results = awaitSearchResults( "Alpha" );

        final JsonObject entry = results.get( 0 ).getAsJsonObject();
        // Core fields that SearchResource always sets
        assertTrue( entry.has( "name" ), "Result entry should have 'name'" );
        assertTrue( entry.has( "score" ), "Result entry should have 'score'" );
        // lastModified comes from the page — present when BridgingContextRetrievalService populates it
        assertTrue( entry.has( "lastModified" ), "Result entry should have 'lastModified'" );
        assertFalse( entry.get( "name" ).getAsString().isEmpty(), "Name should not be empty" );
        assertTrue( entry.get( "score" ).getAsDouble() > 0, "Score should be positive" );
    }

    @Test
    void testSearchResultsWithFrontmatterFields() throws Exception {
        // Create a page with full frontmatter
        engine.saveText( "RestSearchFmFields",
                "---\nsummary: Unique findable summary\ntags: [alpha, beta]\ncluster: test-cluster\n---\nUniqueFmFieldContent here." );
        final SearchManager sm = engine.getManager( SearchManager.class );
        sm.reindexPage( engine.getManager( PageManager.class ).getPage( "RestSearchFmFields" ) );

        try {
            // Poll until the indexer catches up and our page appears.
            final JsonArray res = awaitSearchResults( "UniqueFmFieldContent" );
            JsonObject foundEntry = null;
            for ( int i = 0; i < res.size(); i++ ) {
                final JsonObject e = res.get( i ).getAsJsonObject();
                if ( "RestSearchFmFields".equals( e.get( "name" ).getAsString() ) ) {
                    foundEntry = e;
                    break;
                }
            }
            assertNotNull( foundEntry, "RestSearchFmFields should be indexed and found" );

            // Verify frontmatter fields are extracted into the result
            assertEquals( "Unique findable summary", foundEntry.get( "summary" ).getAsString(),
                    "Summary should be extracted from frontmatter" );
            assertTrue( foundEntry.has( "tags" ), "Tags should be extracted from frontmatter" );
            assertEquals( "test-cluster", foundEntry.get( "cluster" ).getAsString(),
                    "Cluster should be extracted from frontmatter" );
        } finally {
            try { engine.getManager( PageManager.class ).deletePage( "RestSearchFmFields" ); }
            catch ( final Exception e ) { /* ignore */ }
        }
    }

    // ----- ContextRetrievalService integration -----

    @Test
    void crsReturnsOrderedResultsAsJsonArray() throws Exception {
        // Mock CRS returning a controlled ordered list.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final RetrievedPage beta = RetrievedPage.builder( "RestSearchBeta", 2.0 )
            .summary( "" )
            .lastModified( engine.getManager( PageManager.class ).getPage( "RestSearchBeta" ).getLastModified() )
            .build();
        final RetrievedPage alpha = RetrievedPage.builder( "RestSearchAlpha", 1.0 )
            .summary( "" )
            .lastModified( engine.getManager( PageManager.class ).getPage( "RestSearchAlpha" ).getLastModified() )
            .build();
        Mockito.doReturn( new RetrievalResult( "search", List.of( beta, alpha ), 2 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        final String json = doSearch( "search", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertTrue( results.size() >= 2, "Expected both pages back, got: " + results );
        assertEquals( "RestSearchBeta", results.get( 0 ).getAsJsonObject().get( "name" ).getAsString() );
        assertEquals( "RestSearchAlpha", results.get( 1 ).getAsJsonObject().get( "name" ).getAsString() );
    }

    @Test
    void theRetrievalSearchRunsAsTheRequestingCaller() throws Exception {
        // The lexical (BM25) half filters by the session it runs as; a session-less context made every restricted
        // page invisible to it, even for a caller allowed to view the page.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        Mockito.doReturn( new RetrievalResult( "search", List.of(), 0 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        doSearch( "search", null );

        final org.mockito.ArgumentCaptor< com.wikantik.api.core.Context > caller =
                org.mockito.ArgumentCaptor.forClass( com.wikantik.api.core.Context.class );
        Mockito.verify( mockCrs ).retrieve( Mockito.any(), caller.capture() );
        assertNotNull( caller.getValue(), "the search must hand the retrieval service the caller's context" );
        assertNotNull( caller.getValue().getWikiSession(), "with the caller's session" );
    }

    @Test
    void authorFromTheRetrievalServiceIsServedAsIs_notResolvedASecondTime() throws Exception {
        // The retrieval service owns turning a stored principal into a display name. The seeded account with the
        // login "janne" has the display name "Janne Jalkanen": a resource that resolved the already-resolved string
        // "janne" again would silently swap one person for another.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final RetrievedPage alpha = RetrievedPage.builder( "RestSearchAlpha", 1.0 )
            .summary( "" )
            .author( "janne" )
            .build();
        Mockito.doReturn( new RetrievalResult( "Alpha", List.of( alpha ), 1 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        final JsonObject entry = gson.fromJson( doSearch( "Alpha", null ), JsonObject.class )
            .getAsJsonArray( "results" ).get( 0 ).getAsJsonObject();

        assertEquals( "janne", entry.get( "author" ).getAsString() );
    }

    @Test
    void crsResultWithChunksExposesContextsField() throws Exception {
        // Verify that contributingChunks are serialized as the 'contexts' field.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final RetrievedChunk chunk = new RetrievedChunk( List.of( "Intro" ), "Alpha chunk body.", 1.5, List.of() );
        final RetrievedPage alpha = RetrievedPage.builder( "RestSearchAlpha", 3.0 )
            .summary( "" )
            .contributingChunks( List.of( chunk ) )
            .build();
        Mockito.doReturn( new RetrievalResult( "Alpha", List.of( alpha ), 1 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        final String json = doSearch( "Alpha", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertEquals( 1, results.size() );
        final JsonObject entry = results.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "contexts" ), "contexts field should be present when chunks exist" );
        final JsonArray contexts = entry.getAsJsonArray( "contexts" );
        assertEquals( "Alpha chunk body.", contexts.get( 0 ).getAsString() );
    }

    @Test
    void crsZeroScorePageIncludedInResults() throws Exception {
        // Dense-only page: exists in results with score 0, no chunks — mirrors old DenseOnlySearchResult.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final RetrievedPage denseOnly = RetrievedPage.builder( "RestSearchAlpha", 0.0 )
            .summary( "" )
            .build();
        Mockito.doReturn( new RetrievalResult( "search", List.of( denseOnly ), 1 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        final String json = doSearch( "search", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertFalse( results.isEmpty(), "Zero-score page must still appear in results" );
        assertEquals( "RestSearchAlpha", results.get( 0 ).getAsJsonObject().get( "name" ).getAsString() );
        assertEquals( 0.0, results.get( 0 ).getAsJsonObject().get( "score" ).getAsDouble(), 0.0001 );
    }

    @Test
    void crsDerivedPageIncludesDerivedFlagInResults() throws Exception {
        // A page synced from an external source (derived_from frontmatter) must surface
        // a "derived": true marker so the frontend can badge it; non-derived pages must
        // omit the field entirely rather than serialize a redundant "derived": false.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final RetrievedPage derivedPage = RetrievedPage.builder( "RestSearchAlpha", 1.0 )
            .summary( "" )
            .derived( true )
            .build();
        final RetrievedPage nativePage = RetrievedPage.builder( "RestSearchBeta", 2.0 )
            .summary( "" )
            .build();
        Mockito.doReturn( new RetrievalResult( "search", List.of( nativePage, derivedPage ), 2 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        final String json = doSearch( "search", null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertEquals( 2, results.size() );

        final JsonObject beta = results.get( 0 ).getAsJsonObject();
        assertEquals( "RestSearchBeta", beta.get( "name" ).getAsString() );
        assertFalse( beta.has( "derived" ), "non-derived pages must not carry a derived field" );

        final JsonObject alpha = results.get( 1 ).getAsJsonObject();
        assertEquals( "RestSearchAlpha", alpha.get( "name" ).getAsString() );
        assertTrue( alpha.get( "derived" ).getAsBoolean(), "derived pages must carry derived: true" );
    }

    @Test
    void limitCapsCrsResults() throws Exception {
        // CRS returns 3 pages; limit=1 → only 1 in the response.
        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final List< RetrievedPage > pages = List.of(
            RetrievedPage.builder( "RestSearchAlpha", 3.0 ).summary( "" ).build(),
            RetrievedPage.builder( "RestSearchBeta", 2.0 ).summary( "" ).build(),
            RetrievedPage.builder( "ExtraPage", 1.0 ).summary( "" ).build()
        );
        Mockito.doReturn( new RetrievalResult( "search", pages, 3 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        final String json = doSearch( "search", "1" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray results = obj.getAsJsonArray( "results" );
        assertEquals( 1, results.size(), "limit=1 should cap results to 1" );
        assertEquals( "RestSearchAlpha", results.get( 0 ).getAsJsonObject().get( "name" ).getAsString() );
    }

    @Test
    void crsNotConfiguredReturns500() throws Exception {
        // Simulate CRS not registered by using a mock engine that returns null for CRS.
        // We can't put null into the manager map, so we install a stub that signals absence
        // via a fresh engine instance that has no CRS registered.
        final Properties props = TestEngine.getTestProperties();
        TestEngine engineWithoutCrs = null;
        try {
            engineWithoutCrs = new TestEngine( props );
            // Do NOT register a ContextRetrievalService — engine.getManager returns null.

            final SearchResource nocrsSvl = new SearchResource();
            final ServletConfig config = Mockito.mock( ServletConfig.class );
            Mockito.doReturn( engineWithoutCrs.getServletContext() ).when( config ).getServletContext();
            nocrsSvl.init( config );

            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
            Mockito.doReturn( "Alpha" ).when( request ).getParameter( "q" );
            Mockito.doReturn( null ).when( request ).getParameter( "limit" );

            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter sw = new StringWriter();
            Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

            nocrsSvl.doGet( request, response );
            Mockito.verify( response ).setStatus( HttpServletResponse.SC_INTERNAL_SERVER_ERROR );
            final JsonObject body = gson.fromJson( sw.toString(), JsonObject.class );
            assertTrue( body.get( "error" ).getAsBoolean() );
        } finally {
            if ( engineWithoutCrs != null ) engineWithoutCrs.stop();
        }
    }

    @Test
    void luceneParseFailureReturns400NotServerError() throws Exception {
        // CRS throws a RuntimeException wrapping a ProviderException wrapping a Lucene
        // ParseException → SearchResource.isLuceneParseError walks the cause chain → 400.
        final ContextRetrievalService throwingCrs = Mockito.mock( ContextRetrievalService.class );
        final ProviderException wrap = new ProviderException(
            "You have entered a query Lucene cannot process [...]: parse fail",
            new org.apache.lucene.queryparser.classic.ParseException( "bad syntax" ) );
        Mockito.doThrow( new RuntimeException( "retrieval error", wrap ) )
               .when( throwingCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, throwingCrs );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( "[a-z]+.*" ).when( request ).getParameter( "q" );
        Mockito.doReturn( null ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        final JsonObject body = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( body.get( "message" ).getAsString().startsWith( "Invalid search query" ) );
    }

    @Test
    void nonParseSearchFailureStillReturns500() throws Exception {
        // CRS throws a plain RuntimeException → 500.
        final ContextRetrievalService throwingCrs = Mockito.mock( ContextRetrievalService.class );
        Mockito.doThrow( new RuntimeException( "disk offline" ) )
               .when( throwingCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, throwingCrs );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( "Alpha" ).when( request ).getParameter( "q" );
        Mockito.doReturn( null ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_INTERNAL_SERVER_ERROR );
        assertFalse( sw.toString().contains( "disk offline" ),
                "an internal exception message must not reach the client: " + sw );
    }

    @Test
    void negativeLimitReturns400NotHtml500() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( "Alpha" ).when( request ).getParameter( "q" );
        Mockito.doReturn( "-5" ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
        final JsonObject body = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( body.has( "error" ) && body.get( "error" ).getAsBoolean() );
        assertTrue( body.get( "message" ).getAsString().contains( "limit" ) );
    }

    @Test
    void limitAboveCapReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( "Alpha" ).when( request ).getParameter( "q" );
        Mockito.doReturn( "9999" ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_BAD_REQUEST );
    }

    /**
     * Security: the REST search path delegates to {@link ContextRetrievalService},
     * which does not apply page-level view ACLs. An anonymous caller must never see a
     * page (or its chunk text) that its session is not permitted to view, even when the
     * retrieval backend returns it.
     */
    @Test
    void crsResultsFilteredByViewPermissionForAnonymous() throws Exception {
        engine.saveText( "SecSearchRestricted", "[{ALLOW view Admin}]\nSecret zzqq content." );

        final ContextRetrievalService mockCrs = Mockito.mock( ContextRetrievalService.class );
        final RetrievedChunk chunk = new RetrievedChunk( List.of( "Intro" ), "Secret zzqq chunk body.", 2.0, List.of() );
        final RetrievedPage restricted = RetrievedPage.builder( "SecSearchRestricted", 2.0 )
            .summary( "" )
            .contributingChunks( List.of( chunk ) )
            .build();
        final RetrievedPage publicPage = RetrievedPage.builder( "RestSearchAlpha", 1.0 )
            .summary( "" )
            .build();
        Mockito.doReturn( new RetrievalResult( "zzqq", List.of( restricted, publicPage ), 2 ) )
               .when( mockCrs ).retrieve( Mockito.any(), Mockito.any() );
        engine.setManager( ContextRetrievalService.class, mockCrs );

        // Anonymous request: a fresh, not-logged-in session id.
        final jakarta.servlet.http.HttpSession sess = Mockito.mock( jakarta.servlet.http.HttpSession.class );
        Mockito.doReturn( "anon-search-" + System.nanoTime() ).when( sess ).getId();
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( "zzqq" ).when( request ).getParameter( "q" );
        Mockito.doReturn( null ).when( request ).getParameter( "limit" );
        Mockito.doReturn( sess ).when( request ).getSession();
        Mockito.doReturn( sess ).when( request ).getSession( Mockito.anyBoolean() );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );

        final String body = sw.toString();
        final JsonObject obj = gson.fromJson( body, JsonObject.class );
        final JsonArray results = obj.getAsJsonArray( "results" );
        final java.util.Set< String > names = new java.util.HashSet<>();
        for ( int i = 0; i < results.size(); i++ ) {
            names.add( results.get( i ).getAsJsonObject().get( "name" ).getAsString() );
        }
        assertFalse( names.contains( "SecSearchRestricted" ),
                "ACL-restricted page must NOT appear in anonymous search results" );
        assertFalse( body.contains( "Secret zzqq chunk body." ),
                "Restricted chunk text must never leak through the search endpoint" );
        assertTrue( names.contains( "RestSearchAlpha" ),
                "Public page should still be returned" );
    }

    // ----- Helper methods -----

    /**
     * Polls the search endpoint until {@code query} yields at least one result
     * (the Lucene updater indexes on a background thread even with zero
     * delays), failing the test if nothing lands within the budget. A miss is
     * a real defect, never a silent skip — the previous if-guarded pattern let
     * these tests pass vacuously for as long as the indexer never ran at all.
     */
    private JsonArray awaitSearchResults( final String query ) throws Exception {
        final java.util.concurrent.atomic.AtomicReference< JsonArray > found = new java.util.concurrent.atomic.AtomicReference<>();
        await( "Search for '" + query + "' returned no results within 10s — Lucene indexer never caught up" )
                .atMost( Duration.ofSeconds( 10 ) ).pollDelay( java.time.Duration.ZERO ).pollInterval( Duration.ofMillis( 100 ) ).until( () -> {
                    final JsonObject obj = gson.fromJson( doSearch( query, null ), JsonObject.class );
                    final JsonArray results = obj.getAsJsonArray( "results" );
                    if ( results != null && results.size() > 0 ) {
                        found.set( results );
                        return true;
                    }
                    return false;
                } );
        return found.get();
    }

    private String doSearch( final String query, final String limit ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/search" );
        Mockito.doReturn( query ).when( request ).getParameter( "q" );
        Mockito.doReturn( limit ).when( request ).getParameter( "limit" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    /**
     * A thin {@link ContextRetrievalService} adapter that delegates to the
     * real {@link SearchManager} and {@link FrontmatterMetadataCache} already
     * wired in the test {@link TestEngine}. This lets the basic search tests
     * exercise the full HTTP layer (parameter parsing, JSON serialisation,
     * limit capping) against a live Lucene index without requiring pgvector,
     * embeddings, or any other optional service.
     */
    private static final class BridgingContextRetrievalService implements ContextRetrievalService {

        private final TestEngine engine;

        BridgingContextRetrievalService( final TestEngine engine ) {
            this.engine = engine;
        }

        @Override
        public RetrievalResult retrieve( final ContextQuery query ) {
            final SearchManager sm = engine.getManager( SearchManager.class );
            final FrontmatterMetadataCache fmCache = engine.getManager( FrontmatterMetadataCache.class );
            final com.wikantik.api.core.Context ctx;
            try {
                ctx = com.wikantik.api.spi.Wiki.context().create(
                    engine, null, com.wikantik.api.core.ContextEnum.WIKI_FIND.getRequestContext() );
            } catch ( final Exception e ) {
                throw new RuntimeException( "Context creation failed", e );
            }
            final Collection< SearchResult > raw;
            try {
                raw = sm.findPages( query.query(), ctx );
            } catch ( final Exception e ) {
                throw new RuntimeException( e );
            }
            if ( raw == null || raw.isEmpty() ) {
                return new RetrievalResult( query.query(), List.of(), 0 );
            }

            final List< RetrievedPage > pages = new ArrayList<>();
            for ( final SearchResult sr : raw ) {
                final Page page = sr.getPage();
                if ( page == null ) continue;
                final Map< String, Object > fm = fmCache != null
                    ? fmCache.get( page.getName(), page.getLastModified() )
                    : Map.of();
                final String summary = fm.get( "summary" ) != null ? fm.get( "summary" ).toString() : "";
                @SuppressWarnings( "unchecked" )
                final List< String > tags = fm.get( "tags" ) instanceof List
                    ? (List< String >) fm.get( "tags" ) : null;
                final String cluster = fm.get( "cluster" ) != null ? fm.get( "cluster" ).toString() : null;
                // Translate Lucene context snippets to RetrievedChunk list so that
                // 'contexts' field in the JSON response contains actual text.
                final List< RetrievedChunk > chunks = new ArrayList<>();
                final String[] ctxs = sr.getContexts();
                if ( ctxs != null ) {
                    for ( final String snippet : ctxs ) {
                        if ( snippet != null && !snippet.isBlank() ) {
                            chunks.add( new RetrievedChunk( List.of(), snippet, sr.getScore(), List.of() ) );
                        }
                    }
                }
                pages.add( new RetrievedPage(
                    page.getName(), null, sr.getScore(), summary, cluster,
                    tags, chunks, null, page.getAuthor(), page.getLastModified(), false ) );
            }
            return new RetrievalResult( query.query(), pages, pages.size() );
        }

        @Override
        public RetrievedPage getPage( final String pageName ) {
            return null;
        }

        @Override
        public PageList listPages( final PageListFilter filter, final java.util.function.Predicate< String > viewable ) {
            return new PageList( List.of(), 0, 0, 0 );
        }

        @Override
        public List< MetadataValue > listMetadataValues( final String field, final java.util.function.Predicate< String > viewable ) {
            return List.of();
        }
    }
}
