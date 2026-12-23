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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An {@code mcp_admin} bearer key may use {@code /api/attachments/*} with admin-MCP authority; every other
 * credential keeps its old outcome. Proves the whole chain: {@code AttachmentApiKeyFilter} registered in {@code WikiFilters},
 * the key-scope authorization in {@code AttachmentResource}, and the stored bytes served back at {@code /attach/}.
 */
public class AttachmentApiKeyIT {

    private static final Gson GSON = new Gson();
    private static final String PAGE = "AttachmentApiKeyItPage";
    /** Guests may view but not upload or edit; only Admin (or an mcp_admin key) may upload. */
    private static final String LOCKED_PAGE = "AttachmentApiKeyItLocked";
    /** A minimal valid 1x1 PNG. */
    private static final byte[] PNG = {
        ( byte ) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 'I', 'H', 'D', 'R', 0, 0, 0, 1, 0, 0, 0, 1,
        8, 6, 0, 0, 0, 0x1F, ( byte ) 0x15, ( byte ) 0xC4, ( byte ) 0x89, 0, 0, 0, 0x0D, 'I', 'D', 'A', 'T', 0x78,
        ( byte ) 0x9C, 0x63, ( byte ) 0xF8, ( byte ) 0xCF, ( byte ) 0xC0, 0, 0, 3, 1, 1, 0, ( byte ) 0xC9,
        ( byte ) 0xFE, ( byte ) 0x92, ( byte ) 0xEF, 0, 0, 0, 0, 'I', 'E', 'N', 'D', ( byte ) 0xAE, 0x42, 0x60,
        ( byte ) 0x82 };

    private static String baseUrl;
    private static HttpClient cookieClient;
    private static final HttpClient PLAIN = HttpClient.newHttpClient();

    @BeforeAll
    static void setUp() throws Exception {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        final CookieManager cm = new CookieManager( null, CookiePolicy.ACCEPT_ALL );
        cookieClient = HttpClient.newBuilder().cookieHandler( cm ).build();
        final HttpResponse< String > login = cookieClient.send( jsonRequest( "/api/auth/login" )
            .POST( HttpRequest.BodyPublishers.ofString(
                GSON.toJson( Map.of( "username", "janne", "password", "myP@5sw0rd" ) ) ) ).build(),
            HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, login.statusCode(), login.body() );
        final HttpResponse< String > page = cookieClient.send( jsonRequest( "/api/pages/" + PAGE )
            .PUT( HttpRequest.BodyPublishers.ofString(
                GSON.toJson( Map.of( "content", "Page for the attachment key IT", "changeNote", "it" ) ) ) ).build(),
            HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, page.statusCode(), page.body() );
        final HttpResponse< String > locked = cookieClient.send( jsonRequest( "/api/pages/" + LOCKED_PAGE )
            .PUT( HttpRequest.BodyPublishers.ofString( GSON.toJson( Map.of( "content",
                "[{ALLOW view All}]\n[{ALLOW upload Admin}]\n[{ALLOW edit Admin}]\n\nLocked page",
                "changeNote", "it" ) ) ) ).build(), HttpResponse.BodyHandlers.ofString() );
        assertEquals( 200, locked.statusCode(), locked.body() );
    }

    private static HttpRequest.Builder jsonRequest( final String path ) {
        return HttpRequest.newBuilder().uri( URI.create( baseUrl + path ) )
            .header( "Content-Type", "application/json" ).header( "Accept", "application/json" );
    }

    private static String mintKey( final String scope ) throws IOException, InterruptedException {
        final HttpResponse< String > resp = cookieClient.send( jsonRequest( "/api/self/apikeys" )
            .POST( HttpRequest.BodyPublishers.ofString( GSON.toJson( Map.of( "label", "attach-it-" + scope,
                "scope", scope ) ) ) ).build(), HttpResponse.BodyHandlers.ofString() );
        assertEquals( 201, resp.statusCode(), resp.body() );
        final JsonObject json = JsonParser.parseString( resp.body() ).getAsJsonObject();
        return json.get( "token" ).getAsString();
    }

    private static HttpResponse< String > upload( final String authorization, final String page, final String fileName )
            throws IOException, InterruptedException {
        final String boundary = "----attachmentIt" + System.nanoTime();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write( ( "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName
            + "\"\r\nContent-Type: image/png\r\n\r\n" ).getBytes( StandardCharsets.UTF_8 ) );
        out.write( PNG );
        out.write( ( "\r\n--" + boundary + "--\r\n" ).getBytes( StandardCharsets.UTF_8 ) );
        final HttpRequest.Builder rb = HttpRequest.newBuilder().uri( URI.create( baseUrl + "/api/attachments/" + page ) )
            .header( "Content-Type", "multipart/form-data; boundary=" + boundary )
            .header( "Accept", "application/json" )
            .POST( HttpRequest.BodyPublishers.ofByteArray( out.toByteArray() ) );
        if ( authorization != null ) {
            rb.header( "Authorization", authorization );
        }
        return PLAIN.send( rb.build(), HttpResponse.BodyHandlers.ofString() );
    }

    @Test
    void anAdminKeyUploadsAndTheBytesComeBack() throws Exception {
        final HttpResponse< String > resp = upload( "Bearer " + mintKey( "mcp_admin" ), PAGE, "key-upload.png" );
        assertEquals( 200, resp.statusCode(), resp.body() );
        assertTrue( JsonParser.parseString( resp.body() ).getAsJsonObject().get( "success" ).getAsBoolean() );

        final HttpResponse< byte[] > served = PLAIN.send( HttpRequest.newBuilder()
            .uri( URI.create( baseUrl + "/attach/" + PAGE + "/key-upload.png" ) ).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray() );
        assertEquals( 200, served.statusCode() );
        assertArrayEquals( PNG, served.body(), "served bytes must equal the uploaded bytes: "
            + Arrays.toString( Arrays.copyOf( served.body(), Math.min( 8, served.body().length ) ) ) );
    }

    @Test
    void aReadKeyIsRefusedWithTheScopeError() throws Exception {
        final HttpResponse< String > resp = upload( "Bearer " + mintKey( "mcp_read" ), PAGE, "read-key.png" );
        assertEquals( 403, resp.statusCode(), resp.body() );
        assertTrue( resp.body().contains( "Key not authorized for attachments" ), resp.body() );
    }

    @Test
    void aGarbageKeyIs401() throws Exception {
        final HttpResponse< String > resp = upload( "Bearer wkk_not-a-real-key", PAGE, "garbage.png" );
        assertEquals( 401, resp.statusCode(), resp.body() );
        assertTrue( resp.body().contains( "Invalid API key" ), resp.body() );
    }

    @Test
    void noCredentialIsStillForbidden() throws Exception {
        final HttpResponse< String > resp = upload( null, LOCKED_PAGE, "anon.png" );
        assertEquals( 403, resp.statusCode(), resp.body() );
    }

    @Test
    void anAdminKeyUploadsToAPageThatDeniesGuests() throws Exception {
        final HttpResponse< String > resp = upload( "Bearer " + mintKey( "mcp_admin" ), LOCKED_PAGE, "locked-key.png" );
        assertEquals( 200, resp.statusCode(), resp.body() );
    }

    private static HttpResponse< String > delete( final String authorization, final String path )
            throws IOException, InterruptedException {
        return PLAIN.send( HttpRequest.newBuilder().uri( URI.create( baseUrl + "/api/attachments/" + path ) )
            .header( "Accept", "application/json" ).header( "Authorization", authorization ).DELETE().build(),
            HttpResponse.BodyHandlers.ofString() );
    }

    @Test
    void anAdminKeyCannotDeleteUnderALowercaseSpellingOfTheSystemPageMain() throws Exception {
        final HttpResponse< String > resp = delete( "Bearer " + mintKey( "mcp_admin" ), "main/whatever.png" );
        assertTrue( resp.statusCode() == 404 || resp.statusCode() == 403, resp.statusCode() + " " + resp.body() );
    }

    @Test
    void anAdminKeyCannotDeleteUnderANonCanonicalSpellingOfAnOrdinaryPage() throws Exception {
        final String key = mintKey( "mcp_admin" );
        assertEquals( 200, upload( "Bearer " + key, PAGE, "spelling.png" ).statusCode() );
        final HttpResponse< String > resp = delete( "Bearer " + key, "attachmentApiKeyItPage/spelling.png" );
        assertEquals( 404, resp.statusCode(), resp.body() );
        final HttpResponse< byte[] > served = PLAIN.send( HttpRequest.newBuilder()
            .uri( URI.create( baseUrl + "/attach/" + PAGE + "/spelling.png" ) ).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray() );
        assertEquals( 200, served.statusCode(), "the attachment must survive the refused delete" );
    }
}
