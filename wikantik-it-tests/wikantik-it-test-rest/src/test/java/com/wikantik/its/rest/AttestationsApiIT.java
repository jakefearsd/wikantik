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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Approve, edit, re-approve, confirm as built and withdraw over the wire, with a key an administrator issued. The
 * module's cascade file switches {@code wikantik.attestation.enabled} on and allows one link prefix.
 */
public class AttestationsApiIT {

    private static final String PAGE = "AttestationsApiItPage";
    private static final String MARKER = "ZXQBODYMARKER";

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static HttpResponse< String > call( final String key, final String method, final String path,
                                                final Object body ) throws Exception {
        final HttpRequest.Builder request = HttpRequest.newBuilder( URI.create( ItHttp.baseUrl() + path ) )
                .header( "Content-Type", "application/json" )
                .method( method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString( body.toString() ) );
        if ( key != null ) {
            request.header( "Authorization", "Bearer " + key );
        }
        return CLIENT.send( request.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static JsonObject answer( final int status, final HttpResponse< String > response ) {
        assertEquals( status, response.statusCode(), response.body() );
        assertFalse( response.body().contains( MARKER ), "body text: " + response.body() );
        return json( response ).getAsJsonObject();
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

    private static JsonObject save( final Caller admin, final String canonicalId, final String text ) throws Exception {
        final HttpResponse< String > saved = admin.send( "PUT", "/api/pages/" + PAGE, Map.of( "content",
                "---\ncanonical_id: " + canonicalId + "\n---\nIntro " + MARKER + ".\n\n" + text + "\n" ) );
        return answer( 200, saved );
    }

    private static Map< String, Object > request( final String kind, final String canonicalId, final String field,
                                                  final Object value ) {
        return Map.of( "kind", kind, "canonicalId", canonicalId, field, value,
                "by", Map.of( "name", "Dana Okafor" ), "at", Instant.now().toString(),
                "source", Map.of( "product", "wikantikwork", "item", "PLAT-3", "url", "https://work.example.com/PLAT-3" ),
                "idempotencyKey", randomId() );
    }

    private static String mint( final Caller admin, final String scope ) throws Exception {
        final HttpResponse< String > minted = admin.send( "POST", "/admin/apikeys",
                Map.of( "principalLogin", "janne", "label", "attestations-it", "scope", scope ) );
        assertEquals( 201, minted.statusCode(), minted.body() );
        return json( minted ).getAsJsonObject().get( "token" ).getAsString();
    }

    /** The tool server's two calls on the page as the records left it: changed since its approval. */
    private static void toolServerCarriesTheApproval( final Caller admin ) throws Exception {
        final String all = mint( admin, "all" );
        final HttpResponse< String > page = call( all, "GET", "/tools/page/" + PAGE, null );
        assertEquals( 200, page.statusCode(), page.body() );
        final JsonObject approval = json( page ).getAsJsonObject().getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", approval.get( "state" ).getAsString() );
        assertEquals( "Dana Okafor", approval.get( "by" ).getAsString() );
        assertEquals( "PLAT-3", approval.get( "item" ).getAsString() );
        assertTrue( approval.has( "changed" ), page.body() );
        assertTrue( page.body().indexOf( "\"approval\"" ) < page.body().indexOf( "\"text\"" ), page.body() );

        final JsonObject narrow = json( call( mint( admin, "tools" ), "GET", "/tools/page/" + PAGE, null ) )
                .getAsJsonObject().getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", narrow.get( "state" ).getAsString() );
        assertFalse( narrow.has( "by" ) || narrow.has( "item" ) || narrow.has( "url" ), narrow.toString() );

        // The page is indexed after its save, not with it.
        final long deadline = System.currentTimeMillis() + 60_000;
        while ( true ) {
            final HttpResponse< String > found = call( all, "POST", "/tools/search_wiki",
                    new com.google.gson.Gson().toJson( Map.of( "query", MARKER ) ) );
            assertEquals( 200, found.statusCode(), found.body() );
            for ( final com.google.gson.JsonElement result : json( found ).getAsJsonObject().getAsJsonArray( "results" ) ) {
                if ( PAGE.equals( result.getAsJsonObject().get( "name" ).getAsString() ) ) {
                    assertEquals( "changed_since_approval",
                            result.getAsJsonObject().getAsJsonObject( "approval" ).get( "state" ).getAsString() );
                    return;
                }
            }
            assertTrue( System.currentTimeMillis() < deadline, "search_wiki never found " + PAGE + ": " + found.body() );
            Thread.sleep( 1_000 );
        }
    }

    @Test
    void approveEditReApproveBuiltAndWithdraw() throws Exception {
        final Caller admin = ItHttp.admin();
        final String key = mint( admin, "attest" );
        final String cid = randomId();
        final com.google.gson.Gson gson = new com.google.gson.Gson();

        save( admin, cid, "One." );
        final String first = answer( 200, call( key, "GET", "/api/pins/pages/" + cid, null ) ).get( "bodyHash" ).getAsString();
        final String approve = gson.toJson( request( "approved", cid, "bodyHash", first ) );
        assertEquals( 401, call( null, "POST", "/api/attestations", approve ).statusCode() );
        assertEquals( 401, admin.send( "POST", "/api/attestations", gson.fromJson( approve, Map.class ) ).statusCode(),
                "an administrator's session" );
        final JsonObject approved = answer( 201, call( key, "POST", "/api/attestations", approve ) );
        assertEquals( "approved", approved.get( "state" ).getAsString() );
        assertEquals( approved.get( "id" ), answer( 200, call( key, "POST", "/api/attestations", approve ) ).get( "id" ) );

        // A save that changes approved text says so in its answer (DPA-51).
        final JsonObject said = save( admin, cid, "Two." ).getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", said.get( "state" ).getAsString() );
        assertEquals( "Dana Okafor", said.get( "by" ).getAsString() );
        final JsonObject changed = answer( 409, call( key, "POST", "/api/attestations",
                gson.toJson( request( "approved", cid, "bodyHash", first ) ) ) );
        assertEquals( "changed", changed.get( "reason" ).getAsString() );
        final String second = changed.get( "currentHash" ).getAsString();
        final JsonObject again = answer( 201, call( key, "POST", "/api/attestations",
                gson.toJson( request( "approved", cid, "bodyHash", second ) ) ) );
        assertEquals( "approved", again.get( "state" ).getAsString() );

        final JsonObject built = answer( 201, call( key, "POST", "/api/attestations",
                gson.toJson( request( "built", cid, "bodyHash", second ) ) ) );
        assertEquals( "built", built.get( "state" ).getAsString() );
        // Taking "built" back leaves the approval of the same text.
        assertEquals( "approved", answer( 201, call( key, "POST", "/api/attestations",
                gson.toJson( request( "withdrawn", cid, "withdraws", built.get( "id" ).getAsLong() ) ) ) )
                .get( "state" ).getAsString() );

        // Confirmed as built once more; this record is not taken back by itself.
        assertEquals( "built", answer( 201, call( key, "POST", "/api/attestations",
                gson.toJson( request( "built", cid, "bodyHash", second ) ) ) ).get( "state" ).getAsString() );

        final JsonObject withdrawn = answer( 201, call( key, "POST", "/api/attestations",
                gson.toJson( request( "withdrawn", cid, "withdraws", again.get( "id" ).getAsLong() ) ) ) );
        // Taking the approval back ends the "built" record written under it. The first approval stands again, over a
        // text that has changed since.
        assertEquals( "changed_since_approval", withdrawn.get( "state" ).getAsString() );
        assertTrue( answer( 200, call( key, "GET", "/api/pins/pages/" + cid, null ) ).get( "built" ).isJsonNull() );

        final JsonArray rows = answer( 200, call( key, "GET", "/api/attestations?canonicalId=" + cid, null ) )
                .getAsJsonArray( "attestations" );
        assertEquals( 6, rows.size() );
        assertEquals( "withdrawn", rows.get( 0 ).getAsJsonObject().get( "kind" ).getAsString() );

        toolServerCarriesTheApproval( admin );
    }
}
