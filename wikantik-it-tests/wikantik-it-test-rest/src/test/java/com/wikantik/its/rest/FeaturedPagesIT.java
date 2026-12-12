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
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Featured pages list end to end: an Admin curates it through {@code PUT /admin/featured} or the admin MCP
 * {@code set_featured_curation}; the public {@code GET /api/featured} and the {@code [{FeaturedPages}]} plugin follow it;
 * a curated page that stops being anonymous-viewable leaves it; the plugin page's SPA ETag moves when the curation
 * does; a non-admin cannot curate; and an override title cannot inject Markdown or plugin syntax into the rendered page.
 *
 * <p>Fixtures: {@code janne} (Admin group) and {@code Alice} (Authenticated only) from {@code it-test-seed.sql}.
 * Every page is created at start-up by janne under a timestamped name; the curation is restored and the pages deleted
 * afterwards.
 */
class FeaturedPagesIT {

    private static final Gson GSON = new Gson();
    private static final String STAMP = Long.toString( System.currentTimeMillis() );
    private static final String PAGE_A = "FeaturedItAlpha" + STAMP;
    private static final String PAGE_B = "FeaturedItBeta" + STAMP;
    private static final String PLUGIN_PAGE = "FeaturedItList" + STAMP;
    private static final String HOSTILE_TITLE = "[x](Y) *z* [{Bad}]";

    private static String baseUrl;
    private static HttpClient admin;
    private static HttpClient nonAdmin;
    private static HttpClient anon;
    private static McpSyncClient adminMcp;
    private static JsonObject originalConfig;

    @BeforeAll
    static void setUp() throws Exception {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        admin = loggedIn( "janne", "myP@5sw0rd" );
        nonAdmin = loggedIn( "Alice", "password" );
        anon = HttpClient.newHttpClient();
        final String prefix = baseUrl.endsWith( "/" ) ? baseUrl : baseUrl + "/";
        adminMcp = McpClient.sync( HttpClientStreamableHttpTransport.builder( prefix )
                        .endpoint( "wikantik-admin-mcp" ).connectTimeout( Duration.ofSeconds( 15 ) ).build() )
                .clientInfo( new McpSchema.Implementation( "wikantik-it-featured", "1.0.0" ) )
                .requestTimeout( Duration.ofSeconds( 30 ) )
                .initializationTimeout( Duration.ofSeconds( 30 ) )
                .build();
        adminMcp.initialize();

        final HttpResponse< String > current = send( admin, "GET", "/admin/featured", null );
        assertEquals( 200, current.statusCode(), "read the current curation: " + current.body() );
        originalConfig = JsonParser.parseString( current.body() ).getAsJsonObject().getAsJsonObject( "config" );

        putPage( PAGE_A, pageText( PAGE_A, "Alpha summary for the Featured IT.", "Alpha body." ) );
        putPage( PAGE_B, pageText( PAGE_B, "Beta summary for the Featured IT.", "Beta body." ) );
        putPage( PLUGIN_PAGE, "# Featured list\n\n[{FeaturedPages}]\n" );
    }

    @AfterAll
    static void tearDown() {
        try {
            send( admin, "PUT", "/admin/featured", GSON.toJson( originalConfig ) );
        } catch ( final Exception e ) {
            System.err.println( "FeaturedPagesIT.tearDown: best-effort curation restore failed - " + e );
        }
        for ( final String page : List.of( PAGE_A, PAGE_B, PLUGIN_PAGE ) ) {
            try {
                send( admin, "DELETE", "/api/pages/" + page, null );
            } catch ( final Exception e ) {
                System.err.println( "FeaturedPagesIT.tearDown: best-effort delete of " + page + " failed - " + e );
            }
        }
        if ( adminMcp != null ) {
            adminMcp.close();
        }
    }

    /** Each test starts from the same two-page curated list and un-restricted pages. */
    @BeforeEach
    void freshCuration() throws Exception {
        putPage( PAGE_A, pageText( PAGE_A, "Alpha summary for the Featured IT.", "Alpha body." ) );
        curate( List.of( entry( PAGE_A ), entry( PAGE_B ) ) );
    }

    private static String pageText( final String name, final String summary, final String body ) {
        return "---\nsummary: " + summary + "\n---\n# " + name + "\n\n" + body + "\n";
    }

    private static void putPage( final String name, final String text ) throws Exception {
        final HttpResponse< String > r = send( admin, "PUT", "/api/pages/" + name, GSON.toJson( Map.of( "content", text ) ) );
        assertEquals( 200, r.statusCode(), "save " + name + ": " + r.body() );
    }

    private static Map< String, Object > entry( final String slug ) {
        return Map.of( "slug", slug );
    }

    private static JsonObject curate( final List< Map< String, Object > > curated ) throws Exception {
        final HttpResponse< String > r = send( admin, "PUT", "/admin/featured",
                GSON.toJson( Map.of( "source", "curated", "curated", curated ) ) );
        assertEquals( 200, r.statusCode(), "PUT /admin/featured: " + r.body() );
        return JsonParser.parseString( r.body() ).getAsJsonObject();
    }

    private static List< String > featuredSlugs() throws Exception {
        final HttpResponse< String > r = send( anon, "GET", "/api/featured?max=50", null );
        assertEquals( 200, r.statusCode(), "GET /api/featured: " + r.body() );
        final JsonObject json = JsonParser.parseString( r.body() ).getAsJsonObject();
        final List< String > slugs = new ArrayList<>();
        for ( final JsonElement p : json.getAsJsonArray( "pages" ) ) {
            slugs.add( p.getAsJsonObject().get( "slug" ).getAsString() );
        }
        assertEquals( slugs.size(), json.get( "count" ).getAsInt(), "count matches pages: " + r.body() );
        return slugs;
    }

