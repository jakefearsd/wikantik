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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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

    @BeforeAll
    static void startOneNode() throws Exception {
        client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build();
        ha = TwoNodeHarness.fromSystemProperties();
        ha.start( BLUE, Map.of( "wikantik.ha.mode", "single" ) );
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
