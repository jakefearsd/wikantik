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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the servlet container's own configuration contributes to the answers: the CSRF filter, the private cache rule, the default encoding, the {@code Allow} header. Losing any
 * of it breaks no other integration test, which a prototype of the Spring Boot move showed (2026-12-23).
 */
public class ContainerSurfaceIT {

    private static String baseUrl;
    private static HttpClient client;

    @BeforeAll
    static void setUp() {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build();
    }

    private static HttpRequest.Builder request( final String path ) {
        return HttpRequest.newBuilder( URI.create( baseUrl + path ) );
    }

    private static HttpResponse< String > send( final HttpRequest.Builder request ) throws Exception {
        return client.send( request.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static String header( final HttpResponse< String > response, final String name ) {
        return String.join( ", ", response.headers().allValues( name ) );
    }

    @Test
    void aFormPostWithoutTheCsrfTokenIsRefused() throws Exception {
        final HttpResponse< String > response = send( request( "/robots.txt" )
                .header( "Content-Type", "application/x-www-form-urlencoded" )
                .POST( HttpRequest.BodyPublishers.ofString( "a=b" ) ) );
        assertEquals( 302, response.statusCode(), "a form post without the CSRF token must be turned away" );
        assertEquals( "/error/Forbidden.html", URI.create( header( response, "Location" ) ).getPath() );
    }

    @Test
    void aCrossOriginApiPostIsRefused() throws Exception {
        final HttpResponse< String > response = send( request( "/api/auth/login" )
                .header( "Content-Type", "application/json" ).header( "Origin", "https://evil.example" )
                .POST( HttpRequest.BodyPublishers.ofString( "{}" ) ) );
        assertEquals( 403, response.statusCode(), "a post from another site's page must be refused: " + response.body() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/robots.txt", "/api/pages/Main", "/wiki/Main", "/nosuch" } )
    void answersArePrivateToTheReader( final String path ) throws Exception {
        assertTrue( header( send( request( path ) ), "Cache-Control" ).contains( "private" ),
                path + " must tell shared caches not to keep it" );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/tools/openapi.json", "/scim/v2/Users" } )
    void toolsAndScimAnswerInUtf8( final String path ) throws Exception {
        final HttpResponse< String > response = send( request( path ) );
        assertTrue( header( response, "Content-Type" ).toUpperCase( java.util.Locale.ROOT ).endsWith( "CHARSET=UTF-8" ),
                path + " answered " + response.statusCode() + " as " + header( response, "Content-Type" ) );
    }

    @Test
    void aWrongMethodNamesTheAllowedOnes() throws Exception {
        final HttpResponse< String > response = send( request( "/api/health/drain" ) );
        assertEquals( 405, response.statusCode() );
        assertTrue( header( response, "Allow" ).contains( "POST" ), "Allow was: " + header( response, "Allow" ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/WEB-INF/wikantik.policy", "/WEB-INF/", "/META-INF/MANIFEST.MF" } )
    void theApplicationsOwnFilesAreNotServed( final String path ) throws Exception {
        assertEquals( 404, send( request( path ) ).statusCode(), path );
    }
}
