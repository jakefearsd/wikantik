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
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Main} (the default of {@code wikantik.systemPages.adminEditOnly}) is Admin-only to write on every surface:
 * a non-admin is refused 403 on save and metadata PATCH and the page-permissions block says so, an Admin can save it,
 * the admin MCP {@code update_page} is allowed, REST delete is refused 409 as a system page, and the anonymous
 * {@code /wiki/Main} render stays shared-cacheable ({@code ETag}, {@code private, no-cache}).
 *
 * <p>Fixtures: {@code janne} (Admin group) and {@code Alice} (Authenticated only) from {@code it-test-seed.sql}.
 */
class AdminEditOnlyMainIT {

    private static final Gson GSON = new Gson();
    private static final String MAIN = "Main";

    private static String baseUrl;
    private static HttpClient admin;
    private static HttpClient nonAdmin;
    private static McpSyncClient adminMcp;
    private static String originalMain;

    @BeforeAll
    static void setUp() throws Exception {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        admin = loggedIn( "janne", "myP@5sw0rd" );
        nonAdmin = loggedIn( "Alice", "password" );
        final String prefix = baseUrl.endsWith( "/" ) ? baseUrl : baseUrl + "/";
        adminMcp = McpClient.sync( HttpClientStreamableHttpTransport.builder( prefix )
                        .endpoint( "wikantik-admin-mcp" ).connectTimeout( Duration.ofSeconds( 15 ) ).build() )
                .clientInfo( new McpSchema.Implementation( "wikantik-it-admin-edit-only", "1.0.0" ) )
                .requestTimeout( Duration.ofSeconds( 30 ) )
                .initializationTimeout( Duration.ofSeconds( 30 ) )
                .build();
        adminMcp.initialize();

        final HttpResponse< String > current = send( admin, "GET", "/api/pages/" + MAIN, null );
        originalMain = current.statusCode() == 200
                ? JsonParser.parseString( current.body() ).getAsJsonObject().get( "content" ).getAsString()
                : "# Main\n\nIT front page.\n";
        final HttpResponse< String > seeded = send( admin, "PUT", "/api/pages/" + MAIN, content( originalMain ) );
        assertEquals( 200, seeded.statusCode(), "Admin seeds Main: " + seeded.body() );
    }

    @AfterAll
    static void tearDown() {
        try {
            send( admin, "PUT", "/api/pages/" + MAIN, content( originalMain ) );
        } catch ( final Exception e ) {
            System.err.println( "AdminEditOnlyMainIT.tearDown: best-effort restore failed - " + e );
        }
        if ( adminMcp != null ) {
            adminMcp.close();
        }
    }

    private static String content( final String text ) {
        return GSON.toJson( Map.of( "content", text ) );
    }

    private static HttpClient loggedIn( final String user, final String password ) throws Exception {
        final HttpClient c = HttpClient.newBuilder()
                .followRedirects( HttpClient.Redirect.NORMAL )
                .cookieHandler( secureCookieOverHttp() )
                .build();
        final HttpResponse< String > r = send( c, "POST", "/api/auth/login",
                GSON.toJson( Map.of( "username", user, "password", password ) ) );
        assertEquals( 200, r.statusCode(), "login as " + user + ": " + r.body() );
        return c;
    }

    private static CookieHandler secureCookieOverHttp() {
        final CookieManager cm = new CookieManager( null, CookiePolicy.ACCEPT_ALL );
        return new CookieHandler() {
            @Override
            public Map< String, List< String > > get( final URI uri,
                    final Map< String, List< String > > requestHeaders ) throws IOException {
                return cm.get( URI.create( uri.toString().replaceFirst( "^http:", "https:" ) ), requestHeaders );
            }

            @Override
            public void put( final URI uri,
                    final Map< String, List< String > > responseHeaders ) throws IOException {
                cm.put( uri, responseHeaders );
            }
        };
    }

