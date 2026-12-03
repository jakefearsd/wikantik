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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Remember-me end to end against the database-backed store: the {@code WikantikUID} cookie alone (no
 * {@code JSESSIONID}) signs the reader in, and logout makes it worthless. The IT cascade sets
 * {@code wikantik.cookieAuthentication = true}.
 */
public class RememberMeIT {

    private static final Gson GSON = new Gson();
    private static final String ADMIN = "janne";
    private static final String ADMIN_PW = "myP@5sw0rd";

    private static String baseUrl;
    private static HttpClient client;

    @BeforeAll
    static void setUp() {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build();
    }

    /** Logs in and returns the {@code name=value} pair of the remember-me cookie the login issued. */
    private static String loginAndTakeRememberMeCookie() throws Exception {
        final HttpResponse< String > login = client.send( HttpRequest.newBuilder()
                .uri( URI.create( baseUrl + "/api/auth/login" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .POST( HttpRequest.BodyPublishers.ofString( GSON.toJson( Map.of( "username", ADMIN, "password", ADMIN_PW ) ) ) )
                .build(), HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, login.statusCode(), login.body() );
        for( final String setCookie : login.headers().allValues( "set-cookie" ) ) {
            if( setCookie.startsWith( "WikantikUID=" ) ) {
                final int semi = setCookie.indexOf( ';' );
                return semi < 0 ? setCookie : setCookie.substring( 0, semi );
            }
        }
        throw new AssertionError( "login issued no WikantikUID cookie: cookie authentication or the login_token store is not on" );
    }

    /** {@code GET /api/auth/user} carrying only {@code cookie} (never a JSESSIONID). */
    private static JsonObject whoAmI( final String cookie ) throws Exception {
        final HttpResponse< String > r = client.send( HttpRequest.newBuilder()
                .uri( URI.create( baseUrl + "/api/auth/user" ) )
                .header( "Accept", "application/json" ).header( "Cookie", cookie ).GET().build(),
                HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, r.statusCode(), r.body() );
        return JsonParser.parseString( r.body() ).getAsJsonObject();
    }

    @Test
    void rememberedCookieAloneSignsIn() throws Exception {
        final String cookie = loginAndTakeRememberMeCookie();

        final JsonObject me = whoAmI( cookie );

        assertTrue( me.get( "authenticated" ).getAsBoolean(), "the remember-me cookie alone must sign the reader in: " + me );
        assertEquals( ADMIN, me.get( "loginPrincipal" ).getAsString() );
    }

    @Test
    void cookieNoLongerSignsInAfterLogout() throws Exception {
        final String cookie = loginAndTakeRememberMeCookie();
        assertTrue( whoAmI( cookie ).get( "authenticated" ).getAsBoolean(), "precondition: the cookie works" );

        final HttpResponse< String > logout = client.send( HttpRequest.newBuilder()
                .uri( URI.create( baseUrl + "/api/auth/logout" ) )
                .header( "Accept", "application/json" ).header( "Cookie", cookie )
                .POST( HttpRequest.BodyPublishers.noBody() ).build(), HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, logout.statusCode(), logout.body() );

        assertFalse( whoAmI( cookie ).get( "authenticated" ).getAsBoolean(), "a logged-out cookie must not sign in" );
    }
}
