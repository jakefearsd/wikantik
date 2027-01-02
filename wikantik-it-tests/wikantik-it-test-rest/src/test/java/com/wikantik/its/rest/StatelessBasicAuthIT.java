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
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.its.Await;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cookieless HTTP Basic requests through the deployed filter chain: each is authenticated, authorised and audited as
 * before (one {@code login.ok} or {@code login.failed} audit row per request), but none creates a container session,
 * so no response carries a {@code JSESSIONID} cookie. Tomcat refuses to create a session once a response is committed,
 * so a session created anywhere during these requests would show up as that cookie. Covers a REST read, a REST write,
 * an admin read, an MCP call, and the refusals: wrong password, locked account, must-change-password account.
 * Unit counterpart: {@code StatelessBasicAuthChainTest}.
 */
public class StatelessBasicAuthIT {

    private static final String ADMIN = "janne";
    private static final String ADMIN_PW = "myP@5sw0rd";
    private static final String USER_PW = "Stateless-IT-Pw7!";

    private static String baseUrl;
    private static HttpClient client;
    private static ItHttp.Caller adminSession;

    @BeforeAll
    static void setUp() throws Exception {
        baseUrl = ItHttp.baseUrl();
        client = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build();   // no cookie jar
        adminSession = ItHttp.admin();
    }

    @Test
    void aCookielessRestReadIsAuthenticatedAuditedAndHoldsNoSession() throws Exception {
        final String corr = corr();
        final HttpResponse< String > r = send( "GET", "/api/pages/Main", null, basic( ADMIN, ADMIN_PW ), corr );

        assertEquals( 200, r.statusCode(), r.body() );
        assertNoSessionCookie( r );
        assertEquals( 1, awaitAudit( "login.ok", corr ).size(), "one login.ok per request" );
    }

    /** This install takes no access tokens. Whoever brings one must hear that, not read as a guest (SA-125). */
    @Test
    void anAccessTokenIsRefusedWhereNoneIsTakenAndOtherCredentialsReadAsBefore() throws Exception {
        for ( final String path : new String[] { "/api/pages/Main", "/api/structure/pages" } ) {
            assertEquals( 200, send( "GET", path, null, "Bearer wkk_not-a-key", corr() ).statusCode(), path );
            final HttpResponse< String > r = send( "GET", path, null, "Bearer eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2ln", corr() );
            assertEquals( 401, r.statusCode(), path + ": " + r.body() );
            assertEquals( "{\"error\":\"This wiki takes no access tokens\"}", r.body() );
        }
    }

    @Test
    void aCookielessRestWriteSavesAsTheCallerAndHoldsNoSession() throws Exception {
        final String page = "StatelessBasicIT" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 8 );
        final String corr = corr();
        final HttpResponse< String > r = send( "PUT", "/api/pages/" + page,
            "{\"content\":\"Written by a cookieless Basic caller.\"}", basic( ADMIN, ADMIN_PW ), corr );

