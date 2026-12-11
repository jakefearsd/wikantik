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

package com.wikantik.its.rest;

import com.google.gson.Gson;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * End-to-end guard for BH-A1, a content-destroying defect fixed with unit tests first: a page whose file exists but
 * cannot be read is not a missing page, so neither a save nor a metadata PATCH (which reads the text, merges and writes
 * it back) may replace it. The deployed wiki keeps its pages in this module's {@code target/test-classes/test-repo}.
 *
 * <p>The IT wiki runs the versioning provider, whose save first copies the live file into the version history; that copy
 * reads the file itself, so the save fails even when the page's text is still served from the text cache.
 */
class UnreadablePageSaveIT {

    private static final Gson GSON = new Gson();
    private static final String PAGE = "UnreadableSave" + UUID.randomUUID().toString().substring( 0, 6 );
    private static final String PRECIOUS = "Precious body nobody may replace unseen.";
    private static final File PAGE_DIR = new File( "target/test-classes/test-repo" );

    private static String baseUrl;
    private static HttpClient client;

    @BeforeAll
    static void setUp() {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        client = HttpClient.newBuilder()
                .followRedirects( HttpClient.Redirect.NORMAL )
                .cookieHandler( secureCookieOverHttp() )
                .build();
    }

    @AfterAll
    static void tearDown() {
        try {
            new File( PAGE_DIR, PAGE + ".md" ).setReadable( true );
            send( "POST", "/api/auth/login", GSON.toJson( Map.of( "username", "janne", "password", "myP@5sw0rd" ) ) );
            send( "DELETE", "/api/pages/" + PAGE, null );
        } catch ( final Exception e ) {
            System.err.println( "UnreadablePageSaveIT.tearDown: best-effort cleanup failed - " + e );
        }
    }

    private static CookieHandler secureCookieOverHttp() {
        final CookieManager cm = new CookieManager( null, CookiePolicy.ACCEPT_ALL );
        return new CookieHandler() {
            @Override
            public Map< String, List< String > > get( final URI uri,
                    final Map< String, List< String > > requestHeaders ) throws IOException {
                return cm.get( asHttps( uri ), requestHeaders );
            }

            @Override
            public void put( final URI uri,
                    final Map< String, List< String > > responseHeaders ) throws IOException {
                cm.put( uri, responseHeaders );
            }

            private URI asHttps( final URI uri ) {
                return URI.create( uri.toString().replaceFirst( "^http:", "https:" ) );
            }
        };
    }

    private static HttpResponse< String > send( final String method, final String path, final String json )
            throws IOException, InterruptedException {
        final HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri( URI.create( baseUrl + path ) )
                .header( "Accept", "application/json" );
        if ( json != null ) {
            b.header( "Content-Type", "application/json" );
        }
        b.method( method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString( json ) );
        return client.send( b.build(), HttpResponse.BodyHandlers.ofString() );
    }

    @Test
    void neitherSaveNorMetadataPatchReplacesAnUnreadablePage() throws Exception {
        final HttpResponse< String > login = send( "POST", "/api/auth/login",
                GSON.toJson( Map.of( "username", "janne", "password", "myP@5sw0rd" ) ) );
        assertEquals( 200, login.statusCode(), "Admin login should succeed: " + login.body() );
        final HttpResponse< String > created = send( "PUT", "/api/pages/" + PAGE, GSON.toJson( Map.of( "content", PRECIOUS + "\n" ) ) );
        assertEquals( 200, created.statusCode(), "Saving " + PAGE + ": " + created.body() );

        final File pageFile = new File( PAGE_DIR, PAGE + ".md" );
        assertTrue( pageFile.isFile(), "the deployed wiki's page file should be at " + pageFile.getAbsolutePath() );
        assertTrue( pageFile.setReadable( false ) );
        assumeFalse( pageFile.canRead(), "permission bits not enforced here (running as root?)" );
        try {
            final HttpResponse< String > put = send( "PUT", "/api/pages/" + PAGE,
                    GSON.toJson( Map.of( "content", "A page the editor believed was new.\n" ) ) );
            assertNotEquals( 200, put.statusCode(), "a save over an unreadable page must fail: " + put.body() );

            final HttpResponse< String > patch = send( "PATCH", "/api/pages/" + PAGE,
                    GSON.toJson( Map.of( "metadata", Map.of( "summary", "Merged into an empty body" ) ) ) );
            assertNotEquals( 200, patch.statusCode(), "a metadata merge over an unreadable page must fail: " + patch.body() );
        } finally {
            pageFile.setReadable( true );
        }

        final HttpResponse< String > after = send( "GET", "/api/pages/" + PAGE, null );
        assertEquals( 200, after.statusCode(), after.body() );
        final String content = JsonParser.parseString( after.body() ).getAsJsonObject().get( "content" ).getAsString();
        assertTrue( content.contains( PRECIOUS ), "the stored text must survive: " + content );
    }
}
