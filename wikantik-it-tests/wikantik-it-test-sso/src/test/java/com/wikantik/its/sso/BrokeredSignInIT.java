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
package com.wikantik.its.sso;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.wikantik.its.environment.Env;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reader sign-in through a broker, against a real Keycloak set up as production is: realm {@code accounts} holds the
 * wiki's client (PKCE required, exact redirect addresses, claim {@code google_sub}) and realm {@code wikantik-it}
 * stands in for Google. No browser: the test keeps one cookie jar per person and follows every redirect itself, so it can
 * say which pages a reader would have seen.
 */
class BrokeredSignInIT {

    private static final String KEYCLOAK = System.getProperty( "it-wikantik.keycloak.url", "http://localhost:8088" );
    private static final String STAND_IN_LOGIN = KEYCLOAK + "/realms/wikantik-it/protocol/openid-connect/auth";
    private static final Gson GSON = new Gson();

    /** Criteria 1, 2 and 3: one account per person, kept across the move and across a changed name at the provider. */
    @Test
    void aReaderKeepsOneAccountAcrossTheMoveAndAChangedNameAtTheProvider() throws Exception {
        final Browser reader = new Browser();
        reader.signIn( "mover" );
        assertEquals( "mover", reader.wikiLogin() );
        assertEquals( 1, rows( "SELECT count(*) FROM sso_identity WHERE login_name = 'mover'" ) );

        // The state every existing reader is in on the day of the move: Google's id on the account, no identity stored.
        assertEquals( 1, change( "DELETE FROM sso_identity WHERE login_name = 'mover'" ) );
        renameAtTheProvider( "mover", "mover-renamed" );

        final Browser later = new Browser();
        later.signIn( "mover-renamed" );
        assertEquals( "mover", later.wikiLogin(), "found by google_sub, not by the asserted name" );
        assertEquals( 1, rows( "SELECT count(*) FROM sso_identity WHERE login_name = 'mover'" ) );
        assertEquals( 0, rows( "SELECT count(*) FROM users WHERE login_name = 'mover-renamed'" ), "no second account" );

        final Browser again = new Browser();
        again.signIn( "mover-renamed" );
        assertEquals( "mover", again.wikiLogin(), "and by the stored identity from then on" );
    }

    /** Criterion 4, and the way out of a refusal: the provider's session is ended, so another account can be chosen. */
    @Test
    void aPasswordAccountOfTheSameNameIsRefusedAndUnchanged() throws Exception {
        final Browser stranger = new Browser();
        final String landed = stranger.signIn( Env.LOGIN_JANNE_USERNAME );

        assertTrue( landed.endsWith( "/login?error=sso_account_exists" ), landed );
        assertNull( stranger.wikiLogin(), "nobody is signed in" );
        assertEquals( 0, rows( "SELECT count(*) FROM sso_identity WHERE login_name = 'janne'" ) );

        final JsonObject credentials = new JsonObject();
        credentials.addProperty( "username", Env.LOGIN_JANNE_USERNAME );
        credentials.addProperty( "password", Env.LOGIN_JANNE_PASSWORD );
        final Browser owner = new Browser();
        assertEquals( 200, owner.post( Env.TESTS_BASE_URL + "/api/auth/login", credentials.toString() ).statusCode() );
        assertEquals( "janne", owner.wikiLogin() );
        assertNull( owner.signOut(), "a password sign-in has no provider session to end" );

        final String signOutUrl = stranger.signOut();
        assertNotNull( signOutUrl, "the refused reader can leave the provider's session" );
        stranger.open( signOutUrl );
        stranger.open( Env.TESTS_BASE_URL + "/sso/login?prompt=select_account" );
        assertTrue( stranger.trail.stream().anyMatch( u -> u.startsWith( STAND_IN_LOGIN ) && u.contains( "prompt=select_account" ) ),
                "the broker passes the wish for an account chooser on: " + stranger.trail );
    }

