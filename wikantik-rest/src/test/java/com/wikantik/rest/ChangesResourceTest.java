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
import com.wikantik.api.core.Page;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.ParseException;
import java.util.Date;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class ChangesResourceTest {

    // One engine per class: the two fixture pages are seeded once; the tests that add a page delete it in a finally.
    private static TestEngine engine;
    private ChangesResource servlet;
    private final Gson gson = new Gson();

    @org.junit.jupiter.api.BeforeAll
    static void startEngine() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );
        engine.saveText( "ChangesPageA", "First page for changes test." );
        engine.saveText( "ChangesPageB", "Second page for changes test." );
    }

    @org.junit.jupiter.api.AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.deleteQuietly( "ChangesPageA", "ChangesPageB" );
            engine.stop();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        servlet = RestTestSupport.initServlet( ChangesResource::new, engine );
    }

    @Test
    void testChangesWithNoSinceReturnsAllPages() throws Exception {
        final String json = doGet( null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "since" ) );
        assertTrue( obj.has( "generated_at" ) );
        assertTrue( obj.has( "pages" ) );
        assertTrue( obj.get( "pages" ).isJsonArray() );

        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertTrue( pages.size() >= 2, "Should include the two test pages" );

        final JsonObject entry = pages.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "slug" ) );
        assertTrue( entry.has( "modified_at" ) );
        assertTrue( entry.has( "url" ) );
        assertTrue( entry.get( "url" ).getAsString().contains( "/wiki/" ) );
    }

    @Test
    void testChangesOmitsPagesTheCallerCannotView() throws Exception {
        // The change feed is public, but it must not name a page the (anonymous) caller may not view.
        engine.saveText( "ChangesSecretPage", "[{ALLOW view Admin}]\n\nSecret body." );
        try {
            final String json = doGet( null );

            assertTrue( json.contains( "ChangesPageA" ), "positive control: a public page is listed" );
            assertFalse( json.contains( "ChangesSecretPage" ), "a restricted page leaked into /api/changes: " + json );
        } finally {
            engine.deleteQuietly( "ChangesSecretPage" );
        }
    }

    private void attach( final String page, final String file ) throws Exception {
        engine.getManager( com.wikantik.api.managers.AttachmentManager.class ).storeAttachment(
                com.wikantik.api.spi.Wiki.contents().attachment( engine, page, file ),
                new java.io.ByteArrayInputStream( "data".getBytes( java.nio.charset.StandardCharsets.UTF_8 ) ) );
    }

    /** The recent-changes set can hold an attachment entry ({@code Page/file}); it follows its page's visibility. */
    @Test
    void testChangesFiltersAttachmentEntriesOfAHiddenPage() throws Exception {
        engine.saveText( "ChangesSecretAtt", "[{ALLOW view Admin}]\n\nSecret body." );
        attach( "ChangesSecretAtt", "secret.txt" );
        attach( "ChangesPageA", "open.txt" );
        try {
            final String json = doGet( null );

            assertTrue( json.contains( "ChangesPageA/open.txt" ),
                    "positive control: an attachment entry of a viewable page is in the feed: " + json );
            assertFalse( json.contains( "ChangesSecretAtt" ), "a hidden page's attachment entry leaked: " + json );
        } finally {
            engine.deleteQuietly( "ChangesSecretAtt" );
        }
    }

    @Test
    void testChangesWithFutureSinceReturnsEmpty() throws Exception {
        final String json = doGet( "2099-01-01T00:00:00Z" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray pages = obj.getAsJsonArray( "pages" );
        assertEquals( 0, pages.size(), "No pages should be modified after 2099" );
    }

    @Test
    void testChangesWithInvalidSinceReturns400() throws Exception {
        final String json = doGet( "not-a-date" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        assertTrue( obj.has( "error" ) );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource( {
            "2026-04-11T12:00:00Z,2026-04-11T12:00:00Z",
            "2026-04-11T12:00:00.250Z,2026-04-11T12:00:00.250Z",
            "2026-04-11T12:00:00+02:00,2026-04-11T10:00:00Z",
            "2026-04-11T12:00:00.500-05:00,2026-04-11T17:00:00.500Z",
            "2026-04-11,2026-04-11T00:00:00Z",
            "2026-04-11T12:00:00.123456Z,2026-04-11T12:00:00.123Z",
            "2026-04-11T12:00:00.123456789Z,2026-04-11T12:00:00.123Z",
            "2026-04-11T12:00:00.5Z,2026-04-11T12:00:00.500Z",
            "2026-04-11T12:00:00.123456+02:00,2026-04-11T10:00:00.123Z" } )
    void parseIso8601ReadsEachAcceptedFormInUtc( final String text, final String expected ) throws ParseException {
        assertEquals( java.time.Instant.parse( expected ), ChangesResource.parseIso8601( text ).toInstant() );
    }

    /** A cursor that is not wholly a date is refused; reading its date-shaped prefix would resume the feed from the wrong time. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource( strings = { "2026-04-11banana", "2026-04-11T99:00:00Z", "2026-04-11T12:00:00Zjunk",
            "2026-04-11 12:00:00", "2026-04-11T12:00", "2026-13-01", "2026-02-30", "", "yesterday", "2026-04-11T12:00:00",
            "2026-1-1", "+2026-01-01", "2026-1-01", "2026-01-1", "26-01-01", "02026-01-01", "-2026-01-01", "2026-04-11T1:00:00Z", "2026-04-11T12:00:00.Z",
            "2026-04-11T12:00:00.1234567890Z", "2026-04-11T99:00:00.123456Z" } )
    void parseIso8601RefusesAnythingButAWholeDate( final String text ) {
        org.junit.jupiter.api.Assertions.assertThrows( ParseException.class, () -> ChangesResource.parseIso8601( text ), text );
    }

    @Test
    void aSinceWithTrailingGarbageIs400NotASilentlyShiftedFeed() throws Exception {
        final JsonObject obj = gson.fromJson( doGet( "2026-04-11T99:00:00Z" ), JsonObject.class );

        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testEncodePathSegmentSpaces() {
        assertEquals( "Cold%20War%20Markets",
                ChangesResource.encodePathSegment( "Cold War Markets" ) );
    }

    @Test
    void testEncodePathSegmentSpecialChars() {
        // & becomes %26; spaces become %20
        assertEquals( "Cold%20War%20%26%20Markets",
                ChangesResource.encodePathSegment( "Cold War & Markets" ) );
    }

    @Test
    void testShouldSkipStaleDropsOldPages() {
        final Page stale = Mockito.mock( Page.class );
        Mockito.when( stale.getLastModified() ).thenReturn( new Date( 1_000_000L ) );
        final Date since = new Date( 2_000_000_000_000L );
        assertTrue( ChangesResource.shouldSkipStale( stale, since ) );
    }

    @Test
    void testShouldSkipStaleKeepsFreshPages() {
        final Page fresh = Mockito.mock( Page.class );
        Mockito.when( fresh.getLastModified() ).thenReturn( new Date( 3_000_000_000_000L ) );
        final Date since = new Date( 2_000_000_000_000L );
        assertFalse( ChangesResource.shouldSkipStale( fresh, since ) );
    }

    @Test
    void testShouldSkipStaleKeepsPagesWithNullLastModified() {
        final Page noTime = Mockito.mock( Page.class );
        Mockito.when( noTime.getLastModified() ).thenReturn( null );
        assertFalse( ChangesResource.shouldSkipStale( noTime, new Date() ) );
    }

    // ----- helpers -----

    private String doGet( final String since ) throws Exception {
        // A fresh session id per call: the mock requests otherwise share one session, and its login state.
        final jakarta.servlet.http.HttpSession sess = Mockito.mock( jakarta.servlet.http.HttpSession.class );
        Mockito.doReturn( "anon-changes-" + System.nanoTime() ).when( sess ).getId();
        final HttpServletRequest req = HttpMockFactory.createHttpRequest( "/api/changes" );
        Mockito.doReturn( sess ).when( req ).getSession();
        Mockito.doReturn( sess ).when( req ).getSession( Mockito.anyBoolean() );
        when( req.getParameter( "since" ) ).thenReturn( since );

        final HttpServletResponse resp = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( resp ).getWriter();

        servlet.doGet( req, resp );
        return sw.toString();
    }
}
