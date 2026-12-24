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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestEngine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Asks every URL pattern of the surface inventory with every method, and with the paths that containers and frameworks
 * tend to treat differently (trailing slash, {@code ;} parameters, encoded characters, doubled slashes), and compares
 * status, headers and body with {@code http-contract.txt}.
 *
 * <p>The file was recorded while every endpoint was a servlet of its own (2.10.0). It is the contract that the way
 * endpoints are written must not show. After an <em>intended</em> change of an answer, run the test with
 * {@code -Dcontract.write=true} and review the difference.</p>
 */
class HttpContractTest {

    private static final Path CONTRACT = Path.of( "src", "test", "resources", "http-contract.txt" );
    private static final String ORIGIN = "https://app.example";
    private static final int SHOWN = 300;

    /** Written from an immutable map, whose order changes with every start of the JVM. */
    private static final Set< String > UNORDERED = Set.of( "/api/frontmatter-schema", "/api/capabilities", "/api/health",
            "/api/health/ready" );

    private record Request( String line, List< String > headers, byte[] body ) {
        @Override
        public String toString() {
            return line.replace( " HTTP/1.1", "" ) + ( headers.isEmpty() ? "" : " " + headers )
                    + ( body == null || body.length == 0 ? "" : " " + new String( body, StandardCharsets.UTF_8 ).replaceAll( "\\s+", " " ) );
        }
    }

    @TempDir
    static Path base;
    private static TestEngine engine;
    private static ServedWiki wiki;

    @BeforeAll
    static void start() throws Exception {
        engine = TestEngine.build( TestEngine.with( "wikantik.cors.allowedOrigins", ORIGIN ) );
        engine.saveText( "ContractPage", "Text of the page. See [Other](OtherPage)." );
        engine.saveText( "OtherPage", "Another page." );
        wiki = ServedWiki.start( base, engine, context -> { } );
    }

    @AfterAll
    static void stop() {
        wiki.close();
        engine.stop();
    }

    @Test
    void everyUrlAnswersEveryMethodAsRecorded() throws Exception {
        final Map< String, List< String > > requestsByAnswer = new LinkedHashMap<>();
        for ( final Request request : requests() ) {
            final RawHttp.Answer answer = RawHttp.send( wiki.port(), request.line(), request.headers(), request.body() );
            requestsByAnswer.computeIfAbsent( describe( request, answer ), a -> new ArrayList<>() ).add( request.toString() );
        }
        final StringBuilder recorded = new StringBuilder();
        requestsByAnswer.forEach( ( answer, requests ) -> {
            recorded.append( "== " ).append( answer ).append( '\n' );
            requests.forEach( r -> recorded.append( r ).append( '\n' ) );
        } );
        if ( Boolean.getBoolean( "contract.write" ) ) {
            Files.writeString( CONTRACT, recorded, StandardCharsets.UTF_8 );
        }
        final Map< String, String > expected = byRequest( Files.readAllLines( CONTRACT, StandardCharsets.UTF_8 ) );
        final Map< String, String > actual = byRequest( recorded.toString().lines().toList() );
        assertTrue( expected.size() > 2000, "the contract is incomplete: " + expected.size() );
        final List< String > differences = new ArrayList<>();
        final Set< String > all = new LinkedHashSet<>( expected.keySet() );
        all.addAll( actual.keySet() );
        for ( final String request : all ) {
            if ( !java.util.Objects.equals( expected.get( request ), actual.get( request ) ) ) {
                differences.add( request + "\n    was " + expected.get( request ) + "\n    is  " + actual.get( request ) );
            }
        }
        assertEquals( "", String.join( "\n", differences ), differences.size() + " of " + all.size() + " answers differ" );
    }

    private static Map< String, String > byRequest( final List< String > lines ) {
        final Map< String, String > out = new LinkedHashMap<>();
        String answer = null;
        for ( final String line : lines ) {
            if ( line.startsWith( "== " ) ) {
                answer = line.substring( 3 );
            } else {
                out.put( line, answer );
            }
        }
        return out;
    }

    // ---- requests

    private static List< Request > requests() throws IOException {
        final List< Request > out = new ArrayList<>();
        for ( final ContainerSurface.Servlet servlet : ContainerSurface.read( ContainerSurface.INVENTORY ).servlets() ) {
            for ( final String pattern : servlet.patterns() ) {
                if ( pattern.startsWith( "/sso/" ) ) {
                    continue; // has tests of its own, and talks to an identity provider
                }
                if ( pattern.endsWith( "/*" ) ) {
                    prefix( out, pattern.substring( 0, pattern.length() - 2 ) );
                } else {
                    exact( out, pattern );
                }
            }
        }
        return out;
    }

