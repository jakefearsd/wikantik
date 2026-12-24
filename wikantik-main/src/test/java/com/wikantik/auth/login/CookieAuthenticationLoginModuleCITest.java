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
package com.wikantik.auth.login;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.Users;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.user.DeletedLoginRepository;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.FaultInjectingDataSource;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.testing.LogCapture;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.security.auth.Subject;
import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.security.auth.login.FailedLoginException;
import javax.security.auth.login.LoginException;
import javax.security.auth.spi.LoginModule;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.io.IOException;
import java.security.Principal;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link CookieAuthenticationLoginModule} covering paths not reached
 * by existing unit tests: {@code setLoginCookie}, {@code clearLoginCookie},
 * a successful cookie login, the IOException path, and the UnsupportedCallbackException path.
 */
@RequiresPostgres
class CookieAuthenticationLoginModuleCITest {

    private TestEngine engine;
    private Subject subject;
    private DataSource ds;
    private LoginTokenStore store;

    @BeforeEach
    void setUp() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        engine = new TestEngine( props );
        subject = new Subject();
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "login_token", "deleted_logins" );
        store = new LoginTokenStore( ds );
        engine.setManager( LoginTokenStore.class, store );
    }

    // --- login() returns false when no WikantikUID cookie is present ---

    @Test
    void testLoginReturnsFalseWhenNoUidCookie() throws LoginException {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( new Cookie[0] ).when( request ).getCookies();

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );
        assertFalse( module.login() );
        assertTrue( subject.getPrincipals().isEmpty() );
    }

    // --- login() returns false when no record exists ---

    @Test
    void testLoginReturnsFalseWhenCookieFileAbsent() throws LoginException {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final Cookie cookie = new Cookie( "WikantikUID", "nonexistent-uid-that-has-no-file" );
        Mockito.doReturn( new Cookie[]{ cookie } ).when( request ).getCookies();

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );
        assertFalse( module.login() );
    }

    // --- setLoginCookie creates a cookie file and login() can authenticate with it ---

    @Test
    void testSetLoginCookieThenLogin() throws LoginException {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();

        // Capture the cookie added to the response
        final Cookie[] capturedCookie = new Cookie[1];
        Mockito.doAnswer( invocation -> {
            capturedCookie[0] = invocation.getArgument( 0 );
            return null;
        } ).when( response ).addCookie( Mockito.any( Cookie.class ) );

        CookieAuthenticationLoginModule.setLoginCookie( engine, response, "janne" );
        assertNotNull( capturedCookie[0], "addCookie should have been called" );

        // Use the UID from the cookie to log in
        final String uid = capturedCookie[0].getValue();
        assertFalse( uid.isEmpty() );

        final HttpServletRequest loginRequest = HttpMockFactory.createHttpRequest();
        final Cookie uidCookie = new Cookie( "WikantikUID", uid );
        Mockito.doReturn( new Cookie[]{ uidCookie } ).when( loginRequest ).getCookies();

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, loginRequest );
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );
        assertTrue( module.login() );
        module.commit();

        final Set<Principal> principals = subject.getPrincipals();
        assertEquals( 1, principals.size() );
        assertEquals( "janne", principals.iterator().next().getName() );
    }

    private String issueCookie( final String login ) {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final Cookie[] captured = new Cookie[1];
        Mockito.doAnswer( invocation -> {
            captured[0] = invocation.getArgument( 0 );
            return null;
        } ).when( response ).addCookie( Mockito.any( Cookie.class ) );
        CookieAuthenticationLoginModule.setLoginCookie( engine, response, login );
        return captured[0].getValue();
    }

    private boolean cookieLogin( final String uid ) throws LoginException {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikUID", uid ) } ).when( request ).getCookies();
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( new Subject(), new WebContainerCallbackHandler( engine, request ), new HashMap<>(), new HashMap<>() );
        return module.login();
    }

    private Instant expiresOf( final String token ) throws Exception {
        try( Connection c = ds.getConnection(); var ps = c.prepareStatement( "SELECT expires FROM login_token WHERE token_hash = ?" ) ) {
            ps.setString( 1, LoginTokenStore.hash( token ) );
            try( ResultSet rs = ps.executeQuery() ) {
                assertTrue( rs.next(), "record exists" );
                return rs.getTimestamp( 1 ).toInstant();
            }
        }
    }

    @Test
    void issuedCookieSignsIn() throws Exception {
        assertTrue( cookieLogin( issueCookie( "janne" ) ) );
    }

    @Test
    void expiredRecordDoesNotSignIn() throws Exception {
        store.issue( "expired-token", "janne", LoginTokenStore.Origin.PASSWORD, Instant.now().minusSeconds( 5 ) );
        assertFalse( cookieLogin( "expired-token" ) );
    }

    @Test
    void useDoesNotExtendTheRecord() throws Exception {
        final String uid = issueCookie( "janne" );
        final Instant before = expiresOf( uid );
        assertTrue( cookieLogin( uid ) );
        assertTrue( cookieLogin( uid ) );
        assertEquals( before, expiresOf( uid ) );
    }

    @Test
    void issueWritesTheRecordWithTheGivenLifeAndOrigin() throws Exception {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final Cookie[] captured = new Cookie[1];
        Mockito.doAnswer( inv -> { captured[0] = inv.getArgument( 0 ); return null; } )
                .when( response ).addCookie( Mockito.any( Cookie.class ) );
        assertTrue( CookieAuthenticationLoginModule.issue( engine, response, "sso-user", true,
                LoginTokenStore.Origin.SSO, Duration.ofHours( 2 ) ) );
        assertEquals( 2 * 60 * 60, captured[0].getMaxAge() );
        final long secs = Duration.between( Instant.now(), expiresOf( captured[0].getValue() ) ).toSeconds();
        assertTrue( secs > 2 * 60 * 60 - 60 && secs <= 2 * 60 * 60, "expires about two hours out: " + secs );
        assertEquals( java.util.Optional.of( "sso-user" ), store.ownerOf( captured[0].getValue(), Instant.now() ) );
    }

    @Test
    void noStoreMeansNoCookieAndNoSignIn() throws Exception {
        final TestEngine bare = new TestEngine( TestEngine.getTestProperties() );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        assertFalse( CookieAuthenticationLoginModule.issue( bare, response, "janne", true,
                LoginTokenStore.Origin.PASSWORD, Duration.ofDays( 1 ) ) );
        Mockito.verify( response, Mockito.never() ).addCookie( Mockito.any( Cookie.class ) );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikUID", "whatever" ) } ).when( request ).getCookies();
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( new Subject(), new WebContainerCallbackHandler( bare, request ), new HashMap<>(), new HashMap<>() );
        assertFalse( module.login() );
    }

    @Test
    void loginFailsClosedWhenTheStoreThrows() throws Exception {
        final String uid = issueCookie( "janne" );
        final FaultInjectingDataSource faulty = new FaultInjectingDataSource( ds );
        faulty.failOn( 1, new IllegalStateException( "test: database down" ) );
        engine.setManager( LoginTokenStore.class, new LoginTokenStore( faulty ) );
        CookieAuthenticationLoginModule.LOOKUP_FAILURE_WARNS.reset();
        try( LogCapture log = new LogCapture( CookieAuthenticationLoginModule.class, Level.DEBUG ) ) {
            assertThrows( FailedLoginException.class, () -> cookieLogin( uid ) );

            final List< LogEvent > warns = log.at( Level.WARN );
            assertEquals( 1, warns.size(), "one WARN for the failed lookup: " + warns );
            assertTrue( warns.get( 0 ).getMessage().getFormattedMessage().contains( "test: database down" ),
                    warns.get( 0 ).getMessage().getFormattedMessage() );
            assertNull( warns.get( 0 ).getThrown(), "the WARN carries no stack trace; DEBUG has it" );
            assertTrue( log.at( Level.DEBUG ).stream().anyMatch( e -> e.getThrown() != null ),
                    "the stack trace is logged at DEBUG" );
        }
    }

    /** A made-up cookie during an outage must not grow the log at the caller's rate. */
    @Test
    void repeatedLookupFailuresWarnOnceAMinute() throws Exception {
        final DataSource down = Mockito.mock( DataSource.class );
        Mockito.when( down.getConnection() ).thenThrow( new java.sql.SQLException( "test: database down" ) );
        engine.setManager( LoginTokenStore.class, new LoginTokenStore( down ) );
        CookieAuthenticationLoginModule.LOOKUP_FAILURE_WARNS.reset();
        try( LogCapture log = new LogCapture( CookieAuthenticationLoginModule.class, Level.WARN ) ) {
            for( int i = 0; i < 5; i++ ) {
                assertThrows( FailedLoginException.class, () -> cookieLogin( "made-up-token" ) );
            }
            assertEquals( 1, log.at( Level.WARN ).size(), "five failures inside a minute give one WARN" );
        }
    }

    // --- a deleted account's remember-me records never sign it in again ---

    @Test
    void rememberedCookieOfADeletedLoginDoesNotSignIn() throws Exception {
        // Rows can outlive the deletion: a boot without the store, or 2.8.15 serving the same database, deletes
        // nothing from login_token. The tombstone (V065) is matched the way the deletion path matches it.
        final String uid = issueCookie( "gone-user" );
        new DeletedLoginRepository( new Jdbc( ds ) ).record( "Gone-User" );
        assertFalse( cookieLogin( uid ), "a tombstoned login must not sign in from a remembered cookie" );
    }

    @Test
    void rememberedCookieOfALiveLoginSignsInBesideATombstone() throws Exception {
        new DeletedLoginRepository( new Jdbc( ds ) ).record( "gone-user" );
        assertTrue( cookieLogin( issueCookie( "janne" ) ), "a live login still signs in" );
    }

    @Test
    void clearDeletesTheRecord() throws Exception {
        final String uid = issueCookie( "janne" );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikUID", uid ) } ).when( request ).getCookies();
        CookieAuthenticationLoginModule.clearLoginCookie( engine, request, HttpMockFactory.createHttpResponse() );
        assertTrue( store.ownerOf( uid, Instant.now() ).isEmpty() );
    }

    // --- remember-me cookie must not authenticate a locked/deactivated account ---

    @Test
    void testLockedUserCannotLoginViaCookie() throws Exception {
        // Create the remember-me cookie for janne while the account is active.
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final Cookie[] capturedCookie = new Cookie[1];
        Mockito.doAnswer( invocation -> {
            capturedCookie[0] = invocation.getArgument( 0 );
            return null;
        } ).when( response ).addCookie( Mockito.any( Cookie.class ) );

        CookieAuthenticationLoginModule.setLoginCookie( engine, response, Users.JANNE );
        assertNotNull( capturedCookie[0], "addCookie should have been called" );
        final String uid = capturedCookie[0].getValue();

        // Now lock the account (simulate deactivation via indefinite lock).
        final UserDatabase db = engine.getManager( UserManager.class ).getUserDatabase();
        final UserProfile profile = db.findByLoginName( Users.JANNE );
        final Calendar farFuture = Calendar.getInstance();
        farFuture.clear();
        farFuture.set( 9999, Calendar.DECEMBER, 31, 23, 59, 59 );
        profile.setLockExpiry( farFuture.getTime() );
        db.save( profile );

        // Attempt cookie re-auth with the previously valid cookie — must be rejected.
        final HttpServletRequest loginRequest = HttpMockFactory.createHttpRequest();
        final Cookie uidCookie = new Cookie( "WikantikUID", uid );
        Mockito.doReturn( new Cookie[]{ uidCookie } ).when( loginRequest ).getCookies();

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, loginRequest );
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( new Subject(), handler, new HashMap<>(), new HashMap<>() );
        assertThrows( FailedLoginException.class, module::login,
            "Remember-me cookie must not authenticate a locked account" );
    }

    // --- the remember-me cookie carries safe, navigation-surviving attributes ---

    @Test
    void testRememberMeCookieHasSafeAttributes() {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final Cookie[] captured = new Cookie[ 1 ];
        Mockito.doAnswer( inv -> { captured[ 0 ] = inv.getArgument( 0 ); return null; } )
                .when( response ).addCookie( Mockito.any( Cookie.class ) );

        // secure=false (plain-HTTP local dev): the cookie must still be issued, and
        // it must be httpOnly + SameSite=Lax + Path=/ so it is sent on top-level
        // navigations (a refresh after session loss) to silently re-authenticate.
        CookieAuthenticationLoginModule.setLoginCookie( engine, response, "janne", false );
        assertNotNull( captured[ 0 ], "addCookie should have been called" );
        assertEquals( "WikantikUID", captured[ 0 ].getName() );
        assertTrue( captured[ 0 ].isHttpOnly(), "remember-me cookie must be httpOnly" );
        assertFalse( captured[ 0 ].getSecure(), "Secure must follow request scheme (false on http)" );
        assertEquals( "/", captured[ 0 ].getPath() );
        assertEquals( "Lax", captured[ 0 ].getAttribute( "SameSite" ),
                "remember-me cookie must be SameSite=Lax, never Strict (Strict is withheld on refresh)" );

        // secure=true (behind HTTPS) sets the Secure flag.
        CookieAuthenticationLoginModule.setLoginCookie( engine, response, "janne", true );
        assertTrue( captured[ 0 ].getSecure(), "Secure must be set behind HTTPS" );
    }

    // --- clearLoginCookie removes the cookie file so subsequent login fails ---

    @Test
    void testClearLoginCookieDisablesSubsequentLogin() throws LoginException {
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final Cookie[] capturedCookie = new Cookie[1];
        Mockito.doAnswer( invocation -> {
            capturedCookie[0] = invocation.getArgument( 0 );
            return null;
        } ).when( response ).addCookie( Mockito.any( Cookie.class ) );

        CookieAuthenticationLoginModule.setLoginCookie( engine, response, "janne" );
        final String uid = capturedCookie[0].getValue();

        final HttpServletRequest clearRequest = HttpMockFactory.createHttpRequest();
        final Cookie uidCookie = new Cookie( "WikantikUID", uid );
        Mockito.doReturn( new Cookie[]{ uidCookie } ).when( clearRequest ).getCookies();

        // Reset the captured cookie so we can see what clearLoginCookie sets
        final Cookie[] clearedCookie = new Cookie[1];
        final HttpServletResponse clearResponse = HttpMockFactory.createHttpResponse();
        Mockito.doAnswer( invocation -> {
            clearedCookie[0] = invocation.getArgument( 0 );
            return null;
        } ).when( clearResponse ).addCookie( Mockito.any( Cookie.class ) );

        CookieAuthenticationLoginModule.clearLoginCookie( engine, clearRequest, clearResponse );

        // The logout cookie should have maxAge 0
        assertNotNull( clearedCookie[0] );
        assertEquals( 0, clearedCookie[0].getMaxAge() );

        // Attempting to log in with the old UID should now fail
        final HttpServletRequest loginRequest = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikUID", uid ) } )
               .when( loginRequest ).getCookies();

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, loginRequest );
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( new Subject(), handler, new HashMap<>(), new HashMap<>() );
        assertFalse( module.login() );
    }

    // --- IOException from CallbackHandler → LoginException ---

    @Test
    void testLoginThrowsLoginExceptionOnIOException() {
        final CallbackHandler handler = callbacks -> {
            throw new IOException( "simulated IO error" );
        };
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );
        assertThrows( LoginException.class, module::login );
    }

    // --- UnsupportedCallbackException from CallbackHandler → LoginException ---

    @Test
    void testLoginThrowsLoginExceptionOnUnsupportedCallback() {
        final CallbackHandler handler = callbacks -> {
            throw new UnsupportedCallbackException( callbacks[0] );
        };
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );
        assertThrows( LoginException.class, module::login );
    }

    // --- the provider session a single sign-on record came from ---

    @Test
    void aSingleSignOnRecordTellsTheRequestItsProviderSession() throws Exception {
        final ProviderSession from = new ProviderSession( "https://auth.example", "s1", "janne-sub", Instant.now() );
        final String token = CookieAuthenticationLoginModule.issueForSso( engine, HttpMockFactory.createHttpResponse(),
                "janne", true, Duration.ofHours( 1 ), new SsoLogin( from, "a.b.c" ) ).orElseThrow();
        assertEquals( "s1", store.ssoLoginOf( token ).orElseThrow().from().sid() );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikUID", token ) } ).when( request ).getCookies();
        final LoginModule module = new CookieAuthenticationLoginModule();
        module.initialize( new Subject(), new WebContainerCallbackHandler( engine, request ), new HashMap<>(), new HashMap<>() );
        assertTrue( module.login() );

        final var told = org.mockito.ArgumentCaptor.forClass( Object.class );
        Mockito.verify( request ).setAttribute( Mockito.eq( CookieAuthenticationLoginModule.SSO_LOGIN ), told.capture() );
        assertEquals( "janne-sub", ( ( SsoLogin ) told.getValue() ).from().subject() );
        assertEquals( "a.b.c", ( ( SsoLogin ) told.getValue() ).idToken() );
    }
}