    /** Criterion 7: after signing out, the next sign-in goes to the provider again instead of passing silently. */
    @Test
    void signingOutEndsTheBrokersSessionAndReturnsToTheFrontPage() throws Exception {
        final Browser reader = new Browser();
        reader.signIn( "oidc-testuser" );
        assertEquals( "oidc-testuser", reader.wikiLogin() );
        reader.open( Env.TESTS_BASE_URL + "/sso/login" );
        assertFalse( reader.visited( STAND_IN_LOGIN ), "with the broker's session alive the provider is not asked: " + reader.trail );

        final String signOutUrl = reader.signOut();
        assertNotNull( signOutUrl );
        assertTrue( signOutUrl.contains( "id_token_hint=" ), "with the token the broker asks no question" );
        assertEquals( Env.TESTS_BASE_URL + "/", reader.trailUntilWiki( signOutUrl ) );
        assertNull( reader.wikiLogin() );

        reader.open( Env.TESTS_BASE_URL + "/sso/login" );
        assertTrue( reader.visited( STAND_IN_LOGIN ), "signed out: the provider is asked again: " + reader.trail );
    }

    /**
     * The same after an idle hour or a restart, when only the remember-me cookie knows the reader. Without the ID token
     * Keycloak asks "Do you want to log out?", and a reader who leaves that page is signed in again by the next click.
     */
    @Test
    void signingOutOfARestoredSessionAsksNoQuestionEither() throws Exception {
        final Browser reader = new Browser();
        reader.signIn( "oidc-testuser" );
        reader.loseServerSession();
        assertEquals( "oidc-testuser", reader.wikiLogin(), "restored by the cookie" );

        final String signOutUrl = reader.signOut();
        assertNotNull( signOutUrl );
        assertEquals( Env.TESTS_BASE_URL + "/", reader.trailUntilWiki( signOutUrl ), "straight back, with no question" );
        assertNull( reader.wikiLogin() );

        reader.open( Env.TESTS_BASE_URL + "/sso/login" );
        assertTrue( reader.visited( STAND_IN_LOGIN ), "signed out: the provider is asked again: " + reader.trail );
    }

    /** SA-69: signing out of one product signs out of all, in that browser. Another product's sign-out ends the session at Keycloak. */
    @Test
    void signingOutElsewhereEndsThisBrowserOnly() throws Exception {
        final Browser desk = new Browser();
        desk.signIn( "oidc-testuser" );
        final Browser phone = new Browser();
        phone.signIn( "oidc-testuser" );
        assertEquals( "oidc-testuser", desk.wikiLogin() );
        final String session = desk.brokerSession();
        assertNotEquals( session, phone.brokerSession(), "one session per browser" );

        endAtTheBroker( session );

        assertSignedOutSoon( desk );
        assertNull( desk.wikiLogin(), "and its remember-me cookie does not bring it back" );
        assertEquals( 0, rows( "SELECT count(*) FROM login_token WHERE sso_session = '" + session + "'" ) );
        assertEquals( "oidc-testuser", phone.wikiLogin() );
    }

    /** After a restart or an idle hour the session is made anew from the cookie; the sign-out must reach that one too. */
    @Test
    void aSessionRestoredByTheRememberMeCookieIsEndedToo() throws Exception {
        final Browser reader = new Browser();
        reader.signIn( "oidc-testuser" );
        final String session = reader.brokerSession();
        reader.loseServerSession();
        assertEquals( "oidc-testuser", reader.wikiLogin(), "restored by the cookie" );
        // Without its record only the restored server session keeps the reader signed in, and it must know where it came from.
        assertEquals( 1, change( "DELETE FROM login_token WHERE sso_session = '" + session + "'" ) );
        assertEquals( "oidc-testuser", reader.wikiLogin() );

        endAtTheBroker( session );

        assertSignedOutSoon( reader );
    }