    private static String renderedHtml( final String page ) throws Exception {
        final HttpResponse< String > r = send( anon, "GET", "/api/pages/" + page + "?render=true", null );
        assertEquals( 200, r.statusCode(), "render " + page + ": " + r.body() );
        return JsonParser.parseString( r.body() ).getAsJsonObject().get( "contentHtml" ).getAsString();
    }

    private static HttpResponse< String > shell( final String page, final String ifNoneMatch ) throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder( URI.create( baseUrl + "/wiki/" + page ) ).GET();
        if ( ifNoneMatch != null ) {
            b.header( "If-None-Match", ifNoneMatch );
        }
        return anon.send( b.build(), HttpResponse.BodyHandlers.ofString() );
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

    private static String toolText( final McpSchema.CallToolResult result ) {
        return result.content().get( 0 ) instanceof McpSchema.TextContent tc ? tc.text() : "";
    }

    @Test
    void aCuratedListReachesApiFeaturedAndThePage() throws Exception {
        assertEquals( List.of( PAGE_A, PAGE_B ), featuredSlugs(), "curated order is the API order" );

        final String html = renderedHtml( PLUGIN_PAGE );
        assertTrue( html.contains( "class=\"featured-pages\"" ), "plugin list renders: " + html );
        final int a = html.indexOf( PAGE_A );
        final int b = html.indexOf( PAGE_B );
        assertTrue( a >= 0 && b > a, "both links render, in curated order: " + html );
        assertTrue( html.contains( "Alpha summary for the Featured IT." ), "summary renders: " + html );
    }

    @Test
    void aCuratedTitleOverrideCannotInjectMarkdownOrPluginSyntax() throws Exception {
        curate( List.of( Map.of( "slug", PAGE_A, "title", HOSTILE_TITLE ), entry( PAGE_B ) ) );

        final String html = renderedHtml( PLUGIN_PAGE );
        assertTrue( html.contains( HOSTILE_TITLE ), "the title shows as literal text: " + html );
        assertFalse( html.contains( "<em>z</em>" ), "no emphasis made from the title: " + html );
        assertFalse( html.contains( "href=\"Y\"" ) || html.contains( ">x</a>" ), "no link made from the title: " + html );
        assertFalse( html.contains( "class=\"error\"" ), "no plugin error from the title: " + html );
    }

    @Test
    void aCurationChangeChangesTheAnonymousEtagOfThePluginPage() throws Exception {
        final HttpResponse< String > first = shell( PLUGIN_PAGE, null );
        assertEquals( 200, first.statusCode() );
        final String etag = first.headers().firstValue( "ETag" ).orElseThrow();
        assertEquals( 304, shell( PLUGIN_PAGE, etag ).statusCode(), "an unchanged curation still answers 304" );

        curate( List.of( entry( PAGE_B ), entry( PAGE_A ) ) );

        final HttpResponse< String > second = shell( PLUGIN_PAGE, etag );
        assertEquals( 200, second.statusCode(), "the old ETag no longer matches" );
        assertNotEquals( etag, second.headers().firstValue( "ETag" ).orElseThrow() );
    }

    @Test
    void aCuratedPageMadePrivateLeavesTheList() throws Exception {
        assertTrue( featuredSlugs().contains( PAGE_A ) );
        putPage( PAGE_A, "[{ALLOW view Admin}]\n\n" + pageText( PAGE_A, "Alpha summary for the Featured IT.", "Alpha body." ) );

        final List< String > slugs = featuredSlugs();
        assertFalse( slugs.contains( PAGE_A ), "a page the anonymous reader cannot view is not featured: " + slugs );
        assertTrue( slugs.contains( PAGE_B ), "the other curated page stays: " + slugs );
    }

    @Test
    void nonAdminCannotCurate() throws Exception {
        final HttpResponse< String > put = send( nonAdmin, "PUT", "/admin/featured",
                GSON.toJson( Map.of( "source", "curated", "curated", List.of( entry( PAGE_B ) ) ) ) );
        assertEquals( 403, put.statusCode(), "non-admin PUT: " + put.body() );
        assertEquals( List.of( PAGE_A, PAGE_B ), featuredSlugs(), "the list is unchanged" );
    }

    @Test
    void mcpSetAndGetRoundTrip() throws Exception {
        final McpSchema.CallToolResult set = adminMcp.callTool( new McpSchema.CallToolRequest( "set_featured_curation",
                Map.of( "source", "curated", "curated", List.of( entry( PAGE_B ), entry( PAGE_A ) ) ) ) );
        assertFalse( Boolean.TRUE.equals( set.isError() ), "set_featured_curation: " + toolText( set ) );

        final McpSchema.CallToolResult get = adminMcp.callTool( new McpSchema.CallToolRequest( "get_featured_curation", Map.of() ) );
        assertFalse( Boolean.TRUE.equals( get.isError() ), "get_featured_curation: " + toolText( get ) );
        final JsonArray curated = JsonParser.parseString( toolText( get ) ).getAsJsonObject()
                .getAsJsonObject( "config" ).getAsJsonArray( "curated" );
        assertEquals( 2, curated.size(), "two curated entries: " + toolText( get ) );

        assertEquals( List.of( PAGE_B, PAGE_A ), featuredSlugs(), "the MCP-set order reaches the public list" );
        final JsonObject adminView = JsonParser.parseString( send( admin, "GET", "/admin/featured", null ).body() )
                .getAsJsonObject().getAsJsonObject( "config" );
        assertEquals( adminView.getAsJsonArray( "curated" ).get( 0 ).getAsJsonObject().get( "id" ),
                curated.get( 0 ).getAsJsonObject().get( "id" ), "MCP and /admin/featured agree on the stored list" );
    }
}
