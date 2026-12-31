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

import com.google.gson.JsonObject;
import com.wikantik.its.rest.ItHttp.Caller;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.util.Map;

import static com.wikantik.its.rest.ItHttp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each call under {@code /api/pins} over the wire, with a key an administrator issued. The module's cascade file
 * switches {@code wikantik.attestation.enabled} on.
 */
public class PinsApiIT {

    private static final String PAGE = "PinsApiItPage";
    private static final String MARKER = "ZXQBODYMARKER";

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static Caller admin;
    private static String attestKey;
    private static String allKey;
    private static String canonicalId;

    @BeforeAll
    static void setUp() throws Exception {
        admin = ItHttp.admin();
        attestKey = mint( "attest" );
        allKey = mint( "all" );
        canonicalId = randomId();
    }

    private static String mint( final String scope ) throws Exception {
        final HttpResponse< String > minted = admin.send( "POST", "/admin/apikeys",
                Map.of( "principalLogin", "janne", "label", "pins-it-" + scope, "scope", scope ) );
        assertEquals( 201, minted.statusCode(), minted.body() );
        return json( minted ).getAsJsonObject().get( "token" ).getAsString();
    }

    /** A canonical id of its own for each run: 26 characters of the ULID alphabet. */
    private static String randomId() {
        final String alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        final SecureRandom random = new SecureRandom();
        final StringBuilder id = new StringBuilder( "0" );
        while ( id.length() < 26 ) {
            id.append( alphabet.charAt( random.nextInt( alphabet.length() ) ) );
        }
        return id.toString();
    }

    private static HttpResponse< String > call( final String key, final String method, final String path,
                                                final String body ) throws Exception {
        final HttpRequest.Builder request = HttpRequest.newBuilder( URI.create( ItHttp.baseUrl() + path ) )
                .header( "Content-Type", "application/json" )
                .method( method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString( body ) );
        if ( key != null ) {
            request.header( "Authorization", "Bearer " + key );
        }
        return CLIENT.send( request.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static JsonObject ok( final String method, final String path, final String body ) throws Exception {
        final HttpResponse< String > response = call( attestKey, method, path, body );
        assertEquals( 200, response.statusCode(), path + ": " + response.body() );
        assertFalse( response.body().contains( MARKER ), "body text in " + path );
        return json( response ).getAsJsonObject();
    }

    @Test
    void everyCallAnswersAnAttestKey() throws Exception {
        final String since = ok( "GET", "/api/pins/changes", null ).get( "next" ).getAsString();
        assertTrue( since.matches( "[0-9]+" ), since );
        assertEquals( 400, call( attestKey, "GET", "/api/pins/changes?since=x", null ).statusCode() );

        final HttpResponse< String > saved = admin.send( "PUT", "/api/pages/" + PAGE, Map.of( "content",
                "---\ncanonical_id: " + canonicalId + "\n---\nIntro " + MARKER + ".\n\n### PIN-01: Rule\n\n" + MARKER + ".\n" ) );
        assertEquals( 200, saved.statusCode(), saved.body() );

        final JsonObject page = ok( "GET", "/api/pins/pages/" + canonicalId, null );
        assertEquals( PAGE, page.get( "slug" ).getAsString() );
        assertEquals( "draft", page.get( "state" ).getAsString() );
        assertEquals( "PIN-01", page.getAsJsonArray( "sections" ).get( 0 ).getAsJsonObject().get( "id" ).getAsString() );
        assertEquals( canonicalId, ok( "GET", "/api/pins/pages?slug=" + PAGE, null ).get( "canonicalId" ).getAsString() );

        final JsonObject checked = ok( "POST", "/api/pins/check", "{\"pins\":[{\"ref\":\"it\",\"canonicalId\":\""
                + canonicalId + "\",\"hash\":\"" + page.get( "bodyHash" ).getAsString() + "\"}]}" );
        assertEquals( "current", checked.getAsJsonArray( "results" ).get( 0 ).getAsJsonObject().get( "result" ).getAsString() );

        // Other ITs of this module save pages too, so only this page's row is looked for.
        assertEquals( 1, ok( "GET", "/api/pins/changes?limit=500&since=" + since, null ).getAsJsonArray( "changes" )
                .asList().stream().filter( c -> canonicalId.equals( c.getAsJsonObject().get( "canonicalId" ).getAsString() ) )
                .count() );
    }

    @Test
    void noOtherCallerGetsIn() throws Exception {
        for ( final String path : new String[] { "/api/pins/pages/" + canonicalId, "/api/pins/pages?slug=" + PAGE,
                "/api/pins/changes" } ) {
            assertEquals( 401, call( null, "GET", path, null ).statusCode(), path );
            assertEquals( 403, call( allKey, "GET", path, null ).statusCode(), path );
            assertEquals( 401, admin.send( "GET", path, null ).statusCode(), "an administrator's session: " + path );
        }
        assertEquals( 401, call( null, "POST", "/api/pins/check", "{\"pins\":[]}" ).statusCode() );
        final HttpResponse< String > all = call( allKey, "POST", "/api/pins/check", "{\"pins\":[]}" );
        assertEquals( 403, all.statusCode() );
        assertEquals( "scope", json( all ).getAsJsonObject().get( "reason" ).getAsString() );
    }
}