    /**
     * SA-119: one person, two realms. As a reader they administer nothing, as staff they do, on the same account; the end of
     * the staff session takes only that away, and signing out ends both sessions.
     */
    @Test
    void staffAdministerThroughTheirOwnRealmOnly() throws Exception {
        final Browser person = new Browser();
        person.signIn( "staffer" );
        final JsonObject credentials = new JsonObject();
        credentials.addProperty( "username", Env.LOGIN_JANNE_USERNAME );
        credentials.addProperty( "password", Env.LOGIN_JANNE_PASSWORD );
        final Browser administrator = new Browser();
        administrator.post( Env.TESTS_BASE_URL + "/api/auth/login", credentials.toString() );
        assertEquals( 200, administrator.put( Env.TESTS_BASE_URL + "/admin/groups/Admin", "{\"members\":[\"janne\",\"staffer\"]}" ).statusCode() );
        assertEquals( 403, person.administration(), "a reader's sign-in gives no administration, whoever it is" );

        person.signInAsStaff();
        assertEquals( "staffer", person.wikiLogin() );
        assertEquals( 200, person.administration() );
        assertEquals( 2, rows( "SELECT count(*) FROM sso_identity WHERE login_name = 'staffer'" ), "both realms, one account" );
        assertEquals( 1, rows( "SELECT count(*) FROM users WHERE email = 'staffer@example.com'" ) );

        endStaffSessionsOf( "staffer" );
        final long deadline = System.nanoTime() + Duration.ofSeconds( 10 ).toNanos();
        while( person.administration() == 200 ) {
            assertTrue( System.nanoTime() < deadline, "still administers 10 seconds after the staff session ended" );
            Thread.sleep( 200 );
        }
        assertEquals( "staffer", person.wikiLogin(), "the reader's session goes on" );

        person.signInAsStaff();
        assertEquals( 200, person.administration() );
        final String signOutUrl = person.signOut();
        assertTrue( signOutUrl.startsWith( KEYCLOAK + "/realms/internal/" ), signOutUrl );
        person.open( signOutUrl );
        assertEquals( List.of( Env.TESTS_BASE_URL + "/sso/staff/signed-out", Env.TESTS_BASE_URL + "/" ),
                person.trail.stream().filter( u -> u.startsWith( Env.TESTS_BASE_URL ) ).map( u -> u.replaceFirst( "\\?.*", "" ) ).toList(),
                "no question is asked on the way: " + person.trail );
        assertTrue( person.visited( KEYCLOAK + "/realms/accounts/protocol/openid-connect/logout" ), person.trail.toString() );
        assertNull( person.wikiLogin() );
        person.open( Env.TESTS_BASE_URL + "/sso/login" );
        assertTrue( person.visited( STAND_IN_LOGIN ), "the readers' session is over: " + person.trail );
        assertTrue( person.open( Env.TESTS_BASE_URL + "/sso/staff/login" ).body().contains( "/realms/internal/broker/google/login" ),
                "and the staff one: " + person.trail );
    }

    private static void endStaffSessionsOf( final String username ) throws Exception {
        final HttpClient http = HttpClient.newHttpClient();
        final String bearer = adminBearer();
        final String realm = KEYCLOAK + "/admin/realms/internal";
        final String id = GSON.fromJson( http.send( HttpRequest.newBuilder( URI.create( realm + "/users?exact=true&username=" + username ) )
                        .header( "Authorization", bearer ).build(), HttpResponse.BodyHandlers.ofString() ).body(), JsonArray.class )
                .get( 0 ).getAsJsonObject().get( "id" ).getAsString();
        final JsonArray sessions = GSON.fromJson( http.send( HttpRequest.newBuilder( URI.create( realm + "/users/" + id + "/sessions" ) )
                .header( "Authorization", bearer ).build(), HttpResponse.BodyHandlers.ofString() ).body(), JsonArray.class );
        assertEquals( 1, sessions.size() );
        assertEquals( 204, http.send( HttpRequest.newBuilder(
                        URI.create( realm + "/sessions/" + sessions.get( 0 ).getAsJsonObject().get( "id" ).getAsString() ) )
                .header( "Authorization", bearer ).DELETE().build(), HttpResponse.BodyHandlers.ofString() ).statusCode() );
    }

