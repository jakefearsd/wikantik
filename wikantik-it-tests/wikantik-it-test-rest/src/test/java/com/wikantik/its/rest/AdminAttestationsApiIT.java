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
import com.google.gson.JsonObject;
import com.wikantik.its.rest.ItHttp.Caller;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;

import static com.wikantik.its.rest.ItHttp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * An administrator releases an approved page over the wire and then deletes it and its records (DPA-40 to DPA-42).
 * The module's cascade file switches {@code wikantik.attestation.enabled} on.
 */
public class AdminAttestationsApiIT {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ADMIN_PATH = "/admin/attestations";

    /** 26 characters of the ULID alphabet, new for each run. */
    private static String randomId() {
        final String alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        final SecureRandom random = new SecureRandom();
        final StringBuilder id = new StringBuilder( "0" );
        while ( id.length() < 26 ) {
            id.append( alphabet.charAt( random.nextInt( alphabet.length() ) ) );
        }
        return id.toString();
    }

    private static HttpResponse< String > withKey( final String key, final String method, final String path,
                                                   final String body ) throws Exception {
        final HttpRequest.Builder request = HttpRequest.newBuilder( URI.create( ItHttp.baseUrl() + path ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .method( method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString( body ) );
        if ( key != null ) {
            request.header( "Authorization", "Bearer " + key );
        }
        return CLIENT.send( request.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static JsonObject ok( final int status, final HttpResponse< String > response ) {
        assertEquals( status, response.statusCode(), response.body() );
        return json( response ).getAsJsonObject();
    }

    @Test
    void anApprovedPageIsReleasedDeletedAndItsRecordsRemoved() throws Exception {
        final Caller admin = ItHttp.admin();
        final Gson gson = new Gson();
        final String cid = randomId();
        final String page = "AdminAttestIt" + cid.substring( 16 );
        final String key = ok( 201, admin.send( "POST", "/admin/apikeys",
                Map.of( "principalLogin", "janne", "label", "admin-attestations-it", "scope", "attest" ) ) )
                .get( "token" ).getAsString();
        assertEquals( 200, admin.send( "PUT", "/api/pages/" + page,
                Map.of( "content", "---\ncanonical_id: " + cid + "\n---\nApproved text.\n" ) ).statusCode() );
        final String hash = ok( 200, withKey( key, "GET", "/api/pins/pages/" + cid, null ) ).get( "bodyHash" ).getAsString();
        ok( 201, withKey( key, "POST", "/api/attestations", gson.toJson( Map.of( "kind", "approved",
                "canonicalId", cid, "bodyHash", hash, "by", Map.of( "name", "Dana Okafor" ),
                "at", Instant.now().toString(), "source", Map.of( "product", "wikantikwork" ),
                "idempotencyKey", randomId() ) ) ) );

        final String login = "attestit" + cid.substring( 18 ).toLowerCase( java.util.Locale.ROOT );
        final Caller ordinary = ItHttp.account( admin, login, "Attest IT " + cid.substring( 18 ) );
        assertEquals( 403, withKey( null, "GET", ADMIN_PATH, null ).statusCode(), "anonymous" );
        assertEquals( 403, withKey( key, "GET", ADMIN_PATH, null ).statusCode(), "an attest key" );
        assertEquals( 403, ordinary.send( "GET", ADMIN_PATH, null ).statusCode(), "not an administrator" );
        assertEquals( 403, ordinary.send( "POST", ADMIN_PATH + "/release",
                Map.of( "canonicalId", cid, "note", "no" ) ).statusCode() );

        final HttpResponse< String > refused = admin.send( "DELETE", "/api/pages/" + page, null );
        assertEquals( 409, refused.statusCode(), refused.body() );
        assertEquals( "page_exists",
                ok( 409, admin.send( "DELETE", ADMIN_PATH + "?canonicalId=" + cid, null ) ).get( "reason" ).getAsString() );

        assertEquals( 1, ok( 200, admin.send( "POST", ADMIN_PATH + "/release",
                Map.of( "canonicalId", cid, "note", "released by the IT" ) ) ).get( "released" ).getAsInt() );
        final HttpResponse< String > deleted = admin.send( "DELETE", "/api/pages/" + page, null );
        assertEquals( 200, deleted.statusCode(), deleted.body() );

        final JsonArray rows = ok( 200, admin.send( "GET", ADMIN_PATH + "?page=" + cid, null ) )
                .getAsJsonArray( "attestations" );
        assertEquals( 2, rows.size() );
        assertEquals( "withdrawn", rows.get( 0 ).getAsJsonObject().get( "kind" ).getAsString() );
        assertEquals( "missing", rows.get( 1 ).getAsJsonObject().get( "textStatus" ).getAsString() );
        assertEquals( 2, ok( 200, admin.send( "DELETE", ADMIN_PATH + "?canonicalId=" + cid, null ) )
                .get( "deleted" ).getAsInt() );
    }
}