    private static void exact( final List< Request > out, final String path ) {
        for ( final String p : List.of( path, path + "/", path + "/x", path + ";v=1", path + "?q=x&limit=1" ) ) {
            get( out, p );
        }
        methods( out, path );
        methods( out, path + "/x" );
    }

    private static void prefix( final List< Request > out, final String path ) {
        for ( final String p : List.of( "", "/", "/ContractPage", "/ContractPage/", "/ContractPage/x", "/a%20b+c", "/Caf%C3%A9",
                "/x;v=1", ";v=1/x", "//x", "/./x", "/y/../x", "/%25x", "/a%3Bb%3Fc", "?q=x", "/a%2Fb", "/a%5Cb", "/a%0Ab" ) ) {
            get( out, path + p );
        }
        methods( out, path );
        methods( out, path + "/ContractPage" );
    }

    private static void get( final List< Request > out, final String path ) {
        out.add( new Request( "GET " + path + " HTTP/1.1", List.of(), null ) );
    }

    /** Every method but GET; nothing is created or deleted, because no request says what. */
    private static void methods( final List< Request > out, final String path ) {
        for ( final String method : List.of( "HEAD", "PATCH", "OPTIONS", "TRACE", "FOO", "get" ) ) {
            out.add( new Request( method + " " + path + " HTTP/1.1", List.of(), null ) );
        }
        for ( final String method : List.of( "POST", "PUT", "DELETE" ) ) {
            out.add( new Request( method + " " + path + " HTTP/1.1", List.of(), new byte[ 0 ] ) );
        }
        out.add( new Request( "POST " + path + " HTTP/1.1", List.of( "Content-Type: application/json" ),
                "[broken".getBytes( StandardCharsets.UTF_8 ) ) );
        out.add( new Request( "PUT " + path + " HTTP/1.0", List.of(), new byte[ 0 ] ) );
        out.add( new Request( "GET " + path + " HTTP/1.1", List.of( "Origin: " + ORIGIN ), null ) );
        out.add( new Request( "OPTIONS " + path + " HTTP/1.1", List.of( "Origin: " + ORIGIN,
                "Access-Control-Request-Method: POST", "Access-Control-Request-Headers: content-type" ), null ) );
        out.add( new Request( "OPTIONS " + path + " HTTP/1.1", List.of( "Origin: https://other.example",
                "Access-Control-Request-Method: DELETE" ), null ) );
    }

    // ---- answers

    /** The answer on one line, without what differs from run to run; a long body is cut and followed by its digest. */
    private static String describe( final Request request, final RawHttp.Answer answer ) throws Exception {
        final List< String > headers = answer.headers().stream()
                .filter( h -> !h.startsWith( "Date: " ) && !h.equals( "Connection: close" ) )
                .map( HttpContractTest::stable ).toList();
        final boolean unordered = UNORDERED.contains( request.line().split( "[ ;?]" )[ 1 ] ) && answer.body().startsWith( "{" );
        final String body = stable( unordered ? sorted( JsonParser.parseString( answer.body() ) ).toString() : answer.body() );
        final String flat = body.replace( "\\", "\\\\" ).replace( "\r", "\\r" ).replace( "\n", "\\n" );
        final String digest = HexFormat.of().formatHex(
                MessageDigest.getInstance( "SHA-256" ).digest( body.getBytes( StandardCharsets.UTF_8 ) ), 0, 8 );
        return answer.status() + " " + headers + " "
                + ( flat.length() > SHOWN ? flat.substring( 0, SHOWN ) + "... " + digest : flat );
    }

    private static JsonElement sorted( final JsonElement json ) {
        if ( json.isJsonArray() ) {
            final JsonArray out = new JsonArray();
            json.getAsJsonArray().forEach( e -> out.add( sorted( e ) ) );
            return out;
        }
        if ( json.isJsonObject() ) {
            final JsonObject out = new JsonObject();
            json.getAsJsonObject().keySet().stream().sorted().forEach( k -> out.add( k, sorted( json.getAsJsonObject().get( k ) ) ) );
            return out;
        }
        return json;
    }

    private static String stable( final String text ) {
        return text.replaceAll( "\\d{4}-\\d\\d-\\d\\d[T ]\\d\\d:\\d\\d(:\\d\\d(\\.\\d+)?)?(Z|[+-]\\d\\d:?\\d\\d)?", "<date>" )
                .replaceAll( "(Mon|Tue|Wed|Thu|Fri|Sat|Sun), \\d\\d \\w{3} \\d{4} \\d\\d:\\d\\d:\\d\\d GMT", "<date>" )
                .replaceAll( "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<id>" )
                .replaceAll( "JSESSIONID=[0-9A-F]+", "JSESSIONID=<id>" )
                .replaceAll( "<lastmod>[^<]*", "<lastmod><date>" );
    }
}
