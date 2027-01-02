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
package com.wikantik.war;

import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The container's own settings, on the application's Tomcat without the wiki in it. */
class WikiContainerTest {

    private static final String HEADER = "wikantik.proxy.remoteIpHeader";
    private static final String PROXY = "wikantik.proxy.address";

    @TempDir
    static Path base;
    private static BareContainer container;
    private static HttpClient client;

    @BeforeAll
    static void start() {
        System.setProperty( HEADER, "X-Forwarded-For" );
        try {
            container = BareContainer.start( base );
        } finally {
            System.clearProperty( HEADER );
        }
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    static void stop() {
        client.close();
        container.close();
    }

    private static HttpResponse< String > send( final BareContainer to, final String method, final String path, final String... headers )
            throws Exception {
        final HttpRequest.Builder request = HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + to.port() + path ) )
                .method( method, HttpRequest.BodyPublishers.noBody() );
        for ( int i = 0; i < headers.length; i += 2 ) {
            request.header( headers[ i ], headers[ i + 1 ] );
        }
        return client.send( request.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static HttpResponse< String > get( final String path, final String... headers ) throws Exception {
        return send( container, "GET", path, headers );
    }

    @Test
    void textIsUtf8InBothDirections() throws Exception {
        final HttpResponse< String > r = get( "/probe" );
        assertTrue( r.body().endsWith( " UTF-8" ), r.body() );
        assertEquals( "text/plain;charset=UTF-8", r.headers().firstValue( "Content-Type" ).orElse( "" ) );
    }

    @Test
    void answersArePrivateToTheReader() throws Exception {
        for ( final String path : List.of( "/probe", "/robots.txt" ) ) {
            assertEquals( List.of( "private" ), get( path ).headers().allValues( "Cache-Control" ), path );
        }
    }

    @Test
    void theProxysHeadersNameTheReadersAddressAndScheme() throws Exception {
        final HttpResponse< String > r = get( "/probe", "X-Forwarded-For", "203.0.113.9", "X-Forwarded-Proto", "https" );
        assertTrue( r.body().startsWith( "203.0.113.9 https " ), r.body() );
        final String session = r.headers().allValues( "Set-Cookie" ).stream().filter( c -> c.startsWith( "JSESSIONID=" ) )
                .findFirst().orElseThrow();
        assertTrue( session.contains( "Secure" ), session );
    }

    @Test
    void withoutTheSettingNoProxyHeaderIsBelieved( @TempDir final Path other ) throws Exception {
        try ( BareContainer plain = BareContainer.start( other ) ) {
            final String seen = send( plain, "GET", "/probe", "X-Forwarded-For", "203.0.113.9", "X-Forwarded-Proto", "https" ).body();
            assertTrue( seen.startsWith( "127.0.0.1 http " ), seen );
        }
    }

    /** @return the address and scheme the wiki sees for a request that says it was forwarded */
    private static String seenWithProxy( final Path other, final String proxy ) throws Exception {
        System.setProperty( HEADER, "CF-Connecting-IP" );
        System.setProperty( PROXY, proxy );
        try ( BareContainer behind = BareContainer.start( other ) ) {
            return send( behind, "GET", "/probe", "CF-Connecting-IP", "203.0.113.9", "X-Forwarded-Proto", "https" ).body();
        } finally {
            System.clearProperty( HEADER );
            System.clearProperty( PROXY );
        }
    }

    /** ICL-05: with the proxy named, a caller beside it on the private network cannot name its own address. */
    @Test
    void onlyTheNamedProxyIsBelieved( @TempDir final Path other ) throws Exception {
        assertTrue( seenWithProxy( other.resolve( "a" ), "192.0.2.1" ).startsWith( "127.0.0.1 http unknown-forwarder " ), "another host is the proxy" );
        assertTrue( seenWithProxy( other.resolve( "b" ), "no-such-host.invalid" ).startsWith( "127.0.0.1 http unknown-forwarder " ), "the proxy is not found" );
        assertTrue( seenWithProxy( other.resolve( "c" ), "192.0.2.1, localhost" ).startsWith( "203.0.113.9 https UTF-8" ), "a host name, in a list" );
    }

    @Test
    void everyCookieIsLaxAndTheSessionsIsHttpOnly() throws Exception {
        final List< String > cookies = get( "/probe" ).headers().allValues( "Set-Cookie" );
        assertEquals( 2, cookies.size(), cookies.toString() );
        cookies.forEach( c -> assertTrue( c.contains( "SameSite=Lax" ), c ) );
        final String session = cookies.stream().filter( c -> c.startsWith( "JSESSIONID=" ) ).findFirst().orElseThrow();
        assertTrue( session.contains( "HttpOnly" ) && !session.contains( "Secure" ), session );
    }

    @Test
    void traceIsRefused() throws Exception {
        assertEquals( 405, send( container, "TRACE", "/robots.txt" ).statusCode() );
    }

    @Test
    void tomcatsOwnErrorPageNamesNoVersion() throws Exception {
        final String raw;
        try ( Socket socket = new Socket( "127.0.0.1", container.port() ) ) {
            socket.setSoTimeout( 5000 );
            socket.getOutputStream().write( "GET /%zz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".getBytes( StandardCharsets.US_ASCII ) );
            raw = new String( socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8 );
        }
        assertTrue( raw.startsWith( "HTTP/1.1 400" ), raw );
        final String missing = get( "/nosuch" ).body();
        for ( final String page : List.of( raw, missing ) ) {
            assertFalse( page.contains( "Tomcat" ) || page.contains( "org.apache" ), page );
        }
    }

    @Test
    void staticFilesAreServedAndTheFrontPageIsIndexHtml() throws Exception {
        final HttpResponse< String > robots = get( "/robots.txt" );
        assertEquals( 200, robots.statusCode() );
        assertTrue( robots.headers().firstValue( "ETag" ).isPresent() );
        assertEquals( 404, get( "/WEB-INF/" ).statusCode() );
        assertEquals( 404, get( "/images/" ).statusCode(), "folders are not listed" );
        assertArrayEquals( new String[] { "index.html" }, container.context().findWelcomeFiles() );
    }

    /** Attachments are sent with these types. */
    @Test
    void fileTypesAreTomcatsOwn() {
        final StandardContext expected = new StandardContext();
        Tomcat.addDefaultMimeTypeMappings( expected );
        assertEquals( Stream.of( expected.findMimeMappings() ).sorted().toList(),
                Stream.of( container.context().findMimeMappings() ).sorted().toList() );
        for ( final String extension : expected.findMimeMappings() ) {
            assertEquals( expected.findMimeMapping( extension ), container.context().findMimeMapping( extension ), extension );
        }
    }

    @Test
    void theConnectorHasTheWikisLimitsAndOtherwiseTomcatsOwn() {
        final Connector ours = container.connector();
        final AbstractHttp11Protocol< ? > http = ( AbstractHttp11Protocol< ? > ) ours.getProtocolHandler();
        assertEquals( 400, http.getMaxThreads() );
        assertEquals( 200, http.getAcceptCount() );
        assertEquals( 20_000, http.getConnectionTimeout() );
        assertFalse( ours.getAllowTrace() );
        assertFalse( ours.getXpoweredBy() );

        final Connector stock = new Connector( "HTTP/1.1" );
        final AbstractHttp11Protocol< ? > stockHttp = ( AbstractHttp11Protocol< ? > ) stock.getProtocolHandler();
        assertEquals( stock.getMaxParameterCount(), ours.getMaxParameterCount(), "parameters" );
        assertEquals( stock.getMaxPostSize(), ours.getMaxPostSize(), "form size" );
        assertEquals( stock.getMaxPartCount(), ours.getMaxPartCount(), "upload parts" );
        assertEquals( stock.getMaxPartHeaderSize(), ours.getMaxPartHeaderSize(), "upload part headers" );
        assertEquals( stock.getMaxSavePostSize(), ours.getMaxSavePostSize(), "saved post" );
        assertEquals( stock.getURIEncoding(), ours.getURIEncoding(), "URI encoding" );
        assertEquals( stockHttp.getMaxConnections(), http.getMaxConnections(), "connections" );
        assertEquals( stockHttp.getMinSpareThreads(), http.getMinSpareThreads(), "spare threads" );
        assertEquals( 100, http.getMaxKeepAliveRequests(), "requests per connection; an unbound connector answers 1" );
        assertEquals( stockHttp.getMaxHttpRequestHeaderSize(), http.getMaxHttpRequestHeaderSize(), "request headers" );
        assertEquals( stockHttp.getMaxHttpResponseHeaderSize(), http.getMaxHttpResponseHeaderSize(), "response headers" );
        assertEquals( stockHttp.getMaxSwallowSize(), http.getMaxSwallowSize(), "refused bodies" );
        assertNull( http.getServer(), "no Server header" );
    }

    @Test
    void theAccessLogHasTheReadersAddress( @TempDir final Path other ) throws Exception {
        System.setProperty( HEADER, "X-Forwarded-For" );
        try ( BareContainer logged = BareContainer.start( other ) ) {
            send( logged, "GET", "/robots.txt?a=1", "X-Forwarded-For", "203.0.113.9", "CF-IPCountry", "NL", "User-Agent", "probe" );
        } finally {
            System.clearProperty( HEADER );
        }
        final List< Path > files = files( other.resolve( "logs" ) );
        assertEquals( 1, files.size(), files.toString() );
        assertTrue( files.get( 0 ).getFileName().toString().matches( "access\\.\\d{4}-\\d\\d-\\d\\d\\.log" ), files.toString() );
        final String line = Files.readAllLines( files.get( 0 ) ).get( 0 ); // the drain at the stop is logged after it
        assertTrue( line.matches( "203\\.0\\.113\\.9 - - \\[[^]]+] \"GET /robots\\.txt\\?a=1 HTTP/1\\.1\" 200 \\d+ \\d+ NL \"probe\"" ), line );
    }

    private static List< Path > files( final Path folder ) throws IOException {
        try ( Stream< Path > found = Files.list( folder ) ) {
            return found.toList();
        }
    }

    @Test
    void aStopLetsARunningRequestFinish( @TempDir final Path other ) throws Exception {
        final CompletableFuture< String > answer;
        try ( BareContainer stopping = BareContainer.start( other ) ) {
            answer = stopping.slow( 1000 );
        }
        assertEquals( "done", answer.get( 5, TimeUnit.SECONDS ) );
    }

    /** Compose kills a container 30 s after the stop begins, and the hand-over before this may take 25 of them. */
    @Test
    void aStopDoesNotWaitLongForAnOpenLongPoll( @TempDir final Path other ) throws Exception {
        final BareContainer stopping = BareContainer.start( other );
        final CompletableFuture< String > answer = stopping.slow( 60_000 );
        final long start = System.nanoTime();
        stopping.close();
        final long seconds = TimeUnit.NANOSECONDS.toSeconds( System.nanoTime() - start );
        assertTrue( seconds < 5, seconds + " s" );
        answer.cancel( true );
    }
}