    @Test
    void aForgedLogoutTokenEndsNobody() throws Exception {
        final Browser reader = new Browser();
        reader.signIn( "oidc-testuser" );
        final var claims = new JsonObject();
        claims.addProperty( "iss", KEYCLOAK + "/realms/accounts" );
        claims.addProperty( "aud", "wikantik" );
        claims.addProperty( "iat", System.currentTimeMillis() / 1000 );
        claims.addProperty( "sid", reader.brokerSession() );
        claims.add( "events", GSON.fromJson( "{\"http://schemas.openid.net/event/backchannel-logout\":{}}", JsonObject.class ) );
        final var base64 = java.util.Base64.getUrlEncoder().withoutPadding();
        for( final String header : new String[] { "{\"alg\":\"none\"}", "{\"alg\":\"RS256\",\"typ\":\"logout+jwt\"}" } ) {
            final String token = base64.encodeToString( header.getBytes( StandardCharsets.UTF_8 ) ) + "."
                    + base64.encodeToString( claims.toString().getBytes( StandardCharsets.UTF_8 ) ) + "."
                    + ( header.contains( "none" ) ? "" : base64.encodeToString( new byte[ 256 ] ) );
            final HttpResponse< String > answer = HttpClient.newHttpClient().send( HttpRequest.newBuilder(
                            URI.create( Env.TESTS_BASE_URL + "/sso/backchannel" ) )
                    .header( "Content-Type", "application/x-www-form-urlencoded" )
                    .POST( HttpRequest.BodyPublishers.ofString( "logout_token=" + token ) ).build(),
                    HttpResponse.BodyHandlers.ofString() );
            assertEquals( 400, answer.statusCode() );
            assertEquals( "", answer.body(), "no reason is given" );
        }
        assertEquals( "oidc-testuser", reader.wikiLogin() );
    }

    /** Keycloak calls the wiki after it has answered whoever ended the session. */
    private static void assertSignedOutSoon( final Browser browser ) throws Exception {
        final long deadline = System.nanoTime() + Duration.ofSeconds( 10 ).toNanos();
        while( browser.wikiLogin() != null ) {
            assertTrue( System.nanoTime() < deadline, "still signed in 10 seconds after the sign-out elsewhere" );
            Thread.sleep( 200 );
        }
    }

    private static void endAtTheBroker( final String session ) throws Exception {
        assertEquals( 204, HttpClient.newHttpClient().send( HttpRequest.newBuilder(
                        URI.create( KEYCLOAK + "/admin/realms/accounts/sessions/" + session ) )
                .header( "Authorization", adminBearer() ).DELETE().build(), HttpResponse.BodyHandlers.ofString() ).statusCode() );
    }

    private static int rows( final String sql ) throws Exception {
        try( Connection c = db(); PreparedStatement ps = c.prepareStatement( sql ); ResultSet rs = ps.executeQuery() ) {
            rs.next();
            return rs.getInt( 1 );
        }
    }

    private static int change( final String sql ) throws Exception {
        try( Connection c = db(); PreparedStatement ps = c.prepareStatement( sql ) ) {
            return ps.executeUpdate();
        }
    }

    private static Connection db() throws Exception {
        return DriverManager.getConnection( "jdbc:postgresql://localhost:" + System.getProperty( "it.db.port" ) + "/"
                + System.getProperty( "it.db.name" ), System.getProperty( "it.db.user" ), System.getProperty( "it.db.password" ) );
    }

    private static String adminBearer() throws Exception {
        final JsonObject token = GSON.fromJson( HttpClient.newHttpClient().send( HttpRequest.newBuilder(
                        URI.create( KEYCLOAK + "/realms/master/protocol/openid-connect/token" ) )
                .header( "Content-Type", "application/x-www-form-urlencoded" )
                .POST( HttpRequest.BodyPublishers.ofString( "grant_type=password&client_id=admin-cli&username=admin&password=admin" ) )
                .build(), HttpResponse.BodyHandlers.ofString() ).body(), JsonObject.class );
        return "Bearer " + token.get( "access_token" ).getAsString();
    }

    /** What a changed email address is in production: the same person under another name in the login claim. */
    private static void renameAtTheProvider( final String from, final String to ) throws Exception {
        final HttpClient http = HttpClient.newHttpClient();
        final String bearer = adminBearer();
        final String users = KEYCLOAK + "/admin/realms/wikantik-it/users";
        final JsonObject user = GSON.fromJson( http.send( HttpRequest.newBuilder( URI.create( users + "?exact=true&username=" + from ) )
                .header( "Authorization", bearer ).build(), HttpResponse.BodyHandlers.ofString() ).body(), JsonArray.class )
                .get( 0 ).getAsJsonObject();
        user.addProperty( "username", to );
        assertEquals( 204, http.send( HttpRequest.newBuilder( URI.create( users + "/" + user.get( "id" ).getAsString() ) )
                .header( "Authorization", bearer ).header( "Content-Type", "application/json" )
                .PUT( HttpRequest.BodyPublishers.ofString( user.toString() ) ).build(),
                HttpResponse.BodyHandlers.ofString() ).statusCode() );
    }

