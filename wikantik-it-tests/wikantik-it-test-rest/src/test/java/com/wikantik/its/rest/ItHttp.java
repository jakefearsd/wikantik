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
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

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

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The small HTTP plumbing the REST ITs share: a cookie-isolated caller, account creation, JSON parsing. */
final class ItHttp {

    private static final Gson GSON = new Gson();
    private static final String INITIAL_PASSWORD = "ItHttp-Init1!";
    private static final String PASSWORD = "ItHttp-Final2!";

    private ItHttp() {
    }

    static String baseUrl() {
        return System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
    }

    /** One caller with its own cookie jar. */
    static final class Caller {
        private final HttpClient client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NORMAL )
            .cookieHandler( secureCookieOverHttp() ).build();

        HttpResponse< String > send( final String method, final String path, final Object body ) throws Exception {
            final String json = body == null ? "" : body instanceof String s ? s : GSON.toJson( body );
            return client.send( HttpRequest.newBuilder().uri( URI.create( baseUrl() + path ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .method( method, HttpRequest.BodyPublishers.ofString( json ) ).build(),
                HttpResponse.BodyHandlers.ofString() );
        }

        Caller login( final String user, final String password ) throws Exception {
            final HttpResponse< String > resp = send( "POST", "/api/auth/login",
                Map.of( "username", user, "password", password ) );
            assertEquals( 200, resp.statusCode(), "login as " + user + ": " + resp.body() );
            return this;
        }
    }

    static Caller admin() throws Exception {
        return new Caller().login( "janne", "myP@5sw0rd" );
    }

    /** An ordinary account as the admin API creates it, past the forced first-login password change. */
    static Caller account( final Caller admin, final String login, final String display ) throws Exception {
        final HttpResponse< String > created = admin.send( "POST", "/admin/users", Map.of( "loginName", login,
            "fullName", display, "email", login + "@example.com", "password", INITIAL_PASSWORD ) );
        assertEquals( 201, created.statusCode(), "create " + login + ": " + created.body() );
        final Caller caller = new Caller().login( login, INITIAL_PASSWORD );
        final HttpResponse< String > changed = caller.send( "PUT", "/api/auth/profile", Map.of(
            "currentPassword", INITIAL_PASSWORD, "newPassword", PASSWORD ) );
        assertEquals( 200, changed.statusCode(), "password change for " + login + ": " + changed.body() );
        return caller;
    }

    static JsonElement json( final HttpResponse< String > r ) {
        return JsonParser.parseString( r.body() );
    }

    /** The session cookie is Secure; the IT talks plain HTTP, so cookies are looked up as if the scheme were https. */
    private static CookieHandler secureCookieOverHttp() {
        final CookieManager cm = new CookieManager( null, CookiePolicy.ACCEPT_ALL );
        return new CookieHandler() {
            @Override
            public Map< String, List< String > > get( final URI uri, final Map< String, List< String > > h )
                    throws IOException {
                return cm.get( URI.create( uri.toString().replaceFirst( "^http:", "https:" ) ), h );
            }

            @Override
            public void put( final URI uri, final Map< String, List< String > > h ) throws IOException {
                cm.put( uri, h );
            }
        };
    }
}
