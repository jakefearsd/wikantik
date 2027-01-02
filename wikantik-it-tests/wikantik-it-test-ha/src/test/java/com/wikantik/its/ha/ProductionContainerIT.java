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
package com.wikantik.its.ha;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.wikantik.its.ha.TwoNodeHarness.BLUE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the production container configuration ({@code wikantik.proxy.remoteIpHeader}, which makes
 * {@code WikiContainer} add the client-address valve) does to a request that came through a proxy. Only this module runs it:
 * the other modules' wikis have no such valve, so there an outside address is never seen. One node, outside lease mode; it leaves the lease row alone.
 */
class ProductionContainerIT {

    private static final String OUTSIDE = "203.0.113.9";
    private static final Duration BOOT = Duration.ofSeconds( 60 );

    private static TwoNodeHarness ha;
    private static HttpClient client;
    private static TokenIssuer issuer;

    @BeforeAll
    static void startOneNode() throws Exception {
        client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build();
        ha = TwoNodeHarness.fromSystemProperties();
        issuer = new TokenIssuer();
        ha.start( BLUE, Map.of( "wikantik.ha.mode", "single", "wikantik.proxy.address", "localhost",
                "wikantik.use.external.logconfig", "true", "log4j2.configurationFile", System.getProperty( "it.ha.ecsLog" ),
                "wikantik.serviceTokens.issuer", TokenIssuer.NAME, "wikantik.serviceTokens.keysUri", issuer.keysUri(),
                "wikantik.access.privateClusters", "program-it" ) );
        final long deadline = System.nanoTime() + BOOT.toNanos();
        while ( ha.readyStatus( BLUE ) != 200 ) {
            assertTrue( System.nanoTime() < deadline, "the node is not ready after " + BOOT + ", see " + ha.log( BLUE ) );
            Thread.sleep( 250 );
        }
    }

    @AfterAll
    static void stopNode() {
        if ( ha != null ) {
            ha.close();
        }
        if ( issuer != null ) {
            issuer.close();
        }
    }