    /** One person's browser: cookies by host path, redirects followed one at a time and written down. */
    private static final class Browser {

        private static final Pattern LOGIN_FORM = Pattern.compile( "<form\\b[^>]*\\bid=\"kc-form-login\"[^>]*>" );
        private static final Pattern ACTION = Pattern.compile( "\\baction=\"([^\"]+)\"" );
        private static final Pattern GOOGLE_LINK = Pattern.compile( "href=\"([^\"]*/broker/google/login[^\"]*)\"" );
        private static final int MAX_REDIRECTS = 20;

        private record Key( String name, String path ) { }

        private final HttpClient http = HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER )
                .connectTimeout( Duration.ofSeconds( 10 ) ).build();
        private final Map< Key, String > cookies = new LinkedHashMap<>();
        /** Every address requested since the last {@link #open}. */
        private final List< String > trail = new ArrayList<>();

        /** The whole sign-in, filling in the provider's form; returns the wiki address the reader lands on. */
        String signIn( final String username ) throws Exception {
            final HttpResponse< String > form = open( Env.TESTS_BASE_URL + "/sso/login" );
            final Matcher tag = LOGIN_FORM.matcher( form.body() );
            assertTrue( tag.find() && trail.getLast().startsWith( STAND_IN_LOGIN ), "the stand-in's login form, not " + trail );
            final Matcher action = ACTION.matcher( tag.group() );
            assertTrue( action.find(), tag.group() );
            final String body = Map.of( "username", username, "password", "testpass", "credentialId", "" ).entrySet().stream()
                    .map( e -> e.getKey() + "=" + URLEncoder.encode( e.getValue(), StandardCharsets.UTF_8 ) )
                    .collect( Collectors.joining( "&" ) );
            follow( send( HttpRequest.newBuilder( URI.create( action.group( 1 ).replace( "&amp;", "&" ) ) )
                    .header( "Content-Type", "application/x-www-form-urlencoded" )
                    .POST( HttpRequest.BodyPublishers.ofString( body ) ) ) );
            final String landed = trail.getLast();
            assertTrue( landed.startsWith( Env.TESTS_BASE_URL ), "back on the wiki, not at " + trail );
            return landed;
        }

        /** Through the staff realm, whose page offers Google; the stand-in there knows this browser already. */
        void signInAsStaff() throws Exception {
            final HttpResponse< String > page = open( Env.TESTS_BASE_URL + "/sso/staff/login" );
            final Matcher google = GOOGLE_LINK.matcher( page.body() );
            assertTrue( google.find(), "the staff realm offers Google, at " + trail );
            open( page.uri().resolve( google.group( 1 ).replace( "&amp;", "&" ) ).toString() );
            assertTrue( trail.getLast().startsWith( Env.TESTS_BASE_URL ) && !trail.getLast().contains( "error=" ), trail.toString() );
        }

        /** The status an administration address answers with. */
        int administration() throws Exception {
            return send( HttpRequest.newBuilder( URI.create( Env.TESTS_BASE_URL + "/admin/groups" ) ).header( "Accept", "application/json" ) )
                    .statusCode();
        }

        HttpResponse< String > put( final String url, final String json ) throws Exception {
            return send( HttpRequest.newBuilder( URI.create( url ) ).header( "Content-Type", "application/json" )
                    .PUT( HttpRequest.BodyPublishers.ofString( json ) ) );
        }

        HttpResponse< String > open( final String url ) throws Exception {
            trail.clear();
            return follow( send( HttpRequest.newBuilder( URI.create( url ) ) ) );
        }

        String trailUntilWiki( final String url ) throws Exception {
            open( url );
            return trail.stream().filter( u -> u.startsWith( Env.TESTS_BASE_URL ) ).findFirst().orElse( "never came back: " + trail );
        }

        boolean visited( final String prefix ) {
            return trail.stream().anyMatch( u -> u.startsWith( prefix ) );
        }

