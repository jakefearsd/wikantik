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

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminContentResourceTest {

    private TestEngine engine;
    private AdminContentResource servlet;
    private final Gson gson = new Gson();

    @BeforeEach
    void setUp() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.systemPages.extraPatterns", "Main" );
        engine = new TestEngine( props );

        servlet = new AdminContentResource();
        final ServletConfig config = Mockito.mock( ServletConfig.class );
        Mockito.doReturn( engine.getServletContext() ).when( config ).getServletContext();
        servlet.init( config );
    }

    @AfterEach
    void tearDown() throws Exception {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void testGetStats() throws Exception {
        final String json = doGet( "/stats" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "pageCount" ), "Response should contain 'pageCount'" );
        assertTrue( obj.has( "caches" ), "Response should contain 'caches'" );
        assertTrue( obj.get( "pageCount" ).getAsInt() >= 0, "Page count should be non-negative" );
    }

    /** #104: administrators can list every page whose access rules lock it, with the reasons and their lines. */
    @Test
    void testLockedPagesListsEveryLockedPageWithItsReasons() throws Exception {
        engine.saveText( "AdminOpenRulesPage", "[{ALLOW view All}]\n\nOpen.\n" );
        engine.saveTextUnfiltered( "AdminLockedRulesPage", "---\ntitle: Locked\ntype: article\n---\nIntro.\n\n[{DENY view Bob}]\n\nBody.\n" );

        final JsonObject obj = gson.fromJson( doGet( "/locked-pages" ), JsonObject.class );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertEquals( 1, pages.size(), obj.toString() );
        final JsonObject page = pages.get( 0 ).getAsJsonObject();
        assertEquals( "AdminLockedRulesPage", page.get( "name" ).getAsString() );
        final JsonObject reason = page.getAsJsonArray( "reasons" ).get( 0 ).getAsJsonObject();
        assertEquals( "DENY", reason.get( "shape" ).getAsString() );
        assertEquals( 3, reason.get( "line" ).getAsInt(), "the body line, below the frontmatter: " + obj );
        assertEquals( "[{DENY view Bob}]", reason.get( "text" ).getAsString() );
    }

    @Test
    void testGetOrphanedPages() throws Exception {
        final String json = doGet( "/orphaned-pages" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "pages" ), "Response should contain 'pages' key" );
        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertNotNull( pages, "Pages array should not be null" );
    }

    @Test
    void testGetBrokenLinks() throws Exception {
        final String json = doGet( "/broken-links" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "links" ), "Response should contain 'links' key" );
        final JsonArray links = obj.getAsJsonArray( "links" );
        assertNotNull( links, "Links array should not be null" );
    }

    @Test
    void testBulkDeleteWithEmptyList() throws Exception {
        final JsonObject body = new JsonObject();
        body.add( "pages", new JsonArray() );

        final String json = doPost( "/bulk-delete", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testReindex() throws Exception {
        // Create pages so the reindex loop has something to iterate over
        engine.saveText( "ReindexPage1", "Reindex test content 1." );
        engine.saveText( "ReindexPage2", "Reindex test content 2." );

        final JsonObject body = new JsonObject();

        final String json = doPost( "/reindex", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "started" ), "Response should contain 'started' key" );
        assertTrue( obj.get( "started" ).getAsBoolean() );
        assertTrue( obj.has( "pagesQueued" ), "Response should contain 'pagesQueued' key" );
        assertTrue( obj.get( "pagesQueued" ).getAsInt() >= 2,
                "Should have queued at least 2 pages for reindexing" );

        // Cleanup
        engine.deleteQuietly( "ReindexPage1", "ReindexPage2" );
    }

    @Test
    void testCacheFlush() throws Exception {
        // Populate caches by loading pages
        engine.saveText( "CacheTestPage", "Content to cache." );
        engine.getManager( com.wikantik.api.managers.PageManager.class ).getPureText( "CacheTestPage", -1 );

        final JsonObject body = new JsonObject();

        final String json = doPost( "/cache/flush", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "flushed" ), "Response should contain 'flushed' key" );
        assertTrue( obj.get( "flushed" ).getAsBoolean() );
        assertTrue( obj.has( "entriesRemoved" ), "Response should contain 'entriesRemoved' key" );
        assertTrue( obj.get( "entriesRemoved" ).getAsInt() >= 0,
                "Should report entries removed count" );

        // Cleanup
        engine.deleteQuietly( "CacheTestPage" );
    }

    @Test
    void testUnknownGetEndpoint() throws Exception {
        final String json = doGet( "/unknown" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testUnknownPostEndpoint() throws Exception {
        final JsonObject body = new JsonObject();

        final String json = doPost( "/unknown", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testIsCrossOriginAllowedReturnsFalse() {
        assertFalse( servlet.isCrossOriginAllowed(),
                "Admin content endpoint should not allow cross-origin requests" );
    }

    @Test
    void testPurgeVersionsMissingPageReturns400() throws Exception {
        final JsonObject body = new JsonObject();
        // No "page" field

        final String json = doPost( "/purge-versions", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "page" ),
                "Error should mention missing page name" );
    }

    @Test
    void testPurgeVersionsKeepLatestLessThanOne() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "page", "SomePage" );
        body.addProperty( "keepLatest", 0 );

        final String json = doPost( "/purge-versions", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "keepLatest" ) );
    }

    @Test
    void testPurgeVersionsPageWithNoHistory() throws Exception {
        // Create a page (will have just 1 version with FileSystemProvider)
        engine.saveText( "PurgeTestPage", "Single version content." );

        final JsonObject body = new JsonObject();
        body.addProperty( "page", "PurgeTestPage" );
        body.addProperty( "keepLatest", 1 );

        final String json = doPost( "/purge-versions", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Purge should succeed, got: " + json );
        assertTrue( obj.has( "purged" ), "Response should contain 'purged' count" );
        assertTrue( obj.has( "remaining" ), "Response should contain 'remaining' count" );
        assertEquals( 0, obj.get( "purged" ).getAsInt(),
                "No versions should be purged when only 1 exists" );

        // Cleanup
        engine.deleteQuietly( "PurgeTestPage" );
    }

    @Test
    void bulkDeleteRefusesSystemPagesAndStillDeletesTheRest() throws Exception {
        engine.saveText( "Main", "The front page." );
        engine.saveText( "BulkSysPlain", "Plain." );
        final JsonObject body = new JsonObject();
        final JsonArray pages = new JsonArray();
        pages.add( "Main" );
        pages.add( "BulkSysPlain" );
        body.add( "pages", pages );

        final JsonObject obj = gson.fromJson( doPost( "/bulk-delete", body ), JsonObject.class );

        assertEquals( "BulkSysPlain", obj.getAsJsonArray( "deleted" ).get( 0 ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "deleted" ).size() );
        final JsonObject failed = obj.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject();
        assertEquals( "Main", failed.get( "page" ).getAsString() );
        assertEquals( "Main is a system page and cannot be deleted", failed.get( "error" ).getAsString() );
        assertNotNull( engine.getManager( com.wikantik.api.managers.PageManager.class ).getPage( "Main" ) );
    }

    @Test
    void testBulkDeleteWithPages() throws Exception {
        // Create pages to delete
        engine.saveText( "BulkDelPage1", "Content 1." );
        engine.saveText( "BulkDelPage2", "Content 2." );

        final JsonObject body = new JsonObject();
        final JsonArray pages = new JsonArray();
        pages.add( "BulkDelPage1" );
        pages.add( "BulkDelPage2" );
        body.add( "pages", pages );

        final String json = doPost( "/bulk-delete", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Bulk delete should succeed, got: " + json );
        assertTrue( obj.has( "deleted" ), "Response should contain 'deleted' list" );
        assertTrue( obj.has( "failed" ), "Response should contain 'failed' list" );

        final JsonArray deleted = obj.getAsJsonArray( "deleted" );
        assertEquals( 2, deleted.size(), "Both pages should be deleted" );
    }

    /** A non-string element is a 400 for the whole request, and nothing is deleted. */
    @Test
    void testBulkDeleteWithANonStringElementIs400AndDeletesNothing() throws Exception {
        engine.saveText( "BulkDelKeep1", "Content." );
        try {
            for ( final String arr : new String[] { "[\"BulkDelKeep1\", null]", "[\"BulkDelKeep1\", [\"x\"]]",
                    "[\"BulkDelKeep1\", {\"a\":1}]" } ) {
                final JsonObject body = new JsonObject();
                body.add( "pages", com.google.gson.JsonParser.parseString( arr ) );
                final JsonObject obj = gson.fromJson( doPost( "/bulk-delete", body ), JsonObject.class );
                assertEquals( 400, obj.get( "status" ).getAsInt(), arr + " -> " + obj );
            }
            assertTrue( engine.getManager( com.wikantik.api.managers.PageManager.class ).wikiPageExists( "BulkDelKeep1" ),
                    "a refused request deletes nothing" );
        } finally {
            engine.deleteQuietly( "BulkDelKeep1" );
        }
    }

    @Test
    void testBulkDeleteWithMissingPagesReturns400() throws Exception {
        final JsonObject body = new JsonObject();
        // No "pages" field at all

        final String json = doPost( "/bulk-delete", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testCacheFlushWithSpecificCache() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "cache", "wikantik.pages" );

        final String json = doPost( "/cache/flush", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Cache flush should succeed, got: " + json );
        assertTrue( obj.get( "flushed" ).getAsBoolean() );
        assertTrue( obj.has( "entriesRemoved" ), "Response should contain entries count" );
    }

    @Test
    void testGetBrokenLinksStructure() throws Exception {
        // Create a page with a broken link
        engine.saveText( "BrokenLinkSource", "[NonExistentBrokenTarget](NonExistentBrokenTarget)" );

        final String json = doGet( "/broken-links" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "links" ), "Response should contain 'links' key" );
        final JsonArray links = obj.getAsJsonArray( "links" );

        // Look for our broken link entry
        for ( int i = 0; i < links.size(); i++ ) {
            final JsonObject entry = links.get( i ).getAsJsonObject();
            assertTrue( entry.has( "target" ), "Each link should have 'target'" );
            assertTrue( entry.has( "referencedBy" ), "Each link should have 'referencedBy'" );
            assertTrue( entry.has( "referrerCount" ), "Each link should have 'referrerCount'" );
        }

        // Cleanup
        engine.deleteQuietly( "BrokenLinkSource" );
    }

    @Test
    void testBrokenLinksReportsBrokenBlockRefs() throws Exception {
        engine.saveText( "BlockRefSource", "see [[BlockRefTarget#^nope]] and [[BlockRefTarget#^ok]]" );
        engine.saveText( "BlockRefTarget", "Para ^ok" );
        try {
            final JsonObject obj = gson.fromJson( doGet( "/broken-links" ), JsonObject.class );
            assertTrue( obj.has( "brokenBlockRefs" ), "Response should contain 'brokenBlockRefs'" );
            final JsonArray refs = obj.getAsJsonArray( "brokenBlockRefs" );
            boolean found = false;
            for ( int i = 0; i < refs.size(); i++ ) {
                final JsonObject e = refs.get( i ).getAsJsonObject();
                if ( "BlockRefSource".equals( e.get( "page" ).getAsString() ) ) {
                    found = true;
                    assertEquals( "BlockRefTarget", e.get( "target" ).getAsString() );
                    assertEquals( "nope", e.get( "id" ).getAsString() );
                }
            }
            assertTrue( found, "BlockRefSource -> nope should be reported" );
        } finally {
            engine.deleteQuietly( "BlockRefSource" );
            engine.deleteQuietly( "BlockRefTarget" );
        }
    }

    @Test
    void testBlockRefScanFailureLeavesCoreListAndEmptyBlockRefs() throws Exception {
        engine.saveText( "ScanFailSource", "[NonExistentScanFailTarget](NonExistentScanFailTarget)" );
        servlet.blockRefScan = () -> {
            throw new IllegalStateException( "scan exploded" );
        };
        try {
            final JsonObject obj = gson.fromJson( doGet( "/broken-links" ), JsonObject.class );
            assertTrue( obj.has( "links" ) );
            assertEquals( 0, obj.getAsJsonArray( "brokenBlockRefs" ).size() );
        } finally {
            engine.deleteQuietly( "ScanFailSource" );
        }
    }

    @Test
    void testBlockRefScanIsCachedWithinTtlAndRerunsAfter() throws Exception {
        final java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong( 1_000_000L );
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        servlet.clockMs = now::get;
        servlet.blockRefScan = () -> {
            calls.incrementAndGet();
            return java.util.List.of();
        };
        engine.getWikiProperties().setProperty( "wikantik.admin.scanCacheTTL", "30" );
        doGet( "/broken-links" );
        doGet( "/broken-links" );
        assertEquals( 1, calls.get(), "second request within the TTL must reuse the scan" );
        now.addAndGet( 29_999L );
        doGet( "/broken-links" );
        assertEquals( 1, calls.get() );
        now.addAndGet( 2L );
        doGet( "/broken-links" );
        assertEquals( 2, calls.get(), "after the TTL the scan runs again" );
    }

    /** A result is never served from before a save: any save, rename or delete drops it inside the TTL. */
    @Test
    void testBlockRefScanIsRecomputedAfterASaveRenameOrDelete() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        servlet.blockRefScan = () -> {
            calls.incrementAndGet();
            return java.util.List.of();
        };
        engine.getWikiProperties().setProperty( "wikantik.admin.scanCacheTTL", "300" );
        try {
            doGet( "/broken-links" );
            doGet( "/broken-links" );
            assertEquals( 1, calls.get(), "unchanged page store: the scan is reused" );

            engine.saveText( "VersionKeyedAudit", "first" );
            doGet( "/broken-links" );
            assertEquals( 2, calls.get(), "a created page drops the cached result" );
            doGet( "/broken-links" );
            assertEquals( 2, calls.get() );

            engine.saveText( "VersionKeyedAudit", "second, edited" );
            doGet( "/broken-links" );
            assertEquals( 3, calls.get(), "an edit drops the cached result" );

            engine.getManager( com.wikantik.api.managers.PageManager.class ).deletePage( "VersionKeyedAudit" );
            doGet( "/broken-links" );
            assertEquals( 4, calls.get(), "a delete drops the cached result" );
        } finally {
            engine.deleteQuietly( "VersionKeyedAudit" );
        }
    }

    @Test
    void testBlockRefScanTtlZeroDisablesCache() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        servlet.blockRefScan = () -> {
            calls.incrementAndGet();
            return java.util.List.of();
        };
        engine.getWikiProperties().setProperty( "wikantik.admin.scanCacheTTL", "0" );
        doGet( "/broken-links" );
        doGet( "/broken-links" );
        assertEquals( 2, calls.get() );
    }

    @Test
    void testBlockRefScanFailureIsNotCached() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        servlet.blockRefScan = () -> {
            calls.incrementAndGet();
            throw new IllegalStateException( "boom" );
        };
        doGet( "/broken-links" );
        doGet( "/broken-links" );
        assertEquals( 2, calls.get(), "a failed scan must be retried, not cached as empty" );
    }

    @Test
    void testGetStatsHasCacheDetails() throws Exception {
        final String json = doGet( "/stats" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "pageCount" ) );
        assertTrue( obj.has( "caches" ) );
        final JsonArray caches = obj.getAsJsonArray( "caches" );
        assertFalse( caches.isEmpty(),
                "engine startup always registers render/page caches — empty means the stats endpoint lost them" );
        final JsonObject cache = caches.get( 0 ).getAsJsonObject();
        assertTrue( cache.has( "name" ), "Cache entry should have 'name'" );
        assertTrue( cache.has( "fullName" ), "Cache entry should have 'fullName'" );
        assertTrue( cache.has( "size" ), "Cache entry should have 'size'" );
        assertTrue( cache.has( "maxSize" ), "Cache entry should have 'maxSize'" );
        assertTrue( cache.has( "hits" ), "Cache entry should have 'hits'" );
        assertTrue( cache.has( "misses" ), "Cache entry should have 'misses'" );
        assertTrue( cache.has( "hitRatio" ), "Cache entry should have 'hitRatio'" );
    }

    @Test
    void testPostWithInvalidJsonReturns400() throws Exception {
        final HttpServletRequest request = createRequest( "/bulk-delete" );
        Mockito.doReturn( new BufferedReader( new StringReader( "not valid json" ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testPurgeVersionsBlankPageName() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "page", "   " );

        final String json = doPost( "/purge-versions", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testGetOrphanedPagesReturnsArray() throws Exception {
        final String json = doGet( "/orphaned-pages" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "pages" ) );
        assertTrue( obj.get( "pages" ).isJsonArray(),
                "orphaned-pages should return an array" );
    }

    @Test
    void testPurgeVersionsNonexistentPage() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "page", "NonExistentPurgePage999" );
        body.addProperty( "keepLatest", 1 );

        final String json = doPost( "/purge-versions", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        // Non-existent page should have null/empty history
        assertFalse( obj.has( "error" ), "Should handle non-existent page gracefully, got: " + json );
        assertEquals( 0, obj.get( "purged" ).getAsInt() );
        assertEquals( 0, obj.get( "remaining" ).getAsInt() );
    }

    @Test
    void testBulkDeleteWithNonexistentPages() throws Exception {
        final JsonObject body = new JsonObject();
        final JsonArray pages = new JsonArray();
        pages.add( "NonExistentBulkPage1" );
        pages.add( "NonExistentBulkPage2" );
        body.add( "pages", pages );

        final String json = doPost( "/bulk-delete", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Should complete without error, got: " + json );
        assertTrue( obj.has( "deleted" ) );
        assertTrue( obj.has( "failed" ) );
        // Non-existent pages may either succeed silently or fail gracefully
    }

    @Test
    void testGetStatsHasOrphanedAndBrokenCounts() throws Exception {
        final String json = doGet( "/stats" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "pageCount" ) );
        assertTrue( obj.has( "orphanedCount" ), "Stats should include orphanedCount" );
        assertTrue( obj.has( "brokenLinkCount" ), "Stats should include brokenLinkCount" );
    }

    @Test
    void testPurgeVersionsWithHistory() throws Exception {
        // Create a page with multiple versions by saving it twice
        engine.saveText( "PurgeTestPage", "Version 1 content" );
        engine.saveText( "PurgeTestPage", "Version 2 content" );

        final JsonObject body = new JsonObject();
        body.addProperty( "page", "PurgeTestPage" );
        body.addProperty( "keepLatest", 1 );

        final String json = doPost( "/purge-versions", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Purge should succeed, got: " + json );
        assertTrue( obj.has( "purged" ), "Response should have 'purged' count" );
        assertTrue( obj.get( "purged" ).getAsInt() >= 0, "Purged count should be non-negative" );
    }

    @Test
    void testBulkDeleteActuallyDeletesPages() throws Exception {
        engine.saveText( "BulkDeleteMe1", "Delete me." );
        engine.saveText( "BulkDeleteMe2", "Delete me too." );

        final JsonObject body = new JsonObject();
        final com.google.gson.JsonArray pages = new com.google.gson.JsonArray();
        pages.add( "BulkDeleteMe1" );
        pages.add( "BulkDeleteMe2" );
        body.add( "pages", pages );

        final String json = doPost( "/bulk-delete", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "deleted" ), "Response should have 'deleted' array" );
        final com.google.gson.JsonArray deleted = obj.getAsJsonArray( "deleted" );
        assertEquals( 2, deleted.size(), "Should have deleted 2 pages" );
    }

    // ----- Embedding reindex endpoint -----

    @Test
    void reindexEmbeddingsReturns503WhenIndexerNotWired() throws Exception {
        // No BootstrapEmbeddingIndexer manager registered — hybrid disabled path.
        final HttpServletRequest request = createRequest( "/reindex-embeddings" );
        Mockito.doReturn( new BufferedReader( new StringReader( "{}" ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_SERVICE_UNAVAILABLE );
        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( "Embedding reindex unavailable — hybrid search is disabled.",
                obj.get( "message" ).getAsString() );
        assertEquals( "wikantik.search.hybrid.enabled", obj.get( "flag" ).getAsString() );
    }

    @Test
    void reindexEmbeddingsReturns202OnDispatch() throws Exception {
        final com.wikantik.search.embedding.BootstrapEmbeddingIndexer boot =
            Mockito.mock( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class );
        Mockito.doReturn( "qwen3-embedding-0.6b" ).when( boot ).modelCode();
        Mockito.doReturn( new com.wikantik.search.embedding.BootstrapEmbeddingIndexer.Progress(
                com.wikantik.search.embedding.BootstrapEmbeddingIndexer.State.RUNNING,
                42L, java.time.Instant.now(), null, null ) ).when( boot ).progress();
        engine.setManager( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class, boot );

        final HttpServletRequest request = createRequest( "/reindex-embeddings" );
        Mockito.doReturn( new BufferedReader( new StringReader( "{}" ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        verify( boot ).forceStart();
        verify( response ).setStatus( 202 );
        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( "RUNNING", obj.get( "state" ).getAsString() );
        assertEquals( "qwen3-embedding-0.6b", obj.get( "model_code" ).getAsString() );
    }

    @Test
    void reindexEmbeddingsReturns409WhenAlreadyRunning() throws Exception {
        final com.wikantik.search.embedding.BootstrapEmbeddingIndexer boot =
            Mockito.mock( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class );
        Mockito.doReturn( "qwen3-embedding-0.6b" ).when( boot ).modelCode();
        Mockito.doReturn( new com.wikantik.search.embedding.BootstrapEmbeddingIndexer.Progress(
                com.wikantik.search.embedding.BootstrapEmbeddingIndexer.State.RUNNING,
                42L, java.time.Instant.now(), null, null ) ).when( boot ).progress();
        Mockito.doThrow( new IllegalStateException( "Bootstrap indexer already running" ) )
                .when( boot ).forceStart();
        engine.setManager( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class, boot );

        final HttpServletRequest request = createRequest( "/reindex-embeddings" );
        Mockito.doReturn( new BufferedReader( new StringReader( "{}" ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        verify( response ).setStatus( HttpServletResponse.SC_CONFLICT );
        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( "Embedding reindex is already running.",
                obj.get( "message" ).getAsString() );
        assertEquals( "RUNNING", obj.get( "state" ).getAsString() );
    }

    // ----- index-status embedding sub-blocks -----

    @Test
    void indexStatusEmbeddingsBlocksRenderDisabledShapeWhenManagersAbsent() throws Exception {
        // ContentIndexRebuildService is required for the endpoint to render anything;
        // BootstrapEmbeddingIndexer + QueryEmbedder are intentionally NOT wired so we
        // verify the disabled-shape fallback in bootstrapMap()/embedderMap().
        engine.setManager( com.wikantik.admin.ContentIndexRebuildService.class,
            stubRebuildServiceWithEmbeddingRowCount( 0 ) );

        final String json = doGet( "/index-status" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonObject embeddings = obj.getAsJsonObject( "embeddings" );
        assertNotNull( embeddings, "embeddings block must be present" );

        final JsonObject bootstrap = embeddings.getAsJsonObject( "bootstrap" );
        assertEquals( "DISABLED", bootstrap.get( "state" ).getAsString() );
        assertEquals( 0, bootstrap.get( "chunks_total" ).getAsLong() );
        assertEquals( 0, bootstrap.get( "chunks_processed" ).getAsInt() );
        assertTrue( bootstrap.get( "started_at" ).isJsonNull() );
        assertTrue( bootstrap.get( "completed_at" ).isJsonNull() );

        final JsonObject embedder = embeddings.getAsJsonObject( "embedder" );
        assertEquals( "DISABLED", embedder.get( "circuit_state" ).getAsString() );
        assertEquals( 0, embedder.get( "call_success" ).getAsLong() );
        assertEquals( 0, embedder.get( "cache_hit" ).getAsLong() );
        assertEquals( 0, embedder.get( "breaker_open" ).getAsLong() );
    }

    @Test
    void indexStatusEmbeddingsBlocksReflectLiveManagerState() throws Exception {
        engine.setManager( com.wikantik.admin.ContentIndexRebuildService.class,
            stubRebuildServiceWithEmbeddingRowCount( 17 ) );

        final java.time.Instant started = java.time.Instant.parse( "2026-04-19T12:00:00Z" );
        final java.time.Instant completed = java.time.Instant.parse( "2026-04-19T12:05:00Z" );
        final com.wikantik.search.embedding.BootstrapEmbeddingIndexer boot =
            Mockito.mock( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class );
        Mockito.doReturn( new com.wikantik.search.embedding.BootstrapEmbeddingIndexer.Progress(
                com.wikantik.search.embedding.BootstrapEmbeddingIndexer.State.COMPLETED,
                42L, started, completed, null ) ).when( boot ).progress();
        engine.setManager( com.wikantik.search.embedding.BootstrapEmbeddingIndexer.class, boot );

        final com.wikantik.search.hybrid.QueryEmbedder qe =
            Mockito.mock( com.wikantik.search.hybrid.QueryEmbedder.class );
        Mockito.doReturn( com.wikantik.search.hybrid.CircuitState.HALF_OPEN ).when( qe ).circuitState();
        Mockito.doReturn( new com.wikantik.search.hybrid.QueryEmbedderMetrics(
                100L, 5L, 2L, 80L, 25L, 1L, 1L, 1L, 3L, 4L ) ).when( qe ).metrics();
        Mockito.doReturn( "adaptive" ).when( qe ).concurrencyMode();
        Mockito.doReturn( 5 ).when( qe ).concurrencyLimit();
        Mockito.doReturn( 2 ).when( qe ).embedsInFlight();
        engine.setManager( com.wikantik.search.hybrid.QueryEmbedder.class, qe );

        final String json = doGet( "/index-status" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonObject embeddings = obj.getAsJsonObject( "embeddings" );

        final JsonObject bootstrap = embeddings.getAsJsonObject( "bootstrap" );
        assertEquals( "COMPLETED", bootstrap.get( "state" ).getAsString() );
        assertEquals( 42L, bootstrap.get( "chunks_total" ).getAsLong() );
        // chunks_processed must come from the live embedding row count, not Progress.
        assertEquals( 17, bootstrap.get( "chunks_processed" ).getAsInt() );
        assertEquals( started.toString(), bootstrap.get( "started_at" ).getAsString() );
        assertEquals( completed.toString(), bootstrap.get( "completed_at" ).getAsString() );

        final JsonObject embedder = embeddings.getAsJsonObject( "embedder" );
        assertEquals( "HALF_OPEN", embedder.get( "circuit_state" ).getAsString() );
        assertEquals( 100L, embedder.get( "call_success" ).getAsLong() );
        assertEquals( 5L, embedder.get( "call_failure" ).getAsLong() );
        assertEquals( 80L, embedder.get( "cache_hit" ).getAsLong() );
        assertEquals( 25L, embedder.get( "cache_miss" ).getAsLong() );
        assertEquals( 3L, embedder.get( "breaker_call_rejected" ).getAsLong() );
        assertEquals( 4L, embedder.get( "call_shed" ).getAsLong() );
        assertEquals( "adaptive", embedder.get( "concurrency_mode" ).getAsString() );
        assertEquals( 5, embedder.get( "concurrency_limit" ).getAsInt() );
        assertEquals( 2, embedder.get( "embeds_in_flight" ).getAsInt() );
    }

    /**
     * Builds a minimal {@link com.wikantik.admin.ContentIndexRebuildService} stub
     * whose {@code snapshot()} returns a record with the specified embeddings
     * row count and otherwise zero values. The endpoint only needs valid shapes
     * to drive snapshotToMap; the inner sub-block contents are what these tests
     * assert against.
     */
    private com.wikantik.admin.ContentIndexRebuildService stubRebuildServiceWithEmbeddingRowCount(
            final int embeddingRowCount ) {
        final com.wikantik.admin.ContentIndexRebuildService svc =
            Mockito.mock( com.wikantik.admin.ContentIndexRebuildService.class );
        final com.wikantik.admin.IndexStatusSnapshot snap = new com.wikantik.admin.IndexStatusSnapshot(
            new com.wikantik.admin.IndexStatusSnapshot.Pages( 0, 0, 0 ),
            new com.wikantik.admin.IndexStatusSnapshot.Lucene( 0, 0, null ),
            new com.wikantik.admin.IndexStatusSnapshot.Chunks( 0, 0, 0, 0, 0, 0 ),
            new com.wikantik.admin.IndexStatusSnapshot.Embeddings(
                "qwen3-embedding-0.6b", 768, embeddingRowCount, null ),
            new com.wikantik.admin.IndexStatusSnapshot.Rebuild(
                "IDLE", null, 0, 0, 0, 0, 0, 0, 0, java.util.List.of() ) );
        Mockito.doReturn( snap ).when( svc ).snapshot();
        return svc;
    }

    // ----- Helper methods -----

    private String doGet( final String pathInfo ) throws Exception {
        final HttpServletRequest request = createRequest( pathInfo );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    private String doPost( final String pathInfo, final JsonObject body ) throws Exception {
        final HttpServletRequest request = createRequest( pathInfo );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );
        return sw.toString();
    }

    private HttpServletRequest createRequest( final String pathInfo ) {
        final String path = "/admin/content" + ( pathInfo != null ? pathInfo : "" );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( path );
        Mockito.doReturn( pathInfo ).when( request ).getPathInfo();
        return request;
    }
}