    private static HttpResponse< String > get( final String path, final String... headers ) throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + ha.port( BLUE ) + path ) );
        if ( headers.length > 0 ) {
            b.headers( headers );
        }
        return client.send( b.build(), HttpResponse.BodyHandlers.ofString() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/metrics", "/api/health", "/api/health/ready" } )
    void internalEndpointsRefuseAnOutsideClient( final String path ) throws Exception {
        assertEquals( 200, get( path ).statusCode(), path + " from inside" );
        assertEquals( 403, get( path, "X-Forwarded-For", OUTSIDE ).statusCode(), path + " for a client outside" );
    }

    @Test
    void aForwardedHttpsRequestGetsASecureSessionCookie() throws Exception {
        final String plain = sessionCookie( get( "/attach/Main/none.png" ) );
        final String https = sessionCookie( get( "/attach/Main/none.png", "X-Forwarded-For", OUTSIDE, "X-Forwarded-Proto", "https" ) );
        assertFalse( plain.contains( "; Secure" ), plain );
        assertTrue( https.contains( "; Secure" ), https );
        assertTrue( https.contains( "; HttpOnly" ) && https.contains( "; SameSite=Lax" ), https );
    }

    @Test
    void aForwardedHttpsRequestGetsHttpsLinks() throws Exception {
        final HttpResponse< String > saved = ha.send( BLUE, "PUT", "/api/pages/ForwardedSchemeIT", "{\"content\":\"A page.\"}" );
        assertTrue( saved.statusCode() / 100 == 2, saved.statusCode() + " " + saved.body() );
        final String page = get( "/wiki/ForwardedSchemeIT", "X-Forwarded-For", OUTSIDE, "X-Forwarded-Proto", "https" ).body();
        assertTrue( page.contains( "rel=\"canonical\" href=\"https://" ), "the canonical link must use the reader's scheme: "
                + page.lines().filter( l -> l.contains( "canonical" ) ).toList() );
    }

    /** Also proves that the operator's {@code wikantik-mcp.properties} wins over the one inside the application. */
    @ParameterizedTest
    @ValueSource( strings = { "/knowledge-mcp", "/wikantik-admin-mcp" } )
    void everyMcpEndpointRefusesAWrongKey( final String path ) throws Exception {
        final HttpResponse< String > answer = client.send( HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + ha.port( BLUE ) + path ) )
                .header( "Authorization", "Bearer wrong" ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" )
                .POST( HttpRequest.BodyPublishers.ofString( "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}" ) ).build(),
                HttpResponse.BodyHandlers.ofString() );
        assertEquals( 403, answer.statusCode(), path + ": " + answer.body() );
    }

    private static HttpResponse< String > mcp( final String endpoint, final String key, final String session, final String trace,
                                               final String message ) throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + ha.port( BLUE ) + endpoint ) )
                .header( "Authorization", "Bearer " + key ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).header( "traceparent", "00-" + trace + "-00f067aa0ba902b7-01" )
                .POST( HttpRequest.BodyPublishers.ofString( message ) );
        if ( session != null ) {
            b.header( "Mcp-Session-Id", session );
        }
        final HttpResponse< String > answer = client.send( b.build(), HttpResponse.BodyHandlers.ofString() );
        assertTrue( answer.statusCode() / 100 == 2, endpoint + ": " + answer.statusCode() + " " + answer.body() );
        return answer;
    }

    /** The one event of {@code action} that carries {@code trace}, as the plane receives it: a JSON object on one line. */
    private static JsonObject event( final String action, final String trace ) throws Exception {
        final long deadline = System.nanoTime() + Duration.ofSeconds( 10 ).toNanos();
        List< JsonObject > found = List.of();
        while ( found.isEmpty() && System.nanoTime() < deadline ) {
            found = ha.logSince( BLUE, 0 ).lines().filter( l -> l.startsWith( "{" ) && l.endsWith( "}" ) && l.contains( trace ) )
                    .map( l -> JsonParser.parseString( l ).getAsJsonObject() )
                    .filter( e -> e.has( "event.action" ) && action.equals( e.get( "event.action" ).getAsString() ) ).toList();
            Thread.sleep( 50 );
        }
        assertEquals( 1, found.size(), action + " with trace.id " + trace + ", see " + ha.log( BLUE ) );
        assertEquals( trace, found.get( 0 ).get( "trace.id" ).getAsString() );
        return found.get( 0 );
    }

    private static JsonObject newKey( final String label ) throws Exception {
        final String owner = System.getProperty( "it-wikantik.login.janne.username" );
        final HttpResponse< String > made = ha.send( BLUE, "POST", "/admin/apikeys",
                "{\"principalLogin\":\"" + owner + "\",\"label\":\"" + label + "\",\"scope\":\"all\"}" );
        assertEquals( 201, made.statusCode(), made.body() );
        return JsonParser.parseString( made.body() ).getAsJsonObject();
    }

    private static void assertNames( final JsonObject key, final JsonObject event ) {
        assertEquals( "agent", event.get( "caller.kind" ).getAsString(), event.toString() );
        assertEquals( key.get( "id" ).getAsString(), event.get( "caller.id" ).getAsString(), event.toString() );
        assertEquals( key.get( "label" ).getAsString(), event.get( "caller.name" ).getAsString(), event.toString() );
        assertEquals( key.get( "principalLogin" ).getAsString(), event.get( "caller.owner" ).getAsString(), event.toString() );
    }

    /** SA-114: the tool runs on another thread than the request; its event still has the request's trace and the key. */
    @ParameterizedTest
    @CsvSource( { "/knowledge-mcp, list_clusters, a", "/wikantik-admin-mcp, get_wiki_stats, b" } )
    void anMcpCallsEventHasTheCallersTraceAndNamesItsKey( final String endpoint, final String tool, final String digit ) throws Exception {
        final JsonObject key = newKey( "trace-it-" + digit );
        final String token = key.get( "token" ).getAsString();
        final String trace = digit.repeat( 32 );
        final String session = mcp( endpoint, token, null, "c".repeat( 32 ), "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                + "\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"it\",\"version\":\"1\"}}}" )
                .headers().firstValue( "Mcp-Session-Id" ).orElseThrow();
        mcp( endpoint, token, session, "c".repeat( 32 ), "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}" );
        mcp( endpoint, token, session, trace, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                + "\",\"arguments\":{}}}" );

        final JsonObject event = event( "mcp_tool_called", trace );
        assertEquals( tool, event.get( "mcp.tool" ).getAsString() );
        assertNames( key, event );
    }

    /** SA-127: a program's write is logged, whatever its answer; its reads are not. */
    @Test
    void aWriteWithAKeyIsLoggedByRouteAndAReadIsNot() throws Exception {
        final HttpResponse< String > saved = ha.send( BLUE, "PUT", "/api/pages/CallerIT", "{\"content\":\"A page.\"}" );
        assertTrue( saved.statusCode() / 100 == 2, saved.statusCode() + " " + saved.body() );
        final JsonObject key = newKey( "trace-it-d" );
        final String bearer = "Bearer " + key.get( "token" ).getAsString();
        final String read = "e".repeat( 32 );
        for ( final String path : List.of( "/tools/page/CallerIT", "/api/briefing?clusters=none" ) ) {
            assertEquals( 200, get( path, "Authorization", bearer, "traceparent", "00-" + read + "-00f067aa0ba902b7-01" ).statusCode(), path );
        }
        final String trace = "d".repeat( 32 );
        final int status = client.send( HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + ha.port( BLUE )
                        + "/api/attachments/CallerIT/none.txt" ) ).header( "Authorization", bearer )
                .header( "traceparent", "00-" + trace + "-00f067aa0ba902b7-01" ).DELETE().build(),
                HttpResponse.BodyHandlers.ofString() ).statusCode();

        final JsonObject event = event( "api_called", trace );
        assertEquals( "/api/attachments/{page}/{file}", event.get( "http.route" ).getAsString() );
        assertEquals( status, event.get( "http.response.status_code" ).getAsInt() );
        assertFalse( event.has( "url.path" ), event.toString() );
        assertNames( key, event );
        assertEquals( List.of(), ha.logSince( BLUE, 0 ).lines().filter( l -> l.contains( read ) && l.contains( "\"api_called\"" ) ).toList() );
    }

    /** SA-125: a program's access token counts on two reads, and its record here decides what it sees. */
    @Test
    void aProgramReadsWithItsAccessTokenWhatItsRecordAllows() throws Exception {
        final HttpResponse< String > saved = ha.send( BLUE, "PUT", "/api/pages/ProgramIT",
                "{\"content\":\"---\\ncluster: program-it\\n---\\nFor programs.\"}" );
        assertTrue( saved.statusCode() / 100 == 2, saved.statusCode() + " " + saved.body() );
        final String page = "/api/pages/ProgramIT";
        final String token = "Bearer " + issuer.token( "sub-it", 300 );
        assertEquals( 404, get( page ).statusCode(), "control: hidden from a guest" );
        assertEquals( 403, get( page, "Authorization", token ).statusCode(), "a good token without a record" );

        final HttpResponse< String > made = ha.send( BLUE, "POST", "/admin/apikeys", "{\"principalLogin\":\""
                + System.getProperty( "it-wikantik.login.janne.username" ) + "\",\"label\":\"svc-it\",\"scope\":\"mcp_agent\",\"subject\":\"sub-it\"}" );
        assertEquals( 201, made.statusCode(), made.body() );
        assertFalse( made.body().contains( "\"token\"" ), made.body() );

        final HttpResponse< String > read = get( page, "Authorization", token );
        assertEquals( 200, read.statusCode(), read.body() );
        assertTrue( read.body().contains( "For programs." ), read.body() );
        assertEquals( List.of( "private, no-store" ), read.headers().allValues( "Cache-Control" ) );
        assertEquals( List.of(), read.headers().allValues( "Set-Cookie" ), "a program gets no session" );
        assertEquals( 200, get( "/api/structure/pages", "Authorization", token ).statusCode() );
        for ( final String other : List.of( page + "/similar", "/api/history/ProgramIT", "/api/backlinks/ProgramIT" ) ) {
            final HttpResponse< String > guest = get( other );
            final HttpResponse< String > program = get( other, "Authorization", token );
            assertEquals( guest.statusCode() + " " + guest.body(), program.statusCode() + " " + program.body(),
                    "the token is nothing on " + other );
        }
        assertEquals( 404, get( "/api/history/ProgramIT", "Authorization", token ).statusCode(), "control: hidden from a guest" );
        assertEquals( 401, get( page, "Authorization", "Bearer " + issuer.token( "sub-it", -300 ) ).statusCode(), "an expired token" );
    }

    /** SA-125: a record limited to runbooks reads runbooks; any other page is not there, on its own or in the list. */
    @Test
    void aProgramLimitedToRunbooksSeesNothingElse() throws Exception {
        save( "RunbookIT", "---\\ntype: runbook\\nrunbook:\\n  when_to_use:\\n    - The disk is full.\\n  steps:\\n    - Look.\\n"
                + "    - Delete.\\n  pitfalls:\\n    - Deleting the wrong thing.\\n---\\nFree the disk." );
        save( "NoRunbookIT", "---\\ntype: article\\n---\\nNot for on call." );
        final HttpResponse< String > made = ha.send( BLUE, "POST", "/admin/apikeys", "{\"principalLogin\":\""
                + System.getProperty( "it-wikantik.login.janne.username" ) + "\",\"label\":\"svc-oncall-it\",\"scope\":\"mcp_read\","
                + "\"subject\":\"sub-oncall\",\"pageType\":\"runbook\"}" );
        assertEquals( 201, made.statusCode(), made.body() );
        assertTrue( made.body().contains( "\"pageType\"" ), made.body() );
        final String token = "Bearer " + issuer.token( "sub-oncall", 300 );

        final HttpResponse< String > read = get( "/api/pages/RunbookIT", "Authorization", token );
        assertEquals( 200, read.statusCode(), read.body() );
        assertTrue( read.body().contains( "Free the disk." ), read.body() );
        assertEquals( 200, get( "/api/pages/NoRunbookIT" ).statusCode(), "control: a guest reads it" );
        assertEquals( 404, get( "/api/pages/NoRunbookIT", "Authorization", token ).statusCode() );

        final long listedBy = System.nanoTime() + BOOT.toNanos();
        String list = "";
        while ( !list.contains( "\"RunbookIT\"" ) ) {   // the structural index follows a save
            assertTrue( System.nanoTime() < listedBy, "the runbook is not listed: " + list );
            final HttpResponse< String > answer = get( "/api/structure/pages?limit=1000", "Authorization", token );
            assertEquals( 200, answer.statusCode(), answer.body() );
            list = answer.body();
            Thread.sleep( 200 );
        }
        assertFalse( list.contains( "\"NoRunbookIT\"" ), list );
        assertTrue( java.util.regex.Pattern.compile( "\"type\"\\s*:\\s*\"([a-z]+)\"" ).matcher( list ).results()
                .allMatch( type -> "runbook".equals( type.group( 1 ) ) ), list );
    }

    private static void save( final String name, final String content ) throws Exception {
        final HttpResponse< String > saved = ha.send( BLUE, "PUT", "/api/pages/" + name, "{\"content\":\"" + content + "\"}" );
        assertTrue( saved.statusCode() / 100 == 2, saved.statusCode() + " " + saved.body() );
    }

    /** A malformed URL never reaches the application, so the container writes this answer itself. */
    @Test
    void theContainersOwnErrorPageNamesNoServerVersion() throws Exception {
        try ( java.net.Socket socket = new java.net.Socket( "127.0.0.1", ha.port( BLUE ) ) ) {
            socket.setSoTimeout( 5_000 );
            socket.getOutputStream().write( "GET /wiki/<x> HTTP/1.1\r\nHost: wiki.test\r\nConnection: close\r\n\r\n"
                    .getBytes( java.nio.charset.StandardCharsets.US_ASCII ) );
            final String answer = new String( socket.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8 );
            assertTrue( answer.startsWith( "HTTP/1.1 400" ), answer );
            assertFalse( answer.contains( "Tomcat" ) || answer.contains( "org.apache" ), answer );
        }
    }

    private static String sessionCookie( final HttpResponse< String > response ) {
        return response.headers().allValues( "Set-Cookie" ).stream().filter( c -> c.startsWith( "JSESSIONID=" ) )
                .findFirst().orElseThrow( () -> new AssertionError( "no session cookie: " + response.headers().map() ) );
    }
}
