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
package com.wikantik;

import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.lang3.ArrayUtils;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.login.CookieAssertionLoginModule;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.ui.WikiServletFilter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.security.Principal;
import java.util.HashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

public class WikiSessionTest {

    static TestEngine m_engine = TestEngine.build();

    @Test
    void testRoles() throws Exception {
        Session session;
        Principal[] principals;

        // Test roles for guest session
        session = Wiki.session().guest( m_engine );
        principals = session.getRoles();
        Assertions.assertTrue(  session.isAnonymous() );
        Assertions.assertFalse( session.isAuthenticated() );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.ALL ) );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.ANONYMOUS ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.ASSERTED ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.AUTHENTICATED ) );

        // Test roles for anonymous session
        session = anonymousSession( m_engine );
        principals = session.getRoles();
        Assertions.assertTrue(  session.isAnonymous() );
        Assertions.assertFalse( session.isAuthenticated() );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.ALL ) );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.ANONYMOUS ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.ASSERTED ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.AUTHENTICATED ) );

        // Test roles for authenticated session
        session = authenticatedSession( m_engine,
                                        Users.JANNE,
                                        Users.JANNE_PASS );
        principals = session.getRoles();
        Assertions.assertFalse( session.isAnonymous() );
        Assertions.assertTrue(  session.isAuthenticated() );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.ALL ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.ANONYMOUS ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.ASSERTED ) );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.AUTHENTICATED ) );

        // Test roles for admin session
        session = adminSession( m_engine );
        principals = session.getRoles();
        Assertions.assertFalse( session.isAnonymous() );
        Assertions.assertTrue(  session.isAuthenticated() );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.ALL ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.ANONYMOUS ) );
        Assertions.assertFalse( ArrayUtils.contains( principals, Role.ASSERTED ) );
        Assertions.assertTrue(  ArrayUtils.contains( principals, Role.AUTHENTICATED ) );
    }

    // The three container-principal/cookie tests below use ISOLATED requests (their own
    // HttpSession id): every other test in this class shares HttpMockFactory's
    // "mock-session" WikiSession, and a shared session that is already authenticated (e.g.
    // as Administrator by testRoles) short-circuits login(), so these assertions became
    // order-dependent once surefire 3.6.0 started shuffling JUnit 5 methods under runOrder=random.
    @Test
    void testIPAddress() throws ServletException, IOException {
        final HttpServletRequest request;
        final Session wikiSession;

        // A naked HTTP request without userPrincipal/remoteUser should be anonymous
        request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        runSecurityFilter( m_engine, request );
        wikiSession = Wiki.session().find( m_engine, request );
        Assertions.assertTrue( wikiSession.isAnonymous());
    }

    @Test
    void testUserPrincipal() throws ServletException, IOException {
        final HttpServletRequest request;
        final Session wikiSession;

        // Changing the UserPrincipal value should cause the user to be authenticated...
        request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        Mockito.doReturn( new WikiPrincipal( "Fred Flintstone") ).when( request ).getUserPrincipal();
        runSecurityFilter( m_engine, request );
        wikiSession = Wiki.session().find( m_engine, request );
        Assertions.assertTrue( wikiSession.isAuthenticated());
        Assertions.assertEquals( "Fred Flintstone", wikiSession.getUserPrincipal().getName() );
    }

    @Test
    void testAssertionCookie() throws ServletException, IOException {
        final HttpServletRequest request;
        final Session wikiSession;

        // Adding the magic "assertion cookie" should  set asserted status.
        request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        final String cookieName = CookieAssertionLoginModule.PREFS_COOKIE_NAME;
        Mockito.doReturn( new Cookie[] { new Cookie( cookieName, "FredFlintstone" ) } ).when( request ).getCookies();
        runSecurityFilter( m_engine, request );
        wikiSession = Wiki.session().find( m_engine, request );
        Assertions.assertTrue( wikiSession.isAsserted());
        Assertions.assertEquals( "FredFlintstone", wikiSession.getUserPrincipal().getName() );
    }

    private static void withLoginTokenStore( final TestEngine engine ) {
        com.wikantik.jdbc.testing.PostgresTestDb.truncate( "login_token", "deleted_logins" );
        engine.setManager( com.wikantik.auth.login.LoginTokenStore.class,
                new com.wikantik.auth.login.LoginTokenStore( com.wikantik.jdbc.testing.PostgresTestDb.createDataSource() ) );
    }

    @Test
    @com.wikantik.jdbc.testing.RequiresPostgres
    void testAuthenticationCookieDefaults() throws ServletException, IOException, WikiException {
        final HttpServletRequest request;
        final Session wikiSession;
        m_engine = new TestEngine( TestEngine.getTestProperties() );
        withLoginTokenStore( m_engine );

        // Set the authentication cookie first
        HttpServletResponse response = HttpMockFactory.createHttpResponse();
        CookieAuthenticationLoginModule.setLoginCookie( m_engine, response, "Fred Flintstone" );
        final ArgumentCaptor< Cookie > captor = ArgumentCaptor.forClass( Cookie.class );
        Mockito.verify( response ).addCookie( captor.capture() );
        final String uid = captor.getValue().getValue();

        // Adding the magic "authentication cookie" should NOT count as authenticated in the default case
        // (because cookie authentication is OFF).
        request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( new Cookie[] { new Cookie( "WikantikUID", uid ) } ).when( request ).getCookies();
        runSecurityFilter( m_engine, request );
        wikiSession = Wiki.session().find( m_engine, request );
        Assertions.assertTrue( wikiSession.isAnonymous());
        Assertions.assertFalse( wikiSession.isAuthenticated());
        Assertions.assertEquals( "127.0.0.1", wikiSession.getUserPrincipal().getName() );

        // Clear the authentication cookie
        response = HttpMockFactory.createHttpResponse();
        CookieAuthenticationLoginModule.clearLoginCookie( m_engine, request, response );
    }

    @Test
    @com.wikantik.jdbc.testing.RequiresPostgres
    void testAuthenticationCookieWhenOn() throws WikiException, ServletException, IOException {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( AuthenticationManager.PROP_ALLOW_COOKIE_AUTH, "true" );
        m_engine = new TestEngine( props );
        withLoginTokenStore( m_engine );

        final HttpServletRequest request;
        final Session wikiSession;

        // Set the authentication cookie first
        HttpServletResponse response = HttpMockFactory.createHttpResponse();
        CookieAuthenticationLoginModule.setLoginCookie( m_engine, response, "Fred Flintstone" );
        final ArgumentCaptor< Cookie > captor = ArgumentCaptor.forClass( Cookie.class );
        Mockito.verify( response ).addCookie( captor.capture() );
        final String uid = captor.getValue().getValue();

        // Adding the magic "authentication cookie" should count as authenticated
        request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( new Cookie[] { new Cookie( "WikantikUID", uid ) } ).when( request ).getCookies();
        runSecurityFilter( m_engine, request );
        wikiSession = Wiki.session().find( m_engine, request );
        Assertions.assertFalse( wikiSession.isAnonymous() );
        Assertions.assertTrue( wikiSession.isAuthenticated() );
        Assertions.assertEquals( "Fred Flintstone", wikiSession.getUserPrincipal().getName() );

        // Clear the authentication cookie
        response = HttpMockFactory.createHttpResponse();
        CookieAuthenticationLoginModule.clearLoginCookie( m_engine, request, response );
    }

    /**
     * Creates an anonymous user session.
     * @param engine the wiki engine
     * @return the new session
     * @throws Exception session not anonymous.
     */
    public static Session anonymousSession( final TestEngine engine ) throws Exception {
        // Build anon session
        final HttpSession httpSession = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "mock-session-anon-" + java.util.UUID.randomUUID() ).when( httpSession ).getId();
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( httpSession ).when( request ).getSession();

        // Log in
        runSecurityFilter( engine, request );

        // Make sure the user is actually anonymous
        final Session session = Wiki.session().find( engine, request );
        if ( !session.isAnonymous() ) {
            throw new IllegalStateException( "Session is not anonymous." );
        }
        return session;
    }

    public static Session assertedSession( final TestEngine engine, final String name ) throws Exception {
        return assertedSession( engine, name, new Principal[0] );
    }

    public static Session assertedSession( final TestEngine engine, final String name, final Principal[] roles ) throws Exception {
        // We can use cookies right?
        if ( !engine.getManager( AuthenticationManager.class ).allowsCookieAssertions() ) {
            throw new IllegalStateException( "Couldn't set up asserted user: login config doesn't allow cookies." );
        }

        // Build anon session
        final HttpSession session = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "mock-session-asserted" ).when( session ).getId();
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( session ).when( request ).getSession();
        Mockito.doReturn( session ).when( request ).getSession( Mockito.anyBoolean() );
        final Set< String > r = new HashSet<>();
        for( final Principal role : roles ) {
            r.add( role.getName() );
        }
        Mockito.doAnswer( invocation -> r.contains( invocation.getArguments()[0].toString() ) ).when( request ).isUserInRole( Mockito.anyString() );

        // Set cookie
        final Cookie cookie = new Cookie( CookieAssertionLoginModule.PREFS_COOKIE_NAME, name );
        Mockito.doReturn( new Cookie[] { cookie } ).when( request ).getCookies();

        // Log in
        runSecurityFilter( engine, request );

        // Make sure the user is actually asserted
        return Wiki.session().find( engine, request );
    }

    public static Session adminSession( final TestEngine engine ) throws Exception {
        return authenticatedSession( engine, Users.ADMIN, Users.ADMIN_PASS );
    }

    public static Session authenticatedSession( final TestEngine engine, final String id, final String password ) throws Exception {
        // Build anon session
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();

        // Log in as anon
        runSecurityFilter(engine, request);

        // Log in the user with credentials
        final Session session = Wiki.session().find( engine, request );
        engine.getManager( AuthenticationManager.class ).login( session, request, id, password );

        // Make sure the user is actually authenticated
        if ( !session.isAuthenticated() ) {
            throw new IllegalStateException( "Could not log in authenticated user '" + id + "'" );
        }
        return session;
    }

    public static Session containerAuthenticatedSession( final TestEngine engine, final String id, final Principal[] roles ) throws Exception {
        // Build container session
        final HttpSession httpSession = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "mock-session-cauth" ).when( httpSession ).getId();
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        Mockito.doReturn( httpSession ).when( request ).getSession();
        Mockito.doReturn( httpSession ).when( request ).getSession( Mockito.anyBoolean() );
        final Set< String > r = new HashSet<>();
        for( final Principal role : roles ) {
            r.add( role.getName() );
        }
        Mockito.doAnswer( invocation -> r.contains( invocation.getArguments()[0].toString() ) ).when( request ).isUserInRole( Mockito.anyString() );
        Mockito.doReturn( new WikiPrincipal( id ) ).when( request ).getUserPrincipal();

        // Log in
        runSecurityFilter( engine, request );

        // Make sure the user is actually authenticated
        final Session session = Wiki.session().find( engine, request );
        if ( !session.isAuthenticated() ) {
            throw new IllegalStateException( "Could not log in authenticated user '" + id + "'" );
        }
        return session;
    }

    // ---------------------------------------------------------------------------
    // Session-leak fix tests (TDD — written before the fix; first test fails on
    // current code because getWikiSession() calls no-arg getSession() unconditionally)
    // ---------------------------------------------------------------------------

    /**
     * Fully-anonymous request (no session, no principal, no cookies) must NOT call
     * no-arg getSession() and must NOT register an entry in SessionMonitor.
     * This verifies the fix for the confirmed 560K-session memory leak.
     */
    @Test
    void anonymousRequestDoesNotCreateOrRegisterSession() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        // No existing session
        Mockito.doReturn( null ).when( request ).getSession( false );
        // No container/API-key principal
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        // No cookies
        Mockito.doReturn( null ).when( request ).getCookies();
        // Locale so cachedLocale can be set
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();

        final SessionMonitor monitor = SessionMonitor.getInstance( m_engine );
        final int sessionsBefore = monitor.sessions();

        final Session result = WikiSession.getWikiSession( m_engine, request );

        // Must return a non-null anonymous/guest session
        Assertions.assertNotNull( result, "Should return a non-null guest session" );
        Assertions.assertFalse( result.isAuthenticated(), "Guest session must not be authenticated" );

        // Must NOT have grown the SessionMonitor registration count
        final int sessionsAfter = monitor.sessions();
        Assertions.assertEquals( sessionsBefore, sessionsAfter,
            "Anonymous request must not register a new entry in SessionMonitor" );

        // The critical invariant: no-arg getSession() must NEVER be called (it creates an HttpSession)
        Mockito.verify( request, Mockito.never() ).getSession();
    }

    /**
     * A request that already HAS an HttpSession should still take the session-creating
     * branch so the SessionMonitor stays consistent with existing behavior.
     */
    @Test
    void requestWithExistingSessionStillRegisters() {
        final HttpSession existingSession = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "existing-session-abc" ).when( existingSession ).getId();

        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        // getSession(false) returns the pre-existing session
        Mockito.doReturn( existingSession ).when( request ).getSession( false );
        // No-arg getSession() also returns the same session (consistent)
        Mockito.doReturn( existingSession ).when( request ).getSession();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( null ).when( request ).getCookies();
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();

        final SessionMonitor monitor = SessionMonitor.getInstance( m_engine );
        final int sessionsBefore = monitor.sessions();

        final Session result = WikiSession.getWikiSession( m_engine, request );

        Assertions.assertNotNull( result, "Should return a session" );
        // SessionMonitor should have gained an entry (or found existing one) — count must not drop
        final int sessionsAfter = monitor.sessions();
        Assertions.assertTrue( sessionsAfter >= sessionsBefore,
            "Existing-session request must not shrink the SessionMonitor count" );
    }

    /**
     * A request with a non-null UserPrincipal must take the session-creating branch —
     * i.e., no-arg getSession() IS called (current behavior preserved for auth requests).
     */
    @Test
    void requestWithUserPrincipalStillCreatesSession() {
        final HttpSession newSession = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "principal-session-xyz" ).when( newSession ).getId();

        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getSession( false );
        Mockito.doReturn( newSession ).when( request ).getSession();
        Mockito.doReturn( new WikiPrincipal( "ApiKeyUser" ) ).when( request ).getUserPrincipal();
        Mockito.doReturn( null ).when( request ).getCookies();
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();

        WikiSession.getWikiSession( m_engine, request );

        // Verify the no-arg getSession() WAS called (session-creating branch)
        Mockito.verify( request, Mockito.atLeastOnce() ).getSession();
    }

    /**
     * A request carrying the asserted-name cookie must take the session-creating branch.
     */
    @Test
    void assertedNameCookieStillCreatesSession() {
        final HttpSession newSession = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "asserted-session-xyz" ).when( newSession ).getId();

        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getSession( false );
        Mockito.doReturn( newSession ).when( request ).getSession();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        // The asserted-name cookie is present
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikAssertedName", "FredFlintstone" ) } )
               .when( request ).getCookies();
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();

        WikiSession.getWikiSession( m_engine, request );

        // Verify the no-arg getSession() WAS called (session-creating branch)
        Mockito.verify( request, Mockito.atLeastOnce() ).getSession();
    }

    /**
     * A stateless API-key request (getAuthType() == "API_KEY") must NOT create or register
     * a persistent HttpSession — authorization is enforced at the access filter and the
     * WikiSession is an incidental guest. Closes the token-path session leak (real bearer
     * clients send no cookie, so each call would otherwise mint a fresh session).
     */
    @Test
    void apiKeyRequestDoesNotCreateOrRegisterSession() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getSession( false );
        Mockito.doReturn( new WikiPrincipal( "key:curator" ) ).when( request ).getUserPrincipal();
        Mockito.doReturn( ApiKeyPrincipalRequest.AUTH_TYPE ).when( request ).getAuthType();
        Mockito.doReturn( null ).when( request ).getCookies();
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();

        final SessionMonitor monitor = SessionMonitor.getInstance( m_engine );
        final int sessionsBefore = monitor.sessions();

        final Session result = WikiSession.getWikiSession( m_engine, request );

        Assertions.assertNotNull( result, "Should return a non-null guest session" );
        Assertions.assertFalse( result.isAuthenticated(), "Incidental guest must not be authenticated" );
        Assertions.assertEquals( sessionsBefore, monitor.sessions(),
            "API-key request must not register a SessionMonitor entry" );
        Mockito.verify( request, Mockito.never() ).getSession();
    }

    /**
     * A verified-key request is stateless even when it carries an identity cookie or another user's HttpSession:
     * it must never create, join or register a session (the cookie is not the key's credential).
     */
    @Test
    void aKeyRequestWithIdentityCookiesAndASessionStillGetsNoSession() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( Mockito.mock( HttpSession.class ) ).when( request ).getSession( false );
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( ApiKeyPrincipalRequest.AUTH_TYPE ).when( request ).getAuthType();
        Mockito.doReturn( new Object() ).when( request ).getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD );
        Mockito.doReturn( new jakarta.servlet.http.Cookie[] { new jakarta.servlet.http.Cookie( "WikantikUID", "x" ) } )
            .when( request ).getCookies();
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();
        final SessionMonitor monitor = SessionMonitor.getInstance( m_engine );
        final int before = monitor.sessions();

        final Session result = WikiSession.getWikiSession( m_engine, request );

        Assertions.assertFalse( result.isAuthenticated() );
        Assertions.assertEquals( before, monitor.sessions() );
        Mockito.verify( request, Mockito.never() ).getSession();
    }

    /**
     * A Basic-auth request that names a session (here a stale cookie) must take the session-creating branch:
     * BasicAuthFilter does find()-then-login on the returned session, so it must resolve to a persistent
     * registered session, never the shared transient guest (which login would corrupt).
     */
    @Test
    void basicAuthRequestNamingASessionCreatesSession() {
        final HttpSession newSession = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "basic-session-xyz" ).when( newSession ).getId();

        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getSession( false );
        Mockito.doReturn( newSession ).when( request ).getSession();
        Mockito.doReturn( "stale-session-id" ).when( request ).getRequestedSessionId();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( null ).when( request ).getCookies();
        Mockito.doReturn( "Basic dXNlcjpwYXNz" ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();

        WikiSession.getWikiSession( m_engine, request );

        // Session-creating branch: no-arg getSession() WAS called.
        Mockito.verify( request, Mockito.atLeastOnce() ).getSession();
    }

    /**
     * A cookieless Basic request outside BasicAuthFilter's paths authenticates nothing: it resolves to the
     * anonymous transient guest and creates no HttpSession.
     */
    @Test
    void cookielessBasicRequestWithoutARequestScopedSessionIsAnonymousAndCreatesNoSession() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getSession( false );
        Mockito.doReturn( null ).when( request ).getRequestedSessionId();
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( null ).when( request ).getCookies();
        Mockito.doReturn( "Basic dXNlcjpwYXNz" ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();
        final int before = SessionMonitor.getInstance( m_engine ).sessions();

        final Session result = WikiSession.getWikiSession( m_engine, request );

        Assertions.assertFalse( result.isAuthenticated() );
        Assertions.assertEquals( before, SessionMonitor.getInstance( m_engine ).sessions() );
        Mockito.verify( request, Mockito.never() ).getSession();
        Mockito.verify( request, Mockito.never() ).getSession( true );
    }

    /**
     * The request-scoped session of a stateless request wins for that request, creates no HttpSession, is
     * registered nowhere in the session monitor, and leaves the event dispatcher when it is closed.
     */
    @Test
    void requestScopedSessionResolvesForItsRequestOnlyAndLeavesTheDispatcherOnClose() {
        final java.util.Map< String, Object > attrs = new java.util.HashMap<>();
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doAnswer( inv -> attrs.put( inv.getArgument( 0 ), inv.getArgument( 1 ) ) ).when( request )
            .setAttribute( Mockito.anyString(), Mockito.any() );
        Mockito.doAnswer( inv -> attrs.get( ( String ) inv.getArgument( 0 ) ) ).when( request ).getAttribute( Mockito.anyString() );
        Mockito.doAnswer( inv -> attrs.remove( ( String ) inv.getArgument( 0 ) ) ).when( request ).removeAttribute( Mockito.anyString() );
        Mockito.doReturn( "Basic dXNlcjpwYXNz" ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( Locale.ROOT ).when( request ).getLocale();
        final int before = SessionMonitor.getInstance( m_engine ).sessions();
        final com.wikantik.auth.SessionEventDispatcher dispatcher = com.wikantik.auth.SessionEventDispatcher.forEngine(
            m_engine, m_engine.getManager( com.wikantik.auth.authorize.GroupManager.class ),
            m_engine.getManager( com.wikantik.auth.AuthenticationManager.class ),
            m_engine.getManager( com.wikantik.auth.UserManager.class ) );

        final WikiSession scoped = ( WikiSession ) RequestScopedSessions.open( m_engine, request );

        Assertions.assertTrue( RequestScopedSessions.isBoundTo( scoped, request ) );
        Assertions.assertFalse( scoped.isAuthenticated() );
        Assertions.assertSame( scoped, WikiSession.getWikiSession( m_engine, request ) );
        Assertions.assertTrue( dispatcher.isRegistered( scoped ), "a login on it must reach it while the request runs" );
        final HttpServletRequest otherRequest = Mockito.mock( HttpServletRequest.class );
        final WikiSession other = ( WikiSession ) RequestScopedSessions.open( m_engine, otherRequest );
        Assertions.assertNotSame( scoped, other, "every request gets its own session" );
        Assertions.assertFalse( RequestScopedSessions.isBoundTo( scoped, otherRequest ), "bound to its own request only" );
        dispatcher.unregister( other );

        RequestScopedSessions.close( request );

        Assertions.assertFalse( dispatcher.isRegistered( scoped ) );
        Assertions.assertNull( attrs.get( RequestScopedSessions.ATTRIBUTE ) );
        Assertions.assertFalse( RequestScopedSessions.isBoundTo( scoped, request ) );
        Assertions.assertEquals( before, SessionMonitor.getInstance( m_engine ).sessions() );
        Mockito.verify( request, Mockito.never() ).getSession();
        Mockito.verify( request, Mockito.never() ).getSession( true );
        RequestScopedSessions.close( request );   // idempotent
    }

    // ---------------------------------------------------------------------------
    // End session-leak fix tests
    // ---------------------------------------------------------------------------

    /**
     * "Scaffolding" method that runs the session security filter on a mock request.
     *
     * @param engine the wiki engine
     * @param request the mock request to pass itnto the
     * @throws ServletException error building servlet context or running the request through it
     * @throws IOException error building servlet context or running the request through it
     */
    private static void runSecurityFilter( final WikiEngine engine, final HttpServletRequest request) throws ServletException, IOException {
        // Create a mock servlet context and stash the wiki engine in it
        final ServletContext servletCtx = HttpMockFactory.createServletContext( "JSPWiki" );
        Mockito.doReturn( engine ).when( servletCtx ).getAttribute( "com.wikantik.WikiEngine" );

        // Create a mock filter configuration and add the servlet context we just created
        final FilterConfig filterConfig = HttpMockFactory.createFilterConfig( servletCtx );

        // Create the security filter and run the request  through it
        final WikiServletFilter filter = new WikiServletFilter();
        final FilterChain chain = HttpMockFactory.createFilterChain();
        filter.init( filterConfig );
        filter.doFilter( request, null, chain );
    }

}