        assertTrue( r.statusCode() == 200 || r.statusCode() == 201, r.statusCode() + " " + r.body() );
        assertNoSessionCookie( r );
        final HttpResponse< String > read = send( "GET", "/api/pages/" + page, null, basic( ADMIN, ADMIN_PW ), corr() );
        assertEquals( 200, read.statusCode(), read.body() );
        assertTrue( read.body().contains( "Written by a cookieless Basic caller." ), read.body() );
        assertNoSessionCookie( read );
    }

    @Test
    void aCookielessAdminReadPassesTheAdminGroupCheckAndHoldsNoSession() throws Exception {
        final HttpResponse< String > r = send( "GET", "/admin/users", null, basic( ADMIN, ADMIN_PW ), corr() );

        assertEquals( 200, r.statusCode(), r.body() );
        assertNoSessionCookie( r );
    }

    @Test
    void anMcpCallCarryingBasicCredentialsHoldsNoSession() throws Exception {
        final String auth = basic( ADMIN, ADMIN_PW );
        final HttpResponse< String > init = mcp( null, auth, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"stateless-basic-it\",\"version\":\"1.0\"}}}" );
        assertEquals( 200, init.statusCode(), init.body() );
        assertNoSessionCookie( init );
        final String mcpSession = init.headers().firstValue( "Mcp-Session-Id" ).orElse( null );

        final HttpResponse< String > initialized = mcp( mcpSession, auth,
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}" );
        assertTrue( initialized.statusCode() < 300, initialized.statusCode() + " " + initialized.body() );
        assertNoSessionCookie( initialized );

        final HttpResponse< String > call = mcp( mcpSession, auth, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"get_page\",\"arguments\":{\"slug\":\"Main\"}}}" );
        assertEquals( 200, call.statusCode(), call.body() );
        assertTrue( call.body().contains( "Main" ), call.body() );
        assertNoSessionCookie( call );
    }

    // ---------------------------------------------------------------- refusals: unchanged, audited, no session

    @Test
    void wrongCredentialsAreRefusedAndAudited() throws Exception {
        final String login = newAccount( false );
        final String corr = corr();
        final HttpResponse< String > r = send( "GET", "/api/pages/Main", null, basic( login, "not-the-password" ), corr );

        assertEquals( 401, r.statusCode(), r.body() );
        assertEquals( "Basic realm=\"Wikantik\"", r.headers().firstValue( "WWW-Authenticate" ).orElse( null ) );
        assertNoSessionCookie( r );
        assertEquals( 1, awaitAudit( "login.failed", corr ).size() );
    }

    @Test
    void aLockedAccountIsRefusedAndAudited() throws Exception {
        final String login = newAccount( false );
        final HttpResponse< String > locked = adminSession.send( "POST", "/admin/users/" + login + "/lock", "{}" );
        assertEquals( 200, locked.statusCode(), locked.body() );
        final String corr = corr();
        final HttpResponse< String > r = send( "GET", "/api/pages/Main", null, basic( login, USER_PW ), corr );

        assertEquals( 401, r.statusCode(), r.body() );
        assertNoSessionCookie( r );
        assertEquals( 1, awaitAudit( "login.failed", corr ).size() );
    }

    @Test
    void aMustChangePasswordAccountIsGatedAndAudited() throws Exception {
        final String login = newAccount( true );
        final String corr = corr();
        final HttpResponse< String > r = send( "GET", "/api/pages/Main", null, basic( login, USER_PW ), corr );

        assertEquals( 403, r.statusCode(), r.body() );
        assertTrue( r.body().contains( "PASSWORD_CHANGE_REQUIRED" ), r.body() );
        assertNoSessionCookie( r );
        assertEquals( 1, awaitAudit( "login.ok", corr ).size(), "the login succeeds and is audited; the gate refuses" );
    }

    // ---------------------------------------------------------------- helpers

    /** An account created by the admin API (flagged must-change), optionally past its first password change. */
    private static String newAccount( final boolean leaveMustChange ) throws Exception {
        final String login = "sbit" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 8 );
        final String initial = leaveMustChange ? USER_PW : "Stateless-IT-Init1!";
        final HttpResponse< String > created = adminSession.send( "POST", "/admin/users", Map.of( "loginName", login,
            "fullName", "Stateless " + login, "email", login + "@example.com", "password", initial ) );
        assertEquals( 201, created.statusCode(), "create " + login + ": " + created.body() );
        if ( !leaveMustChange ) {
            // The password change itself goes over cookieless Basic: a write on the auth surface, no session.
            final HttpResponse< String > changed = send( "PUT", "/api/auth/profile",
                "{\"currentPassword\":\"" + initial + "\",\"newPassword\":\"" + USER_PW + "\"}", basic( login, initial ), corr() );
            assertEquals( 200, changed.statusCode(), "password change for " + login + ": " + changed.body() );
            assertNoSessionCookie( changed );
        }
        return login;
    }

    private static String corr() {
        return "stateless-basic-" + UUID.randomUUID();
    }

    private static String basic( final String user, final String password ) {
        return "Basic " + Base64.getEncoder().encodeToString( ( user + ":" + password ).getBytes( StandardCharsets.UTF_8 ) );
    }

    private static HttpResponse< String > send( final String method, final String path, final String body,
                                                final String authorization, final String correlationId ) throws Exception {
        return client.send( HttpRequest.newBuilder().uri( URI.create( baseUrl + path ) )
            .header( "Accept", "application/json" ).header( "Content-Type", "application/json" )
            .header( "Authorization", authorization ).header( "X-Request-Id", correlationId )
            .method( method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString( body ) )
            .build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static HttpResponse< String > mcp( final String mcpSession, final String authorization, final String body )
            throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder().uri( URI.create( baseUrl + "/knowledge-mcp" ) )
            .header( "Accept", "application/json, text/event-stream" ).header( "Content-Type", "application/json" )
            .header( "Authorization", authorization )
            .POST( HttpRequest.BodyPublishers.ofString( body ) );
        if ( mcpSession != null ) {
            b.header( "Mcp-Session-Id", mcpSession );
        }
        return client.send( b.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static void assertNoSessionCookie( final HttpResponse< ? > r ) {
        for ( final String setCookie : r.headers().allValues( "set-cookie" ) ) {
            assertTrue( !setCookie.trim().startsWith( "JSESSIONID=" ),
                "a cookieless Basic request must not create a container session: " + setCookie );
        }
    }

    /** The audit rows of {@code eventType} carrying {@code correlationId}, once at least one is stored. */
    private static List< JsonObject > awaitAudit( final String eventType, final String correlationId ) {
        return Await.until( eventType + " audit row for " + correlationId, Duration.ofSeconds( 20 ),
            Duration.ofMillis( 200 ), () -> {
                final HttpResponse< String > resp = adminSession.send( "GET", "/admin/audit?limit=1000", null );
                assertEquals( 200, resp.statusCode(), resp.body() );
                final JsonArray rows = JsonParser.parseString( resp.body() ).getAsJsonArray();
                final List< JsonObject > found = new ArrayList<>();
                for ( final JsonElement el : rows ) {
                    final JsonObject row = el.getAsJsonObject();
                    if ( eventType.equals( text( row, "eventType" ) ) && correlationId.equals( text( row, "correlationId" ) ) ) {
                        found.add( row );
                    }
                }
                return found;
            }, found -> !found.isEmpty() );
    }

    private static String text( final JsonObject row, final String field ) {
        return row.has( field ) && !row.get( field ).isJsonNull() ? row.get( field ).getAsString() : "";
    }
}
