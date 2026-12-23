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
import com.wikantik.api.core.Session;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.search.embedding.PageEmbeddingSimilarity;
import com.wikantik.search.embedding.PageEmbeddingSimilarity.ScoredPage;
import com.wikantik.search.subsystem.SearchSubsystem;
import com.wikantik.WikiSubsystems;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PageResourceTest {

    private static TestEngine engine;
    private static PageResource servlet;
    private final Gson gson = new Gson();

    // Per-class engine (see RestTestSupport javadoc): fixture pages are reused by
    // name across tests but fully cleaned in @AfterEach via deleteQuietly (unchanged
    // from the old per-test tearDown, minus engine.stop()); "RestBadVersionPage"
    // added below — it was an untracked leak even under the old per-test engine,
    // harmless there only because the whole engine was discarded every test. Only
    // the authorship tests (loginAs) authenticate the shared HttpMockFactory session id
    // for the rest of the class — audited: no other test here asserts on identity-dependent response
    // content (permission checks assert key presence, not values; rename/delete
    // tests bypass auth via spies or PageManager directly), so this doesn't change
    // any assertion's outcome. The CORS tests mutate wikantik.cors.allowedOrigins
    // without restoring it — reset in @AfterEach too, for the same reason.
    @BeforeAll
    static void startEngine() throws Exception {
        // Main is a system page in a deployed wiki (it ships in the wikipages jar); make it one here
        engine = TestEngine.build( java.util.Map.entry( "wikantik.systemPages.extraPatterns", "Main" ) );
        servlet = RestTestSupport.initServlet( PageResource::new, engine );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @AfterEach
    void tearDown() {
        engine.deleteQuietly( "RestTestPage", "RestEventPage", "RestTestFrontmatter", "RestPutPage",
                "RestDeletePage", "RestRenderPage", "RestPluginPage", "RestPluginLinkPage", "RestEditLinkPage",
                "RestVersionPage", "RestPatchMergePage", "RestPatchReplacePage", "RestRenameSource",
                "RestRenameTarget", "RestRenameExisting", "RestBadVersionPage",
                "RestNoParsePage", "RestRenderMetaPage", "RestPreviewPage", "RestPreviewBare",
                "RestAuthorLoginPage", "RestAuthorLegacyPage", "RestAuthorEmailPage", "RestAuthorFrontmatterPage",
                "RestAuthorPatchPage", "RestSimSource", "RestSimViewable", "RestSimRestricted" );
        engine.getWikiProperties().remove( "wikantik.cors.allowedOrigins" );
    }

    /**
     * Guard from the 2026-09-25 profiling campaign: a page read that is not rendering
     * must not force a markdown parse.
     *
     * <p>After the authorization fix, {@code CachingProvider.refreshMetadata} was still
     * 10.00% of ALL CPU and <b>100% of it arrived through this endpoint</b> —
     * {@code doGet}'s own {@code pm.getPage}. The parse exists to populate {@code [{SET}]}
     * page variables, which only the rendering path consumes: this payload takes its
     * metadata from {@code FrontmatterParser.parse(rawText)} directly and otherwise reads
     * only name/version/author/lastModified.</p>
     *
     * <p>Asserted as a PROPERTY of the cached page rather than as "which accessor was
     * called", because an earlier guard in this campaign asserted the call site and passed
     * while the system carried on parsing on every request.</p>
     */
    @Test
    void nonRenderGetMustNotForceMetadataParse() throws Exception {
        engine.saveText( "RestNoParsePage", "Body that needs no page variables." );

        final PageManager pm = engine.getManager( PageManager.class );

        // saveText parses the page as a side effect, so the cached instance ALREADY
        // carries metadata. Clear just the flag (clearHasMetadata preserves attributes
        // and the ACL) so this guard observes the ENDPOINT instead of its own setup.
        // Without this the test fails for the wrong reason — it did, on 2026-09-26,
        // and briefly looked like a doGet defect.
        final com.wikantik.api.core.Page seeded =
                pm.getPageWithoutMetadata( "RestNoParsePage", PageProvider.LATEST_VERSION );
        assertNotNull( seeded );
        seeded.clearHasMetadata();
        assertFalse( seeded.hasMetadata(), "PRECONDITION: flag cleared before the GET" );

        doGet( "RestNoParsePage" );

        final com.wikantik.api.core.Page cached =
                pm.getPageWithoutMetadata( "RestNoParsePage", PageProvider.LATEST_VERSION );
        assertNotNull( cached );
        assertFalse( cached.hasMetadata(),
            "a GET without ?render=true must not trigger refreshMetadata's flexmark parse" );
    }

    /**
     * The other direction of the same conditional, and the real risk of the change:
     * {@code ?render=true} builds {@code Wiki.context().create(engine, request, page)} and
     * calls {@code textToHTML}, so the metadata parse MUST still happen there or
     * {@code [{SET}]} page variables silently stop resolving in rendered output.
     */
    @Test
    void renderGetStillPopulatesMetadataForPageVariables() throws Exception {
        engine.saveText( "RestRenderMetaPage", "Rendered **body** text." );

        final PageManager pmRender = engine.getManager( PageManager.class );
        // Same trap as the sibling guard: without clearing the flag first, the
        // assertion below passes whether or not render=true parses anything.
        final com.wikantik.api.core.Page seededRender =
                pmRender.getPageWithoutMetadata( "RestRenderMetaPage", PageProvider.LATEST_VERSION );
        assertNotNull( seededRender );
        seededRender.clearHasMetadata();
        assertFalse( seededRender.hasMetadata(), "PRECONDITION: flag cleared before the render GET" );

        final String json = doGetWithParams( "RestRenderMetaPage", Map.of( "render", "true" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        assertNotNull( obj.get( "contentHtml" ), "render=true must return rendered HTML" );
        assertFalse( obj.get( "contentHtml" ).isJsonNull(),
            "render=true must not degrade to a null contentHtml" );

        final com.wikantik.api.core.Page cached =
                pmRender.getPageWithoutMetadata( "RestRenderMetaPage", PageProvider.LATEST_VERSION );
        assertNotNull( cached );
        assertTrue( cached.hasMetadata(),
            "render=true MUST keep the metadata parse so [{SET}] page variables resolve" );
    }

    @Test
    void testGetPage() throws Exception {
        engine.saveText( "RestTestPage", "Hello from REST test." );

        final String json = doGet( "RestTestPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestTestPage", obj.get( "name" ).getAsString() );
        assertTrue( obj.get( "content" ).getAsString().contains( "Hello from REST test." ) );
        assertTrue( obj.get( "exists" ).getAsBoolean() );
        assertTrue( obj.get( "version" ).getAsInt() >= 1 );
    }

    @Test
    void pageGetCarriesDraftActive() throws Exception {
        engine.saveText( "RestDraftActivePage", "Hello draft." );
        final var store = new com.wikantik.collab.testing.InMemoryCollabStore();
        final var wiring = com.wikantik.collab.adapter.CollabTestWiring.wire( engine, store );
        try {
            assertFalse( gson.fromJson( doGet( "RestDraftActivePage" ), JsonObject.class ).get( "draft_active" ).getAsBoolean() );

            final Session admin = engine.adminSession();
            final String key = com.wikantik.auth.AuthorKeys.authorKeyFor( admin );
            com.wikantik.collab.adapter.CollabEngineAccess.registry( engine ).join( "RestDraftActivePage",
                new com.wikantik.collab.model.JoinRequest( key, null, admin, "Admin", null, null ) );

            assertTrue( gson.fromJson( doGet( "RestDraftActivePage" ), JsonObject.class ).get( "draft_active" ).getAsBoolean() );
        } finally {
            wiring.close();
            engine.deleteQuietly( "RestDraftActivePage" );
        }
    }

    @Test
    void pageGetDraftActiveIsFalseWhenCollabIsNotWired() throws Exception {
        engine.saveText( "RestDraftUnwiredPage", "Hello." );
        try {
            final JsonObject obj = gson.fromJson( doGet( "RestDraftUnwiredPage" ), JsonObject.class );
            assertTrue( obj.has( "draft_active" ) );
            assertFalse( obj.get( "draft_active" ).getAsBoolean() );
        } finally {
            engine.deleteQuietly( "RestDraftUnwiredPage" );
        }
    }

    @Test
    void testGetPageFiresPageRequestedEvent() throws Exception {
        // Regression: wikantik_page_views_total stayed 0 because no code path
        // ever fired PAGE_REQUESTED. A GET of an existing page must fire it.
        engine.saveText( "RestEventPage", "Body for the page-view event test." );

        final AtomicInteger pageRequested = new AtomicInteger();
        WikiEventManager.addWikiEventListener( engine, event -> {
            if ( event instanceof WikiPageEvent && event.getType() == WikiPageEvent.PAGE_REQUESTED ) {
                pageRequested.incrementAndGet();
            }
        } );

        doGet( "RestEventPage" );

        assertEquals( 1, pageRequested.get(),
                "GET /api/pages/{name} must fire exactly one PAGE_REQUESTED event "
                + "so wikantik_page_views_total increments" );
    }

    @Test
    void testGetMissingPageDoesNotFirePageRequested() throws Exception {
        final AtomicInteger pageRequested = new AtomicInteger();
        WikiEventManager.addWikiEventListener( engine, event -> {
            if ( event instanceof WikiPageEvent && event.getType() == WikiPageEvent.PAGE_REQUESTED ) {
                pageRequested.incrementAndGet();
            }
        } );

        doGet( "NoSuchRestEventPage" );

        assertEquals( 0, pageRequested.get(),
                "A 404 must not count as a page view" );
    }

    @Test
    void testGetPageWithFrontmatter() throws Exception {
        engine.saveText( "RestTestFrontmatter",
                "---\ntype: article\ntags: [rest, test]\n---\nBody content here." );

        final String json = doGet( "RestTestFrontmatter" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestTestFrontmatter", obj.get( "name" ).getAsString() );
        assertTrue( obj.get( "content" ).getAsString().contains( "Body content here." ) );
        assertNotNull( obj.get( "metadata" ) );
        assertTrue( obj.get( "metadata" ).isJsonObject() );
        assertEquals( "article", obj.getAsJsonObject( "metadata" ).get( "type" ).getAsString() );
    }

    /**
     * The reader must be able to render the cluster declaration without a second
     * request, and whether a cluster has a hub is not in the page's own frontmatter —
     * so the server derives it onto the payload.
     */
    @Test
    void testGetPageIncludesDerivedClusterStatus() throws Exception {
        engine.saveText( "RestClusterStatusHub",
                "---\ntype: hub\ncluster: rest-status-demo\n---\nHub body." );
        engine.saveText( "RestClusterStatusMember",
                "---\ntype: article\ncluster: rest-status-demo\n---\nMember body." );

        final String json = doGet( "RestClusterStatusMember" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "cluster_status" ), "expected cluster_status on the payload, got: " + json );
        final JsonObject status = obj.getAsJsonObject( "cluster_status" );
        assertEquals( "rest-status-demo", status.get( "path" ).getAsString() );
        // hub_slug is omitted when no hub declares the cluster, so the signal the client
        // renders must be a boolean that cannot vanish from the payload.
        assertTrue( status.has( "hub_declared" ), "hub_declared must always be present: " + status );
        assertTrue( status.has( "member_count" ), "member_count must always be present: " + status );
    }

    /** A hub's member count covers the members the caller may view, like every other cluster count. */
    @Test
    void clusterStatusCountsOnlyMembersTheCallerMayView() throws Exception {
        engine.saveText( "RestCountHub", "---\ntype: hub\ncluster: rest-count-demo\n---\nHub body." );
        engine.saveText( "RestCountOpenA", "---\ncluster: rest-count-demo\n---\nA." );
        engine.saveText( "RestCountOpenB", "---\ncluster: rest-count-demo\n---\nB." );
        engine.saveText( "RestCountSecret", "---\ncluster: rest-count-demo\n---\n[{ALLOW view Admin}]\nSecret." );
        final java.util.function.Function< String, com.wikantik.api.pagegraph.PageDescriptor > d = slug ->
                new com.wikantik.api.pagegraph.PageDescriptor( "01COUNT" + slug, slug, slug,
                        com.wikantik.api.pagegraph.PageType.ARTICLE, "rest-count-demo", List.of(), null,
                        java.time.Instant.now(), false );
        final com.wikantik.api.pagegraph.StructuralIndexService idx =
                Mockito.mock( com.wikantik.api.pagegraph.StructuralIndexService.class );
        Mockito.doReturn( java.util.Optional.of( new com.wikantik.api.pagegraph.ClusterDetails( "rest-count-demo",
                d.apply( "RestCountHub" ), List.of( d.apply( "RestCountOpenA" ), d.apply( "RestCountOpenB" ),
                d.apply( "RestCountSecret" ) ), Map.of(), java.time.Instant.now() ) ) )
                .when( idx ).getCluster( "rest-count-demo" );
        final WikiSubsystems real = servlet.getSubsystems();
        final com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services pageGraph =
                Mockito.mock( com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services.class );
        Mockito.doReturn( idx ).when( pageGraph ).structuralIndexService();
        final PageResource indexAware = Mockito.spy( servlet );
        Mockito.doReturn( new WikiSubsystems( real.core(), real.persistence(), real.auth(), real.page(),
                real.rendering(), real.search(), real.knowledge(), pageGraph ) ).when( indexAware ).getSubsystems();

        final JsonObject asGuest = gson.fromJson( doGetAnonymouslyWith( indexAware, "RestCountHub" ), JsonObject.class )
                .getAsJsonObject( "cluster_status" );
        assertEquals( "RestCountHub", asGuest.get( "hub_slug" ).getAsString(), asGuest.toString() );
        assertEquals( 2, asGuest.get( "member_count" ).getAsInt(),
                "the guest's count must leave out the member they may not view: " + asGuest );
    }

    /**
     * ClusterDeclarationDesign Phase 5: a page may name several clusters. The first is the
     * primary and keeps driving placement, so {@code path} must not change meaning; the rest
     * arrive as {@code memberships} so the reader can see every home the page has.
     */
    @Test
    void testGetPageCarriesEveryClusterMembership() throws Exception {
        engine.saveText( "RestMultiHubA",
                "---\ntype: hub\ncluster: rest-multi-a\n---\nHub A." );
        engine.saveText( "RestMultiHubB",
                "---\ntype: hub\ncluster: rest-multi-b\n---\nHub B." );
        engine.saveText( "RestMultiMember",
                "---\ntype: article\ncluster:\n  - rest-multi-a\n  - rest-multi-b\n---\nMember body." );

        final String json = doGet( "RestMultiMember" );
        final JsonObject status = gson.fromJson( json, JsonObject.class ).getAsJsonObject( "cluster_status" );

        assertEquals( "rest-multi-a", status.get( "path" ).getAsString(),
                      "the first membership is the primary: " + status );
        assertTrue( status.has( "memberships" ), "expected memberships on a multi-cluster page: " + status );
        final JsonArray memberships = status.getAsJsonArray( "memberships" );
        assertEquals( 2, memberships.size(), "both memberships must be present: " + status );
        assertEquals( "rest-multi-a", memberships.get( 0 ).getAsJsonObject().get( "path" ).getAsString() );
        assertEquals( "rest-multi-b", memberships.get( 1 ).getAsJsonObject().get( "path" ).getAsString() );
        // Presence, not value: whether a hub declares the cluster depends on the structural
        // index having caught up with these just-saved pages, which it has not in this engine.
        // Asserting the value here would test index warm-up rather than the payload — the
        // declaration lookup itself is covered by the projection tests.
        assertTrue( memberships.get( 1 ).getAsJsonObject().has( "hub_declared" ),
                    "every membership must carry hub_declared: " + status );
    }

    /** A single-cluster page must look exactly as it did before Phase 5. */
    @Test
    void testGetPageOmitsMembershipsForASingleClusterPage() throws Exception {
        engine.saveText( "RestSingleClusterPage",
                "---\ntype: article\ncluster: rest-single-demo\n---\nBody." );

        final String json = doGet( "RestSingleClusterPage" );
        final JsonObject status = gson.fromJson( json, JsonObject.class ).getAsJsonObject( "cluster_status" );

        assertEquals( "rest-single-demo", status.get( "path" ).getAsString() );
        assertFalse( status.has( "memberships" ),
                     "a single-cluster page must not carry a memberships array: " + status );
    }

    @Test
    void testGetPageOmitsClusterStatusWhenPageHasNoCluster() throws Exception {
        engine.saveText( "RestNoClusterPage", "---\ntype: article\n---\nNo cluster here." );

        final String json = doGet( "RestNoClusterPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "cluster_status" ) && obj.get( "cluster_status" ).isJsonObject(),
                     "a page with no cluster must not carry a cluster_status object" );
    }

    @Test
    void testGetPageNotFound() throws Exception {
        final String json = doGet( "NonExistentPage12345" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testGetPageMissingName() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( null ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPutPageCreateNew() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "New page content" );
        body.addProperty( "changeNote", "Created via REST" );

        final String json = doPut( "RestPutPage", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "RestPutPage", obj.get( "name" ).getAsString() );

        // Verify page was actually saved
        final PageManager pm = engine.getManager( PageManager.class );
        assertNotNull( pm.getPage( "RestPutPage" ) );
    }

    // ----- A save that was stored but failed in its post-save handling -----

    /** A post-save filter that fails, with a message that must not reach the client (D5), on pages named "RestPostFail*". */
    private static void installFailingPostSaveFilter() {
        engine.getManager( com.wikantik.filters.FilterManager.class ).addPageFilter( new com.wikantik.api.filters.PageFilter() {
            @Override
            public void postSave( final com.wikantik.api.core.Context context, final String content ) {
                if( context.getPage().getName().startsWith( "RestPostFail" ) && content.contains( "TRIGGER" ) ) {
                    throw new IllegalStateException( "boom at /srv/secret/path/index.lock" );
                }
            }
        }, 0 );
    }

    private String sendSaved( final String pageName, final JsonObject body, final boolean patch,
                              final HttpServletResponse response ) throws Exception {
        final HttpServletRequest request = createRequest( pageName );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        if( patch ) {
            servlet.doPatch( request, response );
        } else {
            servlet.doPut( request, response );
        }
        return sw.toString();
    }

    @Test
    void aPutStoredButFailingAfterTheSaveAnswers200WithTheVersionAndAGenericWarning() throws Exception {
        installFailingPostSaveFilter();
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "TRIGGER the failing filter" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final String json = sendSaved( "RestPostFailPut", body, false, response );
        try {
            Mockito.verify( response, Mockito.never() ).setStatus( Mockito.intThat( s -> s >= 400 ) );
            Mockito.verify( response, Mockito.never() ).sendError( Mockito.anyInt(), Mockito.anyString() );
            Mockito.verify( response, Mockito.never() ).sendError( Mockito.anyInt() );
            assertFalse( json.contains( "/srv/secret" ), json );
            assertFalse( json.contains( "boom" ), json );
            final JsonObject obj = gson.fromJson( json, JsonObject.class );
            assertTrue( obj.get( "success" ).getAsBoolean(), json );
            assertEquals( 1, obj.get( "version" ).getAsInt(), json );
            final JsonArray warnings = obj.getAsJsonArray( "warnings" );
            assertEquals( 1, warnings.size(), json );
            assertEquals( PageApiLimits.POST_SAVE_FAILED_CODE, warnings.get( 0 ).getAsJsonObject().get( "code" ).getAsString() );
            assertEquals( PageApiLimits.POST_SAVE_FAILED_MESSAGE,
                    warnings.get( 0 ).getAsJsonObject().get( "message" ).getAsString() );
            assertNotNull( engine.getManager( PageManager.class ).getPage( "RestPostFailPut" ) );
        } finally {
            engine.deleteQuietly( "RestPostFailPut" );
        }
    }

    @Test
    void aPutThatDropsLiveValueTokensStillSavesAndWarns() throws Exception {
        engine.saveText( "RestLostToken", "The wiki holds {{wiki:articles}} articles." );
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "The wiki holds 1,100 articles." );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final String json = sendSaved( "RestLostToken", body, false, response );
        try {
            final JsonObject obj = gson.fromJson( json, JsonObject.class );
            assertTrue( obj.get( "success" ).getAsBoolean(), json );
            final JsonArray warnings = obj.getAsJsonArray( "warnings" );
            assertEquals( 1, warnings.size(), json );
            assertEquals( "livevalues.lost", warnings.get( 0 ).getAsJsonObject().get( "code" ).getAsString() );
            assertTrue( warnings.get( 0 ).getAsJsonObject().get( "message" ).getAsString().contains( "{{wiki:articles}}" ), json );
        } finally {
            engine.deleteQuietly( "RestLostToken" );
        }
    }

    @Test
    void aPutThatKeepsItsLiveValueTokensDoesNotWarn() throws Exception {
        engine.saveText( "RestKeptToken", "The wiki holds {{wiki:articles}} articles." );
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "The wiki holds {{wiki:articles}} articles. More." );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final String json = sendSaved( "RestKeptToken", body, false, response );
        try {
            assertFalse( json.contains( "livevalues.lost" ), json );
        } finally {
            engine.deleteQuietly( "RestKeptToken" );
        }
    }

    @Test
    void aPatchStoredButFailingAfterTheSaveAnswers200WithAGenericWarning() throws Exception {
        installFailingPostSaveFilter();
        engine.saveText( "RestPostFailPatch", "---\ntype: article\n---\nBody." );
        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "category", "TRIGGER" );
        patchBody.add( "metadata", meta );
        patchBody.addProperty( "action", "merge" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final String json = sendSaved( "RestPostFailPatch", patchBody, true, response );
        try {
            Mockito.verify( response, Mockito.never() ).setStatus( Mockito.intThat( s -> s >= 400 ) );
            Mockito.verify( response, Mockito.never() ).sendError( Mockito.anyInt(), Mockito.anyString() );
            assertFalse( json.contains( "/srv/secret" ), json );
            final JsonObject obj = gson.fromJson( json, JsonObject.class );
            assertTrue( obj.get( "success" ).getAsBoolean(), json );
            assertEquals( Math.max( engine.getManager( PageManager.class ).getPage( "RestPostFailPatch" ).getVersion(), 1 ),
                    obj.get( "version" ).getAsInt(), json );
            final JsonArray warnings = obj.getAsJsonArray( "warnings" );
            assertEquals( 1, warnings.size(), json );
            assertEquals( PageApiLimits.POST_SAVE_FAILED_MESSAGE,
                    warnings.get( 0 ).getAsJsonObject().get( "message" ).getAsString() );
        } finally {
            engine.deleteQuietly( "RestPostFailPatch" );
        }
    }

    private static final java.util.concurrent.atomic.AtomicReference< java.util.function.Supplier< com.wikantik.api.exceptions.FilterException > >
            PATCH_VETO = new java.util.concurrent.atomic.AtomicReference<>();
    private static boolean patchVetoInstalled;

    private static synchronized void installPatchVeto() {
        if( patchVetoInstalled ) {
            return;
        }
        engine.getManager( com.wikantik.filters.FilterManager.class ).addPageFilter( new com.wikantik.api.filters.PageFilter() {
            @Override
            public String preSave( final com.wikantik.api.core.Context context, final String content )
                    throws com.wikantik.api.exceptions.FilterException {
                final var veto = PATCH_VETO.get();
                if( veto != null && content.contains( "PATCHVETO" ) ) {
                    throw veto.get();
                }
                return content;
            }
        }, 0 );
        patchVetoInstalled = true;
    }

    private JsonObject patchWithVeto( final com.wikantik.api.exceptions.FilterException veto, final HttpServletResponse response )
            throws Exception {
        installPatchVeto();
        engine.saveText( "RestPatchVetoPage", "---\ntype: article\n---\nBody." );
        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "category", "PATCHVETO" );
        patchBody.add( "metadata", meta );
        try {
            PATCH_VETO.set( () -> veto );
            return gson.fromJson( sendSaved( "RestPatchVetoPage", patchBody, true, response ), JsonObject.class );
        } finally {
            PATCH_VETO.set( null );
            engine.deleteQuietly( "RestPatchVetoPage" );
        }
    }

    @Test
    void aPatchTrippingFrontmatterValidationAnswers422WithTheReason() throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final JsonObject obj = patchWithVeto( new com.wikantik.api.exceptions.FrontmatterValidationException( java.util.List.of(
                com.wikantik.api.frontmatter.schema.FieldViolation.of( "type", com.wikantik.api.frontmatter.schema.Severity.ERROR,
                        "bad", "Bad type" ) ) ), response );
        Mockito.verify( response ).setStatus( 422 );
        assertEquals( "frontmatter_validation_failed", obj.get( "error" ).getAsString(), obj.toString() );
    }

    @Test
    void aPatchTrippingContentValidationAnswers422WithTheReason() throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final JsonObject obj = patchWithVeto( new com.wikantik.api.content.ContentValidationException( java.util.List.of(
                new com.wikantik.api.content.ContentViolation( "body", com.wikantik.api.frontmatter.schema.Severity.ERROR,
                        "bad", "Bad math", null ) ) ), response );
        Mockito.verify( response ).setStatus( 422 );
        assertEquals( "math_validation_failed", obj.get( "error" ).getAsString(), obj.toString() );
    }

    @Test
    void testPutPageEmptyContentReturns400() throws Exception {
        // Empty content used to NPE (saveText returns null → getVersion() NPE → 500).
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "" );

        final JsonObject obj = gson.fromJson( doPut( "RestEmptyPage", body ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPutPageNullContentReturns400() throws Exception {
        // JSON null content must not 500; it resolves to empty → 400.
        final JsonObject body = new JsonObject();
        body.add( "content", com.google.gson.JsonNull.INSTANCE );

        final JsonObject obj = gson.fromJson( doPut( "RestNullContentPage", body ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPutPageNonIntExpectedVersionIs400() throws Exception {
        // A non-numeric expectedVersion used to 500, then silently disabled the lock (P10); now it is a
        // 400 and nothing is written.
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "Body for the malformed-version test." );
        body.addProperty( "expectedVersion", "not-a-number" );

        final JsonObject obj = gson.fromJson( doPut( "RestBadVersionPage", body ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDeletePage() throws Exception {
        engine.saveText( "RestDeletePage", "Page to delete." );

        // Delete requires admin permission — authenticate the request's session as admin
        final String json = doDeleteAsAdmin( "RestDeletePage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Delete should succeed for admin, but got: " + json );
        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "RestDeletePage", obj.get( "name" ).getAsString() );

        // Verify page was deleted
        final PageManager pm = engine.getManager( PageManager.class );
        assertNull( pm.getPage( "RestDeletePage" ) );
    }

    @Test
    void testCorsHeadersEchoAllowedOrigin() throws Exception {
        engine.saveText( "RestTestPage", "CORS test." );
        engine.getWikiProperties().setProperty( "wikantik.cors.allowedOrigins",
                "https://wiki.example.com" );

        final HttpServletRequest request = createRequest( "RestTestPage" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "https://wiki.example.com" ).when( request ).getHeader( "Origin" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        RestTestSupport.service( servlet, request, response );

        Mockito.verify( response ).setHeader( "Access-Control-Allow-Origin", "https://wiki.example.com" );
        Mockito.verify( response ).setHeader( "Vary", "Origin" );
        Mockito.verify( response ).setHeader( "Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS" );
        Mockito.verify( response ).setHeader( "Access-Control-Allow-Headers", "Content-Type, Authorization" );
    }

    @Test
    void testCorsHeadersOmittedForDisallowedOrigin() throws Exception {
        engine.saveText( "RestTestPage", "CORS test." );
        engine.getWikiProperties().setProperty( "wikantik.cors.allowedOrigins",
                "https://wiki.example.com" );

        final HttpServletRequest request = createRequest( "RestTestPage" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "https://evil.example.com" ).when( request ).getHeader( "Origin" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        RestTestSupport.service( servlet, request, response );

        Mockito.verify( response, Mockito.never() )
                .setHeader( Mockito.eq( "Access-Control-Allow-Origin" ), Mockito.anyString() );
    }

    @Test
    void testOptionsPreflightReturnsCors() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.cors.allowedOrigins",
                "https://wiki.example.com" );

        final HttpServletRequest request = createRequest( "AnyPage" );
        Mockito.doReturn( "OPTIONS" ).when( request ).getMethod();
        Mockito.doReturn( "https://wiki.example.com" ).when( request ).getHeader( "Origin" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();

        RestTestSupport.service( servlet, request, response );

        Mockito.verify( response ).setHeader( "Access-Control-Allow-Origin", "https://wiki.example.com" );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_OK );
    }

    // ----- Feature 1: Rendered HTML option -----

    @Test
    void testGetPageWithRenderOption() throws Exception {
        engine.saveText( "RestRenderPage", "Hello **bold** world." );

        final String json = doGetWithParams( "RestRenderPage", Map.of( "render", "true" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestRenderPage", obj.get( "name" ).getAsString() );
        assertTrue( obj.has( "contentHtml" ), "Response should include contentHtml when render=true" );
        assertNotNull( obj.get( "contentHtml" ), "contentHtml should not be null" );
        final String html = obj.get( "contentHtml" ).getAsString();
        assertTrue( html.contains( "<" ), "contentHtml should contain HTML tags" );
    }

    /**
     * Exercises the full markdown→HTML conversion through PageResource — the same path
     * that AnonymousViewIT hits in the browser, but at the API level. Verifies that
     * markdown link syntax is actually converted to anchor tags rather than passing
     * through verbatim.
     *
     * <p>Catches WikiContext-construction regressions that swallow exceptions during
     * {@code renderingManager.textToHTML(...)} and leave {@code contentHtml} null —
     * the wire-level IT detects this only via a missing {@code .article-prose}
     * link, but by then the build has spent 6+ minutes.</p>
     */
    @Test
    void testGetPageWithRenderActuallyConvertsMarkdownToHtml() throws Exception {
        engine.saveText( "RestRenderPage",
                "## Heading\n\nYou have successfully installed [Wikantik](About).\n" );

        final String json = doGetWithParams( "RestRenderPage", Map.of( "render", "true" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "contentHtml" ), "render=true must produce contentHtml" );
        assertFalse( obj.get( "contentHtml" ).isJsonNull(),
                "contentHtml must not be null — null indicates the renderer threw and the exception was swallowed" );
        final String html = obj.get( "contentHtml" ).getAsString();

        // Markdown link syntax must NOT survive in the rendered output.
        assertFalse( html.contains( "[Wikantik](About)" ),
                "Markdown link syntax must be converted to <a> tags, not passed through verbatim. "
                + "Got HTML: " + html );

        // The link text 'Wikantik' must appear inside an anchor element.
        assertTrue( html.matches( "(?s).*<a[^>]*>\\s*Wikantik\\s*</a>.*" ),
                "Rendered HTML must contain an <a> tag with text 'Wikantik'. Got: " + html );

        // Heading must be rendered as an <h1> or <h2> tag, not literal '## Heading'.
        assertFalse( html.contains( "## Heading" ),
                "Markdown heading syntax must be converted to <hN> tags. Got: " + html );
        assertTrue( html.matches( "(?s).*<h[1-6][^>]*>\\s*Heading\\s*</h[1-6]>.*" ),
                "Rendered HTML must contain an <h1>-<h6> tag with text 'Heading'. Got: " + html );
    }

    @Test
    void testGetPageWithoutRenderOption() throws Exception {
        engine.saveText( "RestRenderPage", "No render test." );

        final String json = doGet( "RestRenderPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestRenderPage", obj.get( "name" ).getAsString() );
        assertFalse( obj.has( "contentHtml" ), "Response should NOT include contentHtml when render is absent" );
    }

    @Test
    void testGetPageWithPluginRendering() throws Exception {
        // Counter plugin increments and returns a number; it must produce non-empty, non-error output
        engine.saveText( "RestPluginPage", "[{Counter}]" );

        final String json = doGetWithParams( "RestPluginPage", Map.of( "render", "true" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "contentHtml" ), "render=true must include contentHtml" );
        final String html = obj.get( "contentHtml" ).getAsString();
        assertNotNull( html );
        // Plugin output must not be literal Markdown syntax
        assertFalse( html.contains( "[{Counter}]" ), "Plugin syntax must not appear in rendered output" );
        // Plugin output must not be an empty string (plugin must have fired)
        assertFalse( html.isBlank(), "Plugin must produce output" );
    }

    @Test
    void testGetPagePluginLinksUseReactPaths() throws Exception {
        // IndexPlugin generates PAGE_VIEW links for every page in the engine via context.getURL()
        engine.saveText( "RestPluginLinkPage", "[{IndexPlugin}]" );

        final String json = doGetWithParams( "RestPluginLinkPage", Map.of( "render", "true" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "contentHtml" ), "render=true must include contentHtml" );
        final String html = obj.get( "contentHtml" ).getAsString();
        assertFalse( html.isBlank(), "Plugin must produce output" );

        // All page-view hrefs must use the /wiki/ path routed through the React SPA.
        final String contextPath = engine.getBaseURL();
        assertTrue( html.contains( "href=\"" + contextPath + "/wiki/" ),
                "Links must use " + contextPath + "/wiki/ base path, got: " + html );
    }

    @Test
    void testGetPageEditLinksUseReactPaths() throws Exception {
        // A link to a non-existent page is rendered as a "create page" edit link
        engine.saveText( "RestEditLinkPage", "[NonExistentPageXYZ](NonExistentPageXYZ)" );

        final String json = doGetWithParams( "RestEditLinkPage", Map.of( "render", "true" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "contentHtml" ), "render=true must include contentHtml" );
        final String html = obj.get( "contentHtml" ).getAsString();
        assertFalse( html.isBlank(), "Content must not be blank" );

        // Non-existent page links must route to the React editor, not the JSP ?do=Edit URL
        final String contextPath = engine.getBaseURL();
        assertTrue( html.contains( "href=\"" + contextPath + "/edit/" ),
                "Edit links must use /edit/ path, got: " + html );
        assertFalse( html.contains( "?do=Edit" ),
                "Edit links must not use JSP ?do=Edit pattern, got: " + html );
    }

    // ----- Feature 2: Version-specific retrieval -----

    @Test
    void testGetPageSpecificVersion() throws Exception {
        engine.saveText( "RestVersionPage", "Version content here." );

        // FileSystemProvider only has version 1; requesting version=1 should return it
        final String json = doGetWithParams( "RestVersionPage", Map.of( "version", "1" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestVersionPage", obj.get( "name" ).getAsString() );
        assertTrue( obj.get( "content" ).getAsString().contains( "Version content here." ),
                "Should return content from the requested version" );
        assertEquals( 1, obj.get( "version" ).getAsInt(), "Version should be 1" );
        assertTrue( obj.get( "exists" ).getAsBoolean() );
    }

    // ----- Feature 3: Metadata-only PATCH -----

    @Test
    void testPatchMergeMetadata() throws Exception {
        engine.saveText( "RestPatchMergePage",
                "---\ntype: article\ntags: [existing]\n---\nBody." );

        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "category", "new-category" );
        patchBody.add( "metadata", meta );
        patchBody.addProperty( "action", "merge" );

        final String json = doPatch( "RestPatchMergePage", patchBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        final JsonObject resultMeta = obj.getAsJsonObject( "metadata" );
        assertEquals( "article", resultMeta.get( "type" ).getAsString(),
                "Original type should be preserved on merge" );
        assertEquals( "new-category", resultMeta.get( "category" ).getAsString(),
                "New category should be added" );
    }

    @Test
    void testPatchReplaceMetadata() throws Exception {
        engine.saveText( "RestPatchReplacePage",
                "---\ntype: article\ntags: [existing]\n---\nBody." );

        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "category", "replaced" );
        patchBody.add( "metadata", meta );
        patchBody.addProperty( "action", "replace" );

        final String json = doPatch( "RestPatchReplacePage", patchBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        final JsonObject resultMeta = obj.getAsJsonObject( "metadata" );
        assertFalse( resultMeta.has( "type" ), "Original type should be gone after replace" );
        assertFalse( resultMeta.has( "tags" ), "Original tags should be gone after replace" );
        assertEquals( "replaced", resultMeta.get( "category" ).getAsString() );
    }

    @Test
    void testPatchNonexistentPage() throws Exception {
        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "type", "article" );
        patchBody.add( "metadata", meta );

        final HttpServletRequest request = createRequest( "NonExistentPatchPage99" );
        Mockito.doReturn( new BufferedReader( new StringReader( patchBody.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPatch( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    // ----- Feature 4: PUT with metadata -----

    @Test
    void testPutPageWithMetadata() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "Page with metadata content" );
        body.addProperty( "changeNote", "Created with metadata" );
        final JsonObject meta = new JsonObject();
        meta.addProperty( "type", "article" );
        meta.addProperty( "category", "testing" );
        body.add( "metadata", meta );

        final String json = doPut( "RestPutPage", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "RestPutPage", obj.get( "name" ).getAsString() );
        assertTrue( obj.get( "version" ).getAsInt() >= 1 );

        // Verify the saved page contains the metadata
        final String readJson = doGet( "RestPutPage" );
        final JsonObject readObj = gson.fromJson( readJson, JsonObject.class );
        assertTrue( readObj.has( "metadata" ) );
        final JsonObject savedMeta = readObj.getAsJsonObject( "metadata" );
        assertEquals( "article", savedMeta.get( "type" ).getAsString(),
                "Saved metadata should contain type field" );
        assertEquals( "testing", savedMeta.get( "category" ).getAsString(),
                "Saved metadata should contain category field" );
    }

    @Test
    void testPutPageWithAuthor() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "Authored page content" );
        body.addProperty( "author", "TestAuthor" );

        final String json = doPut( "RestPutPage", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "RestPutPage", obj.get( "name" ).getAsString() );
    }

    /** Logs the shared mock session in as the given account, re-logging whoever was on it (TestEngine#adminSession is one-shot). */
    private void loginAs( final String login, final String password ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final Session session = SessionMonitor.getInstance( engine ).find( request.getSession() );
        engine.getManager( AuthenticationManager.class ).login( session, request, login, password );
    }

    /**
     * Security: when an authenticated session is active, the body {@code author} field must be ignored in favour of the
     * session — and what is recorded is the session's LOGIN ("admin"), not its full name ("Administrator").
     */
    @Test
    void testPutPage_authenticatedSession_bodyAuthorIgnored() throws Exception {
        engine.saveTextAsJanne( "RestPutPage", "first version" );      // the previous version's author is "janne"
        loginAs( Users.ADMIN, Users.ADMIN_PASS );

        final JsonObject body = new JsonObject();
        body.addProperty( "content", "Spoofed author page content" );
        body.addProperty( "author", "evil" );  // caller attempts to spoof author

        final JsonObject obj = gson.fromJson( doPut( "RestPutPage", body ), JsonObject.class );
        assertTrue( obj.get( "success" ).getAsBoolean(), "PUT should succeed: " + obj );

        assertEquals( Users.ADMIN, engine.getManager( PageManager.class ).getPage( "RestPutPage" ).getAuthor(),
                "the stored author is the login, never the caller-supplied 'evil' nor the full name" );
    }

    @Test
    void testPatchPage_authenticatedSession_recordsTheLogin() throws Exception {
        engine.saveTextAsJanne( "RestPatchMergePage", "---\ntype: article\n---\nBody." );
        loginAs( Users.ADMIN, Users.ADMIN_PASS );

        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "category", "authorship" );
        patchBody.add( "metadata", meta );
        patchBody.addProperty( "action", "merge" );

        final JsonObject obj = gson.fromJson( doPatch( "RestPatchMergePage", patchBody ), JsonObject.class );
        assertTrue( obj.get( "success" ).getAsBoolean(), "PATCH should succeed: " + obj );

        assertEquals( Users.ADMIN, engine.getManager( PageManager.class ).getPage( "RestPatchMergePage" ).getAuthor() );
    }

    @Test
    void systemPageReportsDeleteAndRenameUnavailableEvenToAnAdmin() throws Exception {
        engine.saveText( "Main", "The front page." );
        engine.saveText( "RestPermPlain", "Plain." );

        final JsonObject system = gson.fromJson( doGet( "Main" ), JsonObject.class ).getAsJsonObject( "permissions" );
        assertTrue( system.get( "edit" ).getAsBoolean(), system.toString() );
        assertFalse( system.get( "delete" ).getAsBoolean(), system.toString() );
        assertFalse( system.get( "rename" ).getAsBoolean(), system.toString() );

        final JsonObject plain = gson.fromJson( doGet( "RestPermPlain" ), JsonObject.class ).getAsJsonObject( "permissions" );
        assertTrue( plain.get( "delete" ).getAsBoolean(), plain.toString() );
        assertTrue( plain.get( "rename" ).getAsBoolean(), plain.toString() );
    }

    @Test
    void testGetPageWithPermissions() throws Exception {
        engine.saveText( "RestTestPage", "Permissions test page." );

        final String json = doGet( "RestTestPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "permissions" ), "Response should contain permissions" );
        final JsonObject perms = obj.getAsJsonObject( "permissions" );
        // The anonymous user should have at least view permission per the test security policy
        assertTrue( perms.has( "edit" ), "Permissions should contain 'edit'" );
        assertTrue( perms.has( "comment" ), "Permissions should contain 'comment'" );
        assertTrue( perms.has( "upload" ), "Permissions should contain 'upload'" );
        assertTrue( perms.has( "rename" ), "Permissions should contain 'rename'" );
        assertTrue( perms.has( "delete" ), "Permissions should contain 'delete'" );
    }

    @Test
    void testPatchMissingMetadata() throws Exception {
        engine.saveText( "RestPatchMergePage", "---\ntype: article\n---\nBody." );

        final JsonObject patchBody = new JsonObject();
        // No "metadata" field
        patchBody.addProperty( "action", "merge" );

        final String json = doPatch( "RestPatchMergePage", patchBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "metadata" ),
                "Error should mention missing metadata field" );
    }

    @Test
    void testPutPageMissingNameReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( null ).when( request ).getPathInfo();
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "No page name" );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPutPageInvalidJsonReturns400() throws Exception {
        final HttpServletRequest request = createRequest( "RestPutPage" );
        Mockito.doReturn( new BufferedReader( new StringReader( "not valid json" ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPatchInvalidJsonReturns400() throws Exception {
        engine.saveText( "RestPatchMergePage", "---\ntype: article\n---\nBody." );

        final HttpServletRequest request = createRequest( "RestPatchMergePage" );
        Mockito.doReturn( new BufferedReader( new StringReader( "bad json" ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPatch( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPatchMissingNameReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( null ).when( request ).getPathInfo();
        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "type", "article" );
        patchBody.add( "metadata", meta );
        Mockito.doReturn( new BufferedReader( new StringReader( patchBody.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPatch( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPutPageWithExpectedVersion() throws Exception {
        // Create a page first
        engine.saveText( "RestPutPage", "Initial content" );

        // Update with expectedVersion matching the current version
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "Updated content with version check" );
        body.addProperty( "expectedVersion", 1 );
        body.addProperty( "changeNote", "Version-checked update" );

        final String json = doPut( "RestPutPage", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean(),
                "PUT with matching expectedVersion should succeed" );
        assertEquals( "RestPutPage", obj.get( "name" ).getAsString() );
    }

    @Test
    void testPutPageWithVersionConflict() throws Exception {
        // Create a page
        engine.saveText( "RestPutPage", "Original content" );

        // Try to update with a wrong expected version (999 != actual version)
        final JsonObject body = new JsonObject();
        body.addProperty( "content", "Conflicting update" );
        body.addProperty( "expectedVersion", 999 );

        final String json = doPut( "RestPutPage", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( 409, obj.get( "status" ).getAsInt(), "Version mismatch should return 409 Conflict: " + json );
        assertEquals( "Original content", engine.getManager( com.wikantik.api.managers.PageManager.class )
                .getPureText( "RestPutPage", -1 ).trim(), "a refused save must leave the page untouched" );
    }

    @Test
    void testDeletePageMissingNameReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" );
        Mockito.doReturn( null ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testGetPageInvalidVersionReturns400() throws Exception {
        engine.saveText( "RestVersionPage", "Content." );

        final String json = doGetWithParams( "RestVersionPage", Map.of( "version", "abc" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "Invalid version" ) );
    }

    @Test
    void testGetPageVersionNotFoundReturns404() throws Exception {
        engine.saveText( "RestVersionPage", "Content." );

        final String json = doGetWithParams( "RestVersionPage", Map.of( "version", "999" ) );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testServiceRoutesNonPatchToSuper() throws Exception {
        // Calling service() with a GET method should route through super.service()
        engine.saveText( "RestTestPage", "Service test content." );

        final HttpServletRequest request = createRequest( "RestTestPage" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        RestTestSupport.service( servlet, request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( "RestTestPage", obj.get( "name" ).getAsString(),
                "service() with GET should route to doGet via super.service()" );
    }

    @Test
    void testServiceRoutesToPatch() throws Exception {
        engine.saveText( "RestPatchMergePage", "---\ntype: article\n---\nBody." );

        final HttpServletRequest request = createRequest( "RestPatchMergePage" );
        Mockito.doReturn( "PATCH" ).when( request ).getMethod();
        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( "newField", "value" );
        patchBody.add( "metadata", meta );
        Mockito.doReturn( new BufferedReader( new StringReader( patchBody.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        RestTestSupport.service( servlet, request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "success" ).getAsBoolean(),
                "service() should route PATCH to doPatch" );
    }

    // ----- Feature: similar pages (chunk-embedding centroids, no Knowledge Graph) -----

    @Test
    void similarSuggestsOnlyExistingPagesTheCallerMayView() throws Exception {
        engine.saveText( "RestSimSource", "Source page." );
        engine.saveText( "RestSimViewable", "A page anyone can read." );
        engine.saveText( "RestSimRestricted", "[{ALLOW view Admin}]\nAdmins only." );
        // Ranked best-first by the similarity source; the endpoint's filter decides what survives.
        final List< String > ranked = List.of( "RestSimRestricted", "RestSimGhostNeverSaved", "RestSimViewable" );
        final PageEmbeddingSimilarity sim = Mockito.mock( PageEmbeddingSimilarity.class );
        Mockito.when( sim.similarTo( Mockito.eq( "RestSimSource" ), Mockito.anyInt(), Mockito.any() ) )
            .thenAnswer( inv -> {
                final Predicate< String > accept = inv.getArgument( 2 );
                final List< ScoredPage > out = new ArrayList<>();
                for ( final String name : ranked ) if ( accept.test( name ) ) out.add( new ScoredPage( name, 0.9 ) );
                return out;
            } );

        final JsonObject obj = gson.fromJson(
            doGetAnonymouslyWith( servletWithPageSimilarity( sim ), "RestSimSource/similar" ), JsonObject.class );

        final JsonArray similar = obj.getAsJsonArray( "similar" );
        assertEquals( 1, similar.size(), "restricted and non-existent pages must be dropped: " + obj );
        assertEquals( "RestSimViewable", similar.get( 0 ).getAsJsonObject().get( "name" ).getAsString() );
    }

    @Test
    void similarCapsTheRequestedLimit() throws Exception {
        engine.saveText( "RestSimSource", "Source page." );
        final PageEmbeddingSimilarity sim = Mockito.mock( PageEmbeddingSimilarity.class );
        Mockito.when( sim.similarTo( Mockito.anyString(), Mockito.anyInt(), Mockito.any() ) ).thenReturn( List.of() );
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/RestSimSource/similar" );
        Mockito.doReturn( "/RestSimSource/similar" ).when( request ).getPathInfo();
        Mockito.doReturn( "500" ).when( request ).getParameter( "limit" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();

        servletWithPageSimilarity( sim ).doGet( request, response );

        Mockito.verify( sim ).similarTo( Mockito.eq( "RestSimSource" ), Mockito.eq( PageApiLimits.MAX_SIMILAR_LIMIT ), Mockito.any() );
    }

    @Test
    void similarIsEmptyWhenNoPageSimilarityIsWired() throws Exception {
        engine.saveText( "RestSimSource", "Source page." );

        final JsonObject obj = gson.fromJson(
            doGetAnonymouslyWith( servletWithPageSimilarity( null ), "RestSimSource/similar" ), JsonObject.class );

        assertEquals( 0, obj.getAsJsonArray( "similar" ).size() );
    }

    /** The shared servlet, but with the search subsystem's page similarity replaced by {@code sim}. */
    private static PageResource servletWithPageSimilarity( final PageEmbeddingSimilarity sim ) {
        final WikiSubsystems real = servlet.getSubsystems();
        final SearchSubsystem.Services s = real.search();
        final SearchSubsystem.Services search = new SearchSubsystem.Services(
            s.searchManager(), s.searchProvider(), s.luceneIndexer(), s.luceneSearcher(), s.luceneIndexLifecycle(),
            s.hybridSearch(), s.queryEmbedder(), s.chunkVectorIndex(), s.embeddingIndexService(), s.embeddingClient(),
            s.bootstrapEmbeddingIndexer(), s.asyncEmbeddingIndexListener(), s.frontmatterMetadataCache(), sim );
        final WikiSubsystems patched = new WikiSubsystems( real.core(), real.persistence(), real.auth(), real.page(),
            real.rendering(), search, real.knowledge(), real.pageGraph() );
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doReturn( patched ).when( spy ).getSubsystems();
        return spy;
    }

    private static String doGetAnonymouslyWith( final PageResource target, final String path ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/" + path );
        Mockito.doReturn( "/" + path ).when( request ).getPathInfo();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        target.doGet( request, response );
        return sw.toString();
    }

    // ----- Feature: link-preview card -----

    @Test
    void previewReturnsTitleTypeClusterSummaryAndExcerpt() throws Exception {
        engine.saveText( "RestPreviewPage", "---\ntitle: Preview Page\ntype: reference\ncluster: finance\n"
                + "summary: A short summary that is long enough to be a real summary of the page.\n---\n"
                + "# Preview Page\n\nFirst paragraph with [a link](Other).\n\n## Usage\n\nRun it.\n" );
        final JsonObject obj = gson.fromJson( doGet( "RestPreviewPage/preview" ), JsonObject.class );
        assertEquals( "RestPreviewPage", obj.get( "name" ).getAsString() );
        assertEquals( "Preview Page", obj.get( "title" ).getAsString() );
        assertEquals( "reference", obj.get( "type" ).getAsString() );
        assertEquals( "finance", obj.get( "cluster" ).getAsString() );
        assertTrue( obj.get( "summary" ).getAsString().startsWith( "A short summary" ) );
        assertEquals( "First paragraph with a link. Run it.", obj.get( "excerpt" ).getAsString() );
    }

    @Test
    void previewSectionParamExcerptsThatSection() throws Exception {
        engine.saveText( "RestPreviewPage", "# T\n\nIntro.\n\n## Usage\n\nRun it.\n" );
        final JsonObject obj = gson.fromJson(
                doGetWithParams( "RestPreviewPage/preview", Map.of( "section", "usage" ) ), JsonObject.class );
        assertEquals( "Run it.", obj.get( "excerpt" ).getAsString() );
    }

    @Test
    void previewTitleFallsBackToTheDeCamelCasedName() throws Exception {
        engine.saveText( "RestPreviewBare", "Just text." );
        final JsonObject obj = gson.fromJson( doGet( "RestPreviewBare/preview" ), JsonObject.class );
        assertEquals( "Rest Preview Bare", obj.get( "title" ).getAsString() );
        assertFalse( obj.has( "summary" ) );
    }

    @Test
    void previewIsRevalidatedOnEveryUseNeverServedFromTheHttpCache() throws Exception {
        // Previews depend on the viewer's identity and change on save; "private" alone is per-browser, not
        // per-user, so a max-age would hand a restricted page's preview to the next anonymous hover.
        engine.saveText( "RestPreviewPage", "Body." );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        servlet.doGet( createRequest( "RestPreviewPage/preview" ), response );
        Mockito.verify( response ).setHeader( "Cache-Control", "private, no-cache" );
    }

    @Test
    void previewOfAMissingPageAndOfAnUnviewablePageAreIndistinguishable() throws Exception {
        engine.saveText( "RestPreviewPage", "Secret." );
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doReturn( false ).when( spy ).hasPagePermission( Mockito.any(), Mockito.eq( "RestPreviewPage" ),
                Mockito.eq( "view" ) );

        final HttpServletResponse hidden = HttpMockFactory.createHttpResponse();
        final StringWriter hiddenBody = new StringWriter();
        Mockito.doReturn( new PrintWriter( hiddenBody ) ).when( hidden ).getWriter();
        spy.doGet( createRequest( "RestPreviewPage/preview" ), hidden );

        final HttpServletResponse missing = HttpMockFactory.createHttpResponse();
        final StringWriter missingBody = new StringWriter();
        Mockito.doReturn( new PrintWriter( missingBody ) ).when( missing ).getWriter();
        servlet.doGet( createRequest( "RestPreviewNoSuchPage/preview" ), missing );

        Mockito.verify( hidden ).setStatus( 404 );
        Mockito.verify( missing ).setStatus( 404 );
        assertEquals( missingBody.toString(), hiddenBody.toString() );
        assertFalse( hiddenBody.toString().contains( "Secret" ) );
    }

    // ----- Feature: transcluded embed -----

    @Test
    void embedReturnsRenderedBodyAndFlags() throws Exception {
        engine.saveText( "RestEmbedPage", "---\ntitle: X\n---\nHello **there**.\n\n## Usage\n\nRun it.\n" );
        final JsonObject all = gson.fromJson( doGet( "RestEmbedPage/embed" ), JsonObject.class );
        assertTrue( all.get( "html" ).getAsString().contains( "<strong>there</strong>" ) );
        assertFalse( all.get( "missing" ).getAsBoolean() );
        assertFalse( all.get( "restricted" ).getAsBoolean() );
        assertFalse( all.get( "truncated" ).getAsBoolean() );
        final JsonObject sec = gson.fromJson( doGetWithParams( "RestEmbedPage/embed", Map.of( "section", "Usage" ) ),
                JsonObject.class );
        assertTrue( sec.get( "html" ).getAsString().contains( "Run it." ) );
        assertFalse( sec.get( "html" ).getAsString().contains( "there" ) );
    }

    @Test
    void embedOfAMissingPageIsMissingNot404() throws Exception {
        final JsonObject obj = gson.fromJson( doGet( "RestNoSuchEmbed/embed" ), JsonObject.class );
        assertTrue( obj.get( "missing" ).getAsBoolean() );
    }

    @Test
    void embedWithoutViewPermissionIs403() throws Exception {
        engine.saveText( "RestEmbedSecret", "Secret." );
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doAnswer( inv -> {
            ( (HttpServletResponse) inv.getArgument( 1 ) ).setStatus( 403 );
            return false;
        } ).when( spy ).checkPagePermission( Mockito.any(), Mockito.any(), Mockito.eq( "RestEmbedSecret" ),
                Mockito.eq( "view" ) );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        spy.doGet( createRequest( "RestEmbedSecret/embed" ), response );
        Mockito.verify( response ).setStatus( 403 );
    }

    @Test
    void embedIsNeverServedFromTheHttpCache() throws Exception {
        engine.saveText( "RestEmbedPage", "Body." );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        servlet.doGet( createRequest( "RestEmbedPage/embed" ), response );
        Mockito.verify( response ).setHeader( "Cache-Control", "private, no-cache" );
    }

    @Test
    void embedBodyRunsPostTranslateFilters() throws Exception {
        // the server-side embed inherits the host page's post-translate filters (e.g. cite:// rewriting);
        // the preview endpoint must apply them too or previewed bodies keep unrewritten hrefs
        engine.getManager( com.wikantik.filters.FilterManager.class ).addPageFilter( new com.wikantik.api.filters.PageFilter() {
            @Override
            public String postTranslate( final com.wikantik.api.core.Context context, final String html ) {
                return html.replace( "embed-filter-marker", "embed-filter-applied" );
            }
        }, 0 );
        engine.saveText( "RestEmbedFiltered", "Body embed-filter-marker.\n" );
        final JsonObject obj = gson.fromJson( doGet( "RestEmbedFiltered/embed" ), JsonObject.class );
        assertTrue( obj.get( "html" ).getAsString().contains( "embed-filter-applied" ), obj.toString() );
    }

    @Test
    void embedEndpointResolvesServerFences() throws Exception {
        // the embed preview leaves the rendering manager outside textToHTML: it must splice drawings in itself
        engine.saveText( "RestEmbedDiagram", "Before.\n\n```plantuml\nA -> B : hi\n```\n" );
        final JsonObject obj = gson.fromJson( doGet( "RestEmbedDiagram/embed" ), JsonObject.class );
        final String html = obj.get( "html" ).getAsString();
        assertTrue( html.contains( "data-fence-state=\"drawn\"" ), html );
        assertTrue( html.contains( "<svg" ), html );
        assertFalse( html.contains( "data-fence-drawing" ), html );
    }

    // ----- Display names instead of logins -----

    @Test
    void testGetPage_authorStoredAsLoginIsReturnedAsDisplayName() throws Exception {
        AuthoredPages.save( engine, "RestAuthorLoginPage", "Body.", "janne" );

        final JsonObject obj = gson.fromJson( doGet( "RestAuthorLoginPage" ), JsonObject.class );

        assertEquals( "Janne Jalkanen", obj.get( "author" ).getAsString() );
    }

    @Test
    void testGetPage_legacyAuthorStringPassesThroughUnchanged() throws Exception {
        AuthoredPages.save( engine, "RestAuthorLegacyPage", "Body.", "Legacy Person" );

        final JsonObject obj = gson.fromJson( doGet( "RestAuthorLegacyPage" ), JsonObject.class );

        assertEquals( "Legacy Person", obj.get( "author" ).getAsString() );
    }

    @Test
    void testGetPage_emailShapedAuthorOfNoAccountIsMasked() throws Exception {
        AuthoredPages.save( engine, "RestAuthorEmailPage", "Body.", "gone.user@example.test" );

        final String json = doGet( "RestAuthorEmailPage" );

        assertEquals( "unknown contributor",
                gson.fromJson( json, JsonObject.class ).get( "author" ).getAsString() );
        assertFalse( json.contains( "gone.user@example.test" ), "an email-shaped author must never be served" );
    }

    /** Public to read, editable by Admin only; the frontmatter names the seeded account {@code janne} three times. */
    private static final String LOGIN_FRONTMATTER_PAGE =
            "---\nauthor: janne\nverified_by: janne\nreviewer: janne\n---\n[{ALLOW view All}]\n[{ALLOW edit Admin}]\nBody.";

    @Test
    void testGetPage_viewerWithoutEditSeesFrontmatterAuthorAndVerifiedByAsDisplayNamesOnlyWhenTheyAreLogins() throws Exception {
        engine.saveText( "RestAuthorFrontmatterPage", LOGIN_FRONTMATTER_PAGE );

        final JsonObject page = gson.fromJson( doGetAnonymously( "RestAuthorFrontmatterPage" ), JsonObject.class );
        final JsonObject meta = page.getAsJsonObject( "metadata" );

        assertFalse( page.getAsJsonObject( "permissions" ).get( "edit" ).getAsBoolean(), "PRECONDITION: the viewer cannot edit" );
        assertEquals( "Janne Jalkanen", meta.get( "author" ).getAsString() );
        assertEquals( "Janne Jalkanen", meta.get( "verified_by" ).getAsString() );
        assertEquals( "janne", meta.get( "reviewer" ).getAsString(), "only author and verified_by name a principal" );
    }

    @Test
    void testGetPage_editorGetsFrontmatterExactlyAsStoredSoASaveCannotRewriteALoginToAName() throws Exception {
        engine.saveText( "RestAuthorFrontmatterPage", LOGIN_FRONTMATTER_PAGE );

        final JsonObject page = gson.fromJson( doGet( "RestAuthorFrontmatterPage" ), JsonObject.class );
        final JsonObject meta = page.getAsJsonObject( "metadata" );

        assertTrue( page.getAsJsonObject( "permissions" ).get( "edit" ).getAsBoolean(), "PRECONDITION: the caller can edit" );
        assertEquals( "janne", meta.get( "author" ).getAsString() );
        assertEquals( "janne", meta.get( "verified_by" ).getAsString() );
        assertEquals( "janne", meta.get( "reviewer" ).getAsString() );
        assertEquals( "Administrator", page.get( "author" ).getAsString(), "the top-level author stays resolved for everyone" );
    }

    @Test
    void testGetPage_frontmatterFreeTextAuthorIsShownAsWritten() throws Exception {
        engine.saveText( "RestAuthorFrontmatterPage",
                "---\nauthor: claude-code-researcher\n---\n[{ALLOW view All}]\n[{ALLOW edit Admin}]\nBody." );

        final JsonObject meta = gson.fromJson( doGetAnonymously( "RestAuthorFrontmatterPage" ), JsonObject.class )
                .getAsJsonObject( "metadata" );

        assertEquals( "claude-code-researcher", meta.get( "author" ).getAsString() );
    }

    @Test
    void testPatchPage_responseAuthorIsADisplayName() throws Exception {
        engine.adminSession();   // authenticates the shared mock session as login "admin" (display name "Administrator")
        engine.saveText( "RestAuthorPatchPage", "---\ntype: article\n---\nBody." );

        final JsonObject obj = gson.fromJson( doPatch( "RestAuthorPatchPage", mergeBody( "category", "new-category" ) ),
                JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "Administrator", obj.get( "author" ).getAsString() );
    }

    @Test
    void testPatchPage_editorsResponseCarriesFrontmatterExactlyAsStored() throws Exception {
        engine.adminSession();
        engine.saveText( "RestAuthorPatchPage", "---\nauthor: janne\nverified_by: janne\n---\nBody." );

        final JsonObject obj = gson.fromJson( doPatch( "RestAuthorPatchPage", mergeBody( "category", "new-category" ) ),
                JsonObject.class );

        assertTrue( obj.get( "success" ).getAsBoolean() );
        final JsonObject meta = obj.getAsJsonObject( "metadata" );
        assertEquals( "janne", meta.get( "author" ).getAsString() );
        assertEquals( "janne", meta.get( "verified_by" ).getAsString() );
        assertEquals( "Administrator", obj.get( "author" ).getAsString(), "the top-level author stays resolved" );
    }

    @Test
    void testPatchPage_viewerWithoutEditIsRefusedSoItNeverReceivesSubstitutedFrontmatter() throws Exception {
        engine.saveText( "RestAuthorPatchPage", LOGIN_FRONTMATTER_PAGE );

        final String json = doPatchAnonymously( "RestAuthorPatchPage", mergeBody( "category", "new-category" ) );

        assertEquals( 403, gson.fromJson( json, JsonObject.class ).get( "status" ).getAsInt(), json );
        assertFalse( json.contains( "metadata" ), "a refused PATCH carries no frontmatter: " + json );
    }

    private static JsonObject mergeBody( final String key, final String value ) {
        final JsonObject patchBody = new JsonObject();
        final JsonObject meta = new JsonObject();
        meta.addProperty( key, value );
        patchBody.add( "metadata", meta );
        patchBody.addProperty( "action", "merge" );
        return patchBody;
    }

    // ----- Helper methods -----

    private String doGet( final String pageName ) throws Exception {
        final HttpServletRequest request = createRequest( pageName );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    /** A GET from a fresh guest session: it can view the fixture pages but holds no edit permission on them. */
    private String doGetAnonymously( final String pageName ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/" + pageName );
        Mockito.doReturn( "/" + pageName ).when( request ).getPathInfo();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    private String doPatchAnonymously( final String pageName, final JsonObject body ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/" + pageName );
        Mockito.doReturn( "/" + pageName ).when( request ).getPathInfo();
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPatch( request, response );
        return sw.toString();
    }

    private String doGetWithParams( final String pageName, final Map< String, String > params ) throws Exception {
        final HttpServletRequest request = createRequest( pageName );
        for ( final Map.Entry< String, String > entry : params.entrySet() ) {
            Mockito.doReturn( entry.getValue() ).when( request ).getParameter( entry.getKey() );
        }
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    private String doPut( final String pageName, final JsonObject body ) throws Exception {
        final HttpServletRequest request = createRequest( pageName );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );
        return sw.toString();
    }

    private String doPatch( final String pageName, final JsonObject body ) throws Exception {
        final HttpServletRequest request = createRequest( pageName );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPatch( request, response );
        return sw.toString();
    }

    private String doDelete( final String pageName ) throws Exception {
        final HttpServletRequest request = createRequest( pageName );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );
        return sw.toString();
    }

    /**
     * Performs a page delete via PageManager directly. JAAS authentication is not
     * available in the {@code wikantik-rest} test context (the user database XML
     * file path resolves relative to {@code wikantik-main}), so we cannot create
     * an admin-authenticated session to call the REST servlet's doDelete().
     * <p>
     * Authorization enforcement for DELETE is tested separately in
     * {@link RestAuthorizationSecurityTest#testAnonymousDeletePageReturnsForbidden()}.
     */
    private String doDeleteAsAdmin( final String pageName ) throws Exception {
        engine.getManager( PageManager.class ).deletePage( pageName );

        final java.util.LinkedHashMap< String, Object > result = new java.util.LinkedHashMap<>();
        result.put( "success", true );
        result.put( "name", pageName );
        return gson.toJson( result );
    }

    /**
     * Performs a POST request using a spy servlet that bypasses authorization.
     * JAAS authentication is not available in the {@code wikantik-rest} test context
     * (the user database XML file path resolves relative to {@code wikantik-main}),
     * so we spy on the servlet and stub {@code checkPagePermission} to always allow.
     * Authorization enforcement is tested separately in
     * {@link RestAuthorizationSecurityTest}.
     */
    private String doPostAsAuthenticated( final String pathInfo, final JsonObject body ) throws Exception {
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/" + pathInfo );
        Mockito.doReturn( "/" + pathInfo ).when( request ).getPathInfo();
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doPost( request, response );
        return sw.toString();
    }

    private HttpServletRequest createRequest( final String pageName ) {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/" + pageName );
        Mockito.doReturn( "/" + pageName ).when( request ).getPathInfo();
        return request;
    }

    // ----- Feature: Page Rename -----

    /**
     * Rename with missing newName field must return 400.
     * <p>
     * The rename endpoint requires "rename" permission which anonymous users lack,
     * so we mock the authorization manager to allow it and test the validation logic.
     */
    @Test
    void testRenamePageMissingNewName() throws Exception {
        engine.saveText( "RestRenameSource", "Content to rename." );

        final JsonObject body = new JsonObject();
        // No newName field at all

        final String json = doPostAsAuthenticated( "RestRenameSource/rename", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "newName" ) );
    }

    @Test
    void testRenamePageBlankNewName() throws Exception {
        engine.saveText( "RestRenameSource", "Content to rename." );

        final JsonObject body = new JsonObject();
        body.addProperty( "newName", "   " );

        final String json = doPostAsAuthenticated( "RestRenameSource/rename", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "newName" ) );
    }

    /**
     * Successful rename: source page is moved to the new name.
     * <p>
     * JAAS authentication is not available in the {@code wikantik-rest} test context,
     * so we exercise the rename via PageRenamer directly (the same way
     * {@link #doDeleteAsAdmin(String)} bypasses the REST delete endpoint).
     * Authorization enforcement for rename is tested in
     * {@link RestAuthorizationSecurityTest}.
     */
    @Test
    void testRenamePageSuccess() throws Exception {
        engine.saveText( "RestRenameSource", "Content to rename." );

        // Exercise rename through the engine (same approach as doDeleteAsAdmin)
        final com.wikantik.api.core.Page page = engine.getManager( PageManager.class ).getPage( "RestRenameSource" );
        final com.wikantik.api.core.Context ctx = com.wikantik.api.spi.Wiki.context().create( engine, page );
        final com.wikantik.content.PageRenamer renamer = engine.getManager( com.wikantik.content.PageRenamer.class );
        final String finalName = renamer.renamePage( ctx, "RestRenameSource", "RestRenameTarget", true );

        assertEquals( "RestRenameTarget", finalName );

        // Verify: old page gone, new page exists
        final PageManager pm = engine.getManager( PageManager.class );
        assertNull( pm.getPage( "RestRenameSource" ), "Old page should no longer exist" );
        assertNotNull( pm.getPage( "RestRenameTarget" ), "New page should exist" );
    }

    @Test
    void testRenamePageTargetExists() throws Exception {
        engine.saveText( "RestRenameSource", "Source content." );
        engine.saveText( "RestRenameExisting", "Existing target content." );

        final JsonObject body = new JsonObject();
        body.addProperty( "newName", "RestRenameExisting" );

        final String json = doPostAsAuthenticated( "RestRenameSource/rename", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 409, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "RestRenameExisting" ) );
    }

    @Test
    void testRenamePageSourceNotFound() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "newName", "RestRenameTarget" );

        final String json = doPostAsAuthenticated( "NonExistentPage99/rename", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void systemPageCannotBeDeletedThroughRest() throws Exception {
        engine.saveText( "Main", "The front page." );
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );
        final HttpServletRequest request = createRequest( "Main" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doDelete( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 409, obj.get( "status" ).getAsInt(), sw.toString() );
        assertEquals( "Main is a system page and cannot be deleted", obj.get( "message" ).getAsString() );
        assertNotNull( engine.getManager( PageManager.class ).getPage( "Main" ), "Main must survive" );
    }

    @Test
    void systemPageCannotBeRenamedThroughRest() throws Exception {
        engine.saveText( "Main", "The front page." );
        final JsonObject body = new JsonObject();
        body.addProperty( "newName", "RestMainMoved" );

        final JsonObject obj = gson.fromJson( doPostAsAuthenticated( "Main/rename", body ), JsonObject.class );

        assertEquals( 409, obj.get( "status" ).getAsInt(), obj.toString() );
        assertEquals( "Main is a system page and cannot be renamed", obj.get( "message" ).getAsString() );
        final PageManager pm = engine.getManager( PageManager.class );
        assertNotNull( pm.getPage( "Main" ) );
        assertNull( pm.getPage( "RestMainMoved" ) );
    }

    @Test
    void systemPageNameCannotBeARenameTargetThroughRest() throws Exception {
        engine.saveText( "RestRenameToMainSrc", "Plain." );
        final JsonObject body = new JsonObject();
        body.addProperty( "newName", "Main" );

        final JsonObject obj = gson.fromJson( doPostAsAuthenticated( "RestRenameToMainSrc/rename", body ), JsonObject.class );

        assertEquals( 409, obj.get( "status" ).getAsInt(), obj.toString() );
        assertEquals( "Main is a system page name and cannot be used as a rename target", obj.get( "message" ).getAsString() );
        assertNotNull( engine.getManager( PageManager.class ).getPage( "RestRenameToMainSrc" ) );
    }

    @Test
    void ordinaryPageStillDeletesThroughTheRestHandler() throws Exception {
        engine.saveText( "RestPlainDelete", "Plain." );
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );
        final HttpServletRequest request = createRequest( "RestPlainDelete" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doDelete( request, response );

        assertTrue( gson.fromJson( sw.toString(), JsonObject.class ).get( "success" ).getAsBoolean(), sw.toString() );
        assertNull( engine.getManager( PageManager.class ).getPage( "RestPlainDelete" ) );
    }

    @Test
    void testPostUnknownEndpoint() throws Exception {
        final JsonObject body = new JsonObject();

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/SomePage/unknown" );
        Mockito.doReturn( "/SomePage/unknown" ).when( request ).getPathInfo();
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

}