    private static HttpResponse< String > send( final HttpClient c, final String method, final String path,
            final String json ) throws IOException, InterruptedException {
        final HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri( URI.create( baseUrl + path ) )
                .header( "Accept", "application/json" );
        if ( json != null ) {
            b.header( "Content-Type", "application/json" );
        }
        b.method( method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString( json ) );
        return c.send( b.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static String storedMain() throws Exception {
        final HttpResponse< String > r = send( admin, "GET", "/api/pages/" + MAIN, null );
        assertEquals( 200, r.statusCode(), r.body() );
        return JsonParser.parseString( r.body() ).getAsJsonObject().get( "content" ).getAsString();
    }

    @Test
    void nonAdminCannotSaveOrPatchMain() throws Exception {
        final String before = storedMain();
        final HttpResponse< String > put = send( nonAdmin, "PUT", "/api/pages/" + MAIN, content( "Defaced by a non-admin.\n" ) );
        assertEquals( 403, put.statusCode(), "non-admin PUT: " + put.body() );
        final HttpResponse< String > patch = send( nonAdmin, "PATCH", "/api/pages/" + MAIN,
                GSON.toJson( Map.of( "metadata", Map.of( "summary", "Defaced summary by a non-admin" ) ) ) );
        assertEquals( 403, patch.statusCode(), "non-admin PATCH: " + patch.body() );
        assertEquals( before, storedMain(), "Main text must be unchanged" );
    }

    @Test
    void permissionsBlockTellsANonAdminTheyCannotEdit() throws Exception {
        final HttpResponse< String > r = send( nonAdmin, "GET", "/api/pages/" + MAIN, null );
        assertEquals( 200, r.statusCode(), r.body() );
        final JsonObject perms = JsonParser.parseString( r.body() ).getAsJsonObject().getAsJsonObject( "permissions" );
        assertFalse( perms.get( "edit" ).getAsBoolean(), "edit must be false for a non-admin: " + perms );
        final HttpResponse< String > adminRead = send( admin, "GET", "/api/pages/" + MAIN, null );
        assertTrue( JsonParser.parseString( adminRead.body() ).getAsJsonObject().getAsJsonObject( "permissions" )
                .get( "edit" ).getAsBoolean(), "edit must be true for an Admin" );
    }

    @Test
    void adminCanSaveMain() throws Exception {
        final HttpResponse< String > put = send( admin, "PUT", "/api/pages/" + MAIN, content( originalMain ) );
        assertEquals( 200, put.statusCode(), "Admin PUT: " + put.body() );
    }

    @Test
    void adminMcpUpdatePageOnMainIsAllowed() {
        final String stamp = "\n<!-- it-update-page -->\n";
        final McpSchema.CallToolResult result = adminMcp.callTool( new McpSchema.CallToolRequest( "update_page",
                Map.of( "slug", MAIN, "edits", List.of( Map.of( "append", stamp ) ) ) ) );
        final String text = result.content().get( 0 ) instanceof McpSchema.TextContent tc ? tc.text() : "";
        assertFalse( Boolean.TRUE.equals( result.isError() ), "update_page on Main must not error: " + text );
        assertTrue( text.contains( "\"updated\":true" ) || text.contains( "\"updated\": true" ),
                "update_page on Main should report updated true: " + text );
    }

    @Test
    void anonymousMainRenderStaysSharedCacheable() throws Exception {
        final HttpClient anon = HttpClient.newHttpClient();
        final HttpResponse< String > r = anon.send(
                HttpRequest.newBuilder( URI.create( baseUrl + "/wiki/" + MAIN ) ).GET().build(),
                HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, r.statusCode() );
        assertTrue( r.headers().firstValue( "ETag" ).isPresent(), "anonymous /wiki/Main must carry an ETag" );
        final String cc = r.headers().firstValue( "Cache-Control" ).orElse( "" );
        assertTrue( cc.contains( "private" ) && cc.contains( "no-cache" ) && !cc.contains( "no-store" ),
                "Cache-Control must be private, no-cache (not no-store): " + cc );
    }

    @Test
    void adminCannotDeleteMainThroughRest() throws Exception {
        final HttpResponse< String > del = send( admin, "DELETE", "/api/pages/" + MAIN, null );
        assertEquals( 409, del.statusCode(), "REST delete of Main: " + del.body() );
        assertEquals( 200, send( admin, "GET", "/api/pages/" + MAIN, null ).statusCode(), "Main must still exist" );
    }
}
