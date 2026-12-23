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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Asks every URL pattern of the surface inventory with every method, on the whole application with all its filters, and
 * compares status and headers, and the body of a refusal, with {@code http-contract.txt}, which was recorded while every
 * endpoint was a servlet of its own (2.10.0). {@code HttpContractTest} in wikantik-war does the same without the
 * filters and in more detail; here it is about what filters, container and endpoints answer together.
 *
 * <p>After an <em>intended</em> change of an answer, run it with {@code -Dcontract.write=true} and review the
 * difference.</p>
 */
public class HttpContractIT {

    private static final Path CONTRACT = Path.of( "src", "test", "resources", "http-contract.txt" );
    private static final Path INVENTORY = Path.of( "..", "..", "wikantik-war", "src", "main", "surface", "container-surface.json" );
    private static final Set< String > SKIPPED = Set.of( "date", "content-length", "transfer-encoding", "connection",
            "keep-alive", "x-request-id", "x-correlation-id", "traceparent", "last-modified" );
    private static final String ADMIN = "Basic " + Base64.getEncoder().encodeToString(
            "janne:myP@5sw0rd".getBytes( StandardCharsets.UTF_8 ) );

    private final HttpClient client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build();

    @Test
    void everyUrlAnswersEveryMethodAsRecorded() throws Exception {
        final Map< String, List< String > > requestsByAnswer = new LinkedHashMap<>();
        for ( final String path : paths() ) {
            for ( final String method : List.of( "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "FOO" ) ) {
                requestsByAnswer.computeIfAbsent( ask( method, path, null ), a -> new ArrayList<>() ).add( method + " " + path );
            }
            // As an administrator only what cannot change the wiki the other tests use.
            for ( final String method : List.of( "GET", "HEAD", "PATCH", "OPTIONS", "FOO" ) ) {
                requestsByAnswer.computeIfAbsent( ask( method, path, ADMIN ), a -> new ArrayList<>() )
                        .add( method + " " + path + " (administrator)" );
            }
        }
        final StringBuilder recorded = new StringBuilder();
        requestsByAnswer.forEach( ( answer, requests ) -> {
            recorded.append( "== " ).append( answer ).append( '\n' );
            requests.forEach( r -> recorded.append( r ).append( '\n' ) );
        } );
        if ( Boolean.getBoolean( "contract.write" ) ) {
            Files.createDirectories( CONTRACT.getParent() );
            Files.writeString( CONTRACT, recorded, StandardCharsets.UTF_8 );
        }
        final Map< String, String > expected = byRequest( Files.readAllLines( CONTRACT, StandardCharsets.UTF_8 ) );
        final Map< String, String > actual = byRequest( recorded.toString().lines().toList() );
        assertTrue( expected.size() > 2000, "the contract is incomplete: " + expected.size() );
        final Set< String > all = new LinkedHashSet<>( expected.keySet() );
        all.addAll( actual.keySet() );
        final List< String > differences = all.stream().filter( r -> !Objects.equals( expected.get( r ), actual.get( r ) ) )
                .map( r -> r + "\n    was " + expected.get( r ) + "\n    is  " + actual.get( r ) ).toList();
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

    /** Each pattern itself and one path below it. */
    private static Set< String > paths() throws IOException {
        final Set< String > out = new LinkedHashSet<>();
        final JsonObject inventory = JsonParser.parseString( Files.readString( INVENTORY, StandardCharsets.UTF_8 ) ).getAsJsonObject();
        for ( final JsonElement servlet : inventory.getAsJsonArray( "servlets" ) ) {
            for ( final JsonElement pattern : servlet.getAsJsonObject().getAsJsonArray( "patterns" ) ) {
                final String path = pattern.getAsString().replaceAll( "/\\*$", "" );
                if ( !path.startsWith( "/sso/" ) ) { // tests of their own, against an identity provider
                    out.add( path );
                    out.add( path + "/ContractPage" );
                }
            }
        }
        return out;
    }

    /** The answer on one line, without what differs from run to run; asked again when the rate limit was hit. */
    private String ask( final String method, final String path, final String authorization ) throws Exception {
        while ( true ) {
            final HttpRequest.Builder request = HttpRequest.newBuilder( URI.create( ItHttp.baseUrl() + path ) )
                    .method( method, HttpRequest.BodyPublishers.noBody() );
            if ( authorization != null ) {
                request.header( "Authorization", authorization );
            }
            final HttpResponse< String > response = client.send( request.build(), HttpResponse.BodyHandlers.ofString() );
            if ( response.statusCode() == 429 ) {
                Thread.sleep( 200 );
                continue;
            }
            return describe( response );
        }
    }

    private static String describe( final HttpResponse< String > response ) {
        final Map< String, List< String > > headers = new TreeMap<>();
        response.headers().map().forEach( ( name, values ) -> {
            final String key = name.toLowerCase( Locale.ROOT );
            if ( !SKIPPED.contains( key ) ) {
                headers.put( key, values.stream().map( v -> stable( key, v ) ).toList() );
            }
        } );
        // What a refusal says does not depend on the pages other tests have made.
        final String body = response.statusCode() >= 400 && response.body().length() < 400
                ? stable( "", response.body() ).replaceAll( "\\s+", " " ) : "";
        return response.statusCode() + " " + headers + " " + body;
    }

    private static String stable( final String header, final String value ) {
        return switch ( header ) {
            case "etag" -> value.replaceAll( "\"[^\"]*\"", "\"#\"" );
            case "x-build-version" -> "<build>";
            case "content-security-policy" -> "<policy>"; // long, and SecurityHeadersIT reads it
            case "set-cookie" -> value.replaceAll( "^([^=;]+=)[^;\"]+", "$1*" );
            case "content-disposition" -> value.replaceAll( "\\d{8}-\\d{4}", "<date>" );
            default -> value.replaceAll( "\\d{4}-\\d\\d-\\d\\d[T ]\\d\\d:\\d\\d(:\\d\\d(\\.\\d+)?)?(Z|[+-]\\d\\d:?\\d\\d)?", "<date>" )
                    .replaceAll( "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<id>" )
                    .replaceAll( ":\\d{5}(?=/)", ":<port>" );
        };
    }
}