        HttpResponse< String > post( final String url, final String json ) throws Exception {
            return send( HttpRequest.newBuilder( URI.create( url ) ).header( "Content-Type", "application/json" )
                    .POST( HttpRequest.BodyPublishers.ofString( json ) ) );
        }

        /** The login name this browser is signed in to the wiki as, or null. */
        String wikiLogin() throws Exception {
            final JsonObject user = GSON.fromJson( send( HttpRequest.newBuilder(
                    URI.create( Env.TESTS_BASE_URL + "/api/auth/user" ) ) ).body(), JsonObject.class );
            return user.get( "authenticated" ).getAsBoolean() ? user.get( "loginPrincipal" ).getAsString() : null;
        }

        /** The Keycloak session this browser's remember-me record came from. */
        String brokerSession() throws Exception {
            final String cookie = cookies.entrySet().stream().filter( e -> "WikantikUID".equals( e.getKey().name() ) )
                    .map( Map.Entry::getValue ).findFirst().orElseThrow();
            try( Connection c = db(); PreparedStatement ps = c.prepareStatement( "SELECT sso_session FROM login_token "
                    + "WHERE token_hash = encode( sha256( convert_to( ?, 'UTF8' ) ), 'hex' )" ) ) {
                ps.setString( 1, cookie );
                try( ResultSet rs = ps.executeQuery() ) {
                    assertTrue( rs.next(), "the record exists" );
                    assertNotNull( rs.getString( 1 ), "and names its session" );
                    return rs.getString( 1 );
                }
            }
        }

        /** What a restart of the wiki does to a browser: its server session is gone, its remember-me cookie is not. */
        void loseServerSession() {
            assertTrue( cookies.keySet().removeIf( key -> key.name().startsWith( "JSESSIONID" ) ), "had one: " + cookies.keySet() );
        }

        /** Signs out of the wiki; returns the provider's sign-out address in the answer, or null. */
        String signOut() throws Exception {
            final HttpResponse< String > answer = post( Env.TESTS_BASE_URL + "/api/auth/logout", "{}" );
            assertEquals( 200, answer.statusCode(), answer.body() );
            final JsonObject body = GSON.fromJson( answer.body(), JsonObject.class );
            return body.has( "signOutUrl" ) ? body.get( "signOutUrl" ).getAsString() : null;
        }

        private HttpResponse< String > follow( final HttpResponse< String > first ) throws Exception {
            HttpResponse< String > response = first;
            for( int i = 0; i < MAX_REDIRECTS && response.statusCode() / 100 == 3; i++ ) {
                final URI next = response.uri().resolve( response.headers().firstValue( "location" ).orElseThrow() );
                response = send( HttpRequest.newBuilder( next ) );
            }
            return response;
        }

        private HttpResponse< String > send( final HttpRequest.Builder builder ) throws Exception {
            final URI uri = builder.build().uri();
            trail.add( uri.toString() );
            final String sent = cookies.entrySet().stream().filter( e -> uri.getPath().startsWith( e.getKey().path() ) )
                    .map( e -> e.getKey().name() + "=" + e.getValue() ).collect( Collectors.joining( "; " ) );
            if( !sent.isEmpty() ) {
                builder.header( "Cookie", sent );
            }
            final HttpResponse< String > response = http.send( builder.timeout( Duration.ofSeconds( 30 ) ).build(),
                    HttpResponse.BodyHandlers.ofString() );
            response.headers().allValues( "set-cookie" ).forEach( this::keep );
            return response;
        }

        private void keep( final String line ) {
            final String[] parts = line.split( ";" );
            final int eq = parts[ 0 ].indexOf( '=' );
            String path = "/";
            boolean gone = eq == parts[ 0 ].trim().length() - 1;
            for( int i = 1; i < parts.length; i++ ) {
                final String attribute = parts[ i ].trim();
                if( attribute.regionMatches( true, 0, "path=", 0, 5 ) ) {
                    path = attribute.substring( 5 );
                }
                gone |= "max-age=0".equalsIgnoreCase( attribute );
            }
            final Key key = new Key( parts[ 0 ].substring( 0, eq ).trim(), path );
            if( gone ) {
                cookies.remove( key );
            } else {
                cookies.put( key, parts[ 0 ].substring( eq + 1 ).trim() );
            }
        }
    }
}
