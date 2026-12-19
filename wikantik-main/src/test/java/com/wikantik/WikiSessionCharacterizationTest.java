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

import com.wikantik.api.core.Session;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.security.Principal;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Characterization of {@link WikiSession} behavior not pinned by the other session tests: the message
 * store, the anti-CSRF token, {@link WikiSession#refreshUserProfile()}, logout removal and the
 * guest-versus-persistent request classification of {@link WikiSession#getWikiSession}.
 */
class WikiSessionCharacterizationTest {

    private static TestEngine engine;

    @BeforeAll
    static void startEngine() {
        engine = TestEngine.build();
    }

    @AfterEach
    void clearGuest() {
        WikiSession.removeCurrentGuestSession();
    }

    private static WikiSession bareSession() {
        return new WikiSession( Mockito.mock( GroupManager.class ), Mockito.mock( UserManager.class ),
                Mockito.mock( AuthenticationManager.class ) );
    }

    // ----- messages ---------------------------------------------------------------------------

    @Test
    void messagesDefaultToTheAllTopicAndDeduplicate() {
        final WikiSession s = bareSession();
        assertEquals( 0, s.getMessages().length );
        s.addMessage( "one" );
        s.addMessage( "one" );
        s.addMessage( "two" );
        assertArrayEquals( new String[]{ "one", "two" }, s.getMessages() );
        assertArrayEquals( new String[]{ "one", "two" }, s.getMessages( "*" ) );
    }

    @Test
    void messagesAreSeparatedByTopicAndNullMessageBecomesEmptyString() {
        final WikiSession s = bareSession();
        s.addMessage( "t1", "a" );
        s.addMessage( "t2", null );
        assertArrayEquals( new String[]{ "a" }, s.getMessages( "t1" ) );
        assertArrayEquals( new String[]{ "" }, s.getMessages( "t2" ) );
        assertEquals( 0, s.getMessages( "missing" ).length );
        assertEquals( 0, s.getMessages().length );
    }

    @Test
    void nullTopicIsRejected() {
        assertThrows( IllegalArgumentException.class, () -> bareSession().addMessage( null, "x" ) );
    }

    @Test
    void clearMessagesByTopicAndAll() {
        final WikiSession s = bareSession();
        s.addMessage( "t1", "a" );
        s.addMessage( "t2", "b" );
        s.clearMessages( "t1" );
        s.clearMessages( "never-used" );
        assertEquals( 0, s.getMessages( "t1" ).length );
        assertArrayEquals( new String[]{ "b" }, s.getMessages( "t2" ) );
        s.clearMessages();
        assertEquals( 0, s.getMessages( "t2" ).length );
    }

    // ----- identity accessors -----------------------------------------------------------------

    @Test
    void guestSessionHasTokenGuestPrincipalsAndRoles() {
        final Session guest = WikiSession.guestSession( engine );
        assertNotNull( guest.antiCsrfToken() );
        assertNotEquals( guest.antiCsrfToken(), WikiSession.guestSession( engine ).antiCsrfToken() );
        assertEquals( WikiPrincipal.GUEST, guest.getUserPrincipal() );
        assertEquals( WikiPrincipal.GUEST, guest.getLoginPrincipal() );
        assertTrue( guest.hasPrincipal( Role.ANONYMOUS ) );
        assertTrue( guest.hasPrincipal( Role.ALL ) );
        assertEquals( Session.ANONYMOUS, guest.getStatus() );
        assertTrue( guest.isAnonymous() );
        assertFalse( guest.isAsserted() );
        assertFalse( guest.isAuthenticated() );
        assertEquals( 1, guest.getPrincipals().length, "only the user principal, no roles" );
        assertEquals( WikiPrincipal.GUEST, guest.getPrincipals()[ 0 ] );
        assertEquals( Locale.getDefault(), guest.getLocale() );
    }

    @Test
    void sessionWhoseUserPrincipalIsAnIpAddressIsAnonymousEvenWithoutAnonymousRole() {
        final WikiSession s = bareSession();
        s.getSubject().getPrincipals().add( new WikiPrincipal( "10.1.2.3" ) );
        s.actionPerformed( new com.wikantik.event.WikiSecurityEvent( this,
                com.wikantik.event.WikiSecurityEvent.LOGIN_ASSERTED, new WikiPrincipal( "10.1.2.3" ), s ) );
        assertTrue( s.isAnonymous() );
        assertTrue( s.isAsserted() );
        assertFalse( s.isAuthenticated() );
    }

    @Test
    void authenticatedRoleIsAddedLazilyForNonAnonymousNonAssertedSession() {
        final WikiSession s = bareSession();
        s.getSubject().getPrincipals().add( new WikiPrincipal( "bob" ) );
        assertFalse( s.hasPrincipal( Role.AUTHENTICATED ) );
        assertTrue( s.isAuthenticated() );
        assertTrue( s.hasPrincipal( Role.AUTHENTICATED ) );
    }

    @Test
    void getRolesAreSortedAndExcludeUserPrincipals() {
        final WikiSession s = bareSession();
        s.getSubject().getPrincipals().add( Role.AUTHENTICATED );
        s.getSubject().getPrincipals().add( Role.ALL );
        s.getSubject().getPrincipals().add( new com.wikantik.auth.GroupPrincipal( "Zed" ) );
        s.getSubject().getPrincipals().add( new com.wikantik.auth.GroupPrincipal( "Alpha" ) );
        s.getSubject().getPrincipals().add( new WikiPrincipal( "bob" ) );
        final Principal[] roles = s.getRoles();
        assertEquals( 4, roles.length );
        for ( int i = 1; i < roles.length; i++ ) {
            assertTrue( com.wikantik.auth.WikiPrincipal.COMPARATOR.compare( roles[ i - 1 ], roles[ i ] ) <= 0 );
        }
        assertEquals( 1, s.getPrincipals().length );
        assertEquals( "bob", s.getPrincipals()[ 0 ].getName() );
    }

    // ----- refreshUserProfile ----------------------------------------------------------------

    private static WikiSession authenticatedWithDatabase( final UserDatabase db ) {
        final UserManager um = Mockito.mock( UserManager.class );
        Mockito.when( um.getUserDatabase() ).thenReturn( db );
        final GroupManager gm = Mockito.mock( GroupManager.class );
        Mockito.when( gm.getRoles() ).thenReturn( new Principal[ 0 ] );
        final WikiSession s = new WikiSession( gm, um, Mockito.mock( AuthenticationManager.class ) );
        final WikiPrincipal login = new WikiPrincipal( "bob", WikiPrincipal.LOGIN_NAME );
        s.actionPerformed( new com.wikantik.event.WikiSecurityEvent( s,
                com.wikantik.event.WikiSecurityEvent.LOGIN_AUTHENTICATED, login, s ) );
        return s;
    }

    @Test
    void refreshUserProfileReplacesStaleNamePrincipalsAndUserPrincipal() throws Exception {
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        final UserProfile profile = Mockito.mock( UserProfile.class );
        Mockito.when( profile.getLoginName() ).thenReturn( "bob" );
        Mockito.when( db.findByLoginName( "bob" ) ).thenReturn( profile );
        final WikiPrincipal oldFull = new WikiPrincipal( "Old Name", WikiPrincipal.FULL_NAME );
        final WikiPrincipal oldWiki = new WikiPrincipal( "OldName", WikiPrincipal.WIKI_NAME );
        Mockito.when( db.getPrincipals( "bob" ) ).thenReturn( new Principal[]{ oldFull, oldWiki } );
        final WikiSession s = authenticatedWithDatabase( db );
        assertEquals( oldFull, s.getUserPrincipal() );

        final WikiPrincipal newFull = new WikiPrincipal( "New Name", WikiPrincipal.FULL_NAME );
        final WikiPrincipal newWiki = new WikiPrincipal( "NewName", WikiPrincipal.WIKI_NAME );
        Mockito.when( db.getPrincipals( "bob" ) ).thenReturn( new Principal[]{ newWiki, newFull } );
        s.refreshUserProfile();

        assertEquals( newFull, s.getUserPrincipal() );
        assertFalse( s.hasPrincipal( oldFull ) );
        assertFalse( s.hasPrincipal( oldWiki ) );
        assertTrue( s.hasPrincipal( newFull ) );
        assertTrue( s.hasPrincipal( newWiki ) );
        assertTrue( s.hasPrincipal( s.getLoginPrincipal() ), "login principal is untouched" );
        assertTrue( s.hasPrincipal( Role.AUTHENTICATED ) );
    }

    @Test
    void refreshUserProfileIsNoOpForAnonymousSession() {
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        final WikiSession s = bareSession();
        s.invalidate();
        s.refreshUserProfile();
        assertEquals( WikiPrincipal.GUEST, s.getUserPrincipal() );
        Mockito.verifyNoInteractions( db );
    }

    @Test
    void nonWikiPrincipalBecomesUserPrincipalOnlyUntilAWikiPrincipalArrives() throws Exception {
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        final UserProfile profile = Mockito.mock( UserProfile.class );
        Mockito.when( profile.getLoginName() ).thenReturn( "bob" );
        Mockito.when( db.findByLoginName( "bob" ) ).thenReturn( profile );
        final Principal plain = () -> "plain";
        final WikiPrincipal wiki = new WikiPrincipal( "BobWiki", WikiPrincipal.WIKI_NAME );
        Mockito.when( db.getPrincipals( "bob" ) ).thenReturn( new Principal[]{ plain, wiki } );
        final WikiSession s = authenticatedWithDatabase( db );
        // the login principal is a WikiPrincipal, so neither a plain nor a wiki-name principal displaces it
        assertEquals( new WikiPrincipal( "bob", WikiPrincipal.LOGIN_NAME ), s.getUserPrincipal() );
        assertTrue( s.hasPrincipal( plain ) );
        assertTrue( s.hasPrincipal( wiki ) );
    }

    // ----- logout and request classification --------------------------------------------------

    @Test
    void removeWikiSessionRejectsNullArguments() {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        assertThrows( IllegalArgumentException.class, () -> WikiSession.removeWikiSession( null, request ) );
        assertThrows( IllegalArgumentException.class, () -> WikiSession.removeWikiSession( engine, null ) );
    }

    @Test
    void removeWikiSessionDropsTheMonitoredSessionAndTheThreadGuest() {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        final Session before = WikiSession.getWikiSession( engine, request );
        final Session guestBefore = WikiSession.getWikiSession( engine, null );
        WikiSession.removeWikiSession( engine, request );
        assertNotSame( before, WikiSession.getWikiSession( engine, request ) );
        assertNotSame( guestBefore, WikiSession.getWikiSession( engine, null ) );
    }

    private static HttpServletRequest anonymousRequest() {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        Mockito.doReturn( null ).when( request ).getSession( Mockito.anyBoolean() );
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( null ).when( request ).getCookies();
        Mockito.doReturn( Locale.FRANCE ).when( request ).getLocale();
        return request;
    }

    private static boolean sharesThreadGuest( final HttpServletRequest request ) {
        final Session s = WikiSession.getWikiSession( engine, request );
        return s == WikiSession.getWikiSession( engine, null );
    }

    @Test
    void provablyAnonymousRequestSharesTheThreadGuestAndCarriesItsLocale() {
        final HttpServletRequest request = anonymousRequest();
        final Session s = WikiSession.getWikiSession( engine, request );
        assertSame( WikiSession.getWikiSession( engine, null ), s );
        assertEquals( Locale.FRANCE, s.getLocale() );
        Mockito.verify( request, Mockito.never() ).getSession();
    }

    @Test
    void unrelatedCookiesStayAnonymous() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( new Cookie[]{ new Cookie( "theme", "dark" ) } ).when( request ).getCookies();
        assertTrue( sharesThreadGuest( request ) );
    }

    @Test
    void existingHttpSessionRequiresPersistentSession() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( HttpMockFactory.createHttpSession( "own-" + java.util.UUID.randomUUID() ) )
                .when( request ).getSession( false );
        Mockito.doReturn( request.getSession( false ) ).when( request ).getSession();
        assertFalse( sharesThreadGuest( request ) );
    }

    @Test
    void boundContainerPrincipalRequiresPersistentSession() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( ( Principal ) () -> "container-user" ).when( request ).getUserPrincipal();
        assertFalse( sharesThreadGuest( request ) );
    }

    @Test
    void apiKeyPrincipalDoesNotRequirePersistentSession() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( ( Principal ) () -> "key-user" ).when( request ).getUserPrincipal();
        Mockito.doReturn( ApiKeyPrincipalRequest.AUTH_TYPE ).when( request ).getAuthType();
        assertTrue( sharesThreadGuest( request ) );
    }

    @Test
    void verifiedCredentialRequestIsStatelessDespiteSessionAndCookies() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( ApiKeyPrincipalRequest.AUTH_TYPE ).when( request ).getAuthType();
        Mockito.doReturn( new Object() ).when( request ).getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD );
        Mockito.doReturn( HttpMockFactory.createHttpSession( "own-" + java.util.UUID.randomUUID() ) )
                .when( request ).getSession( false );
        Mockito.doReturn( new Cookie[]{ new Cookie( "WikantikUID", "x" ) } ).when( request ).getCookies();
        assertTrue( sharesThreadGuest( request ) );
    }

    @Test
    void basicAuthorizationHeaderNamingASessionRequiresPersistentSessionCaseInsensitively() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( "bAsIc dXNlcjpwdw==" ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( "stale-session-id" ).when( request ).getRequestedSessionId();
        assertFalse( sharesThreadGuest( request ) );
    }

    /** A cookieless Basic request logs in on its own request-scoped session (BasicAuthFilter), never through here. */
    @Test
    void cookielessBasicAuthorizationHeaderAloneStaysAnonymous() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( "Basic dXNlcjpwdw==" ).when( request ).getHeader( "Authorization" );
        assertTrue( sharesThreadGuest( request ) );
    }

    @Test
    void bearerAuthorizationHeaderStaysAnonymous() {
        final HttpServletRequest request = anonymousRequest();
        Mockito.doReturn( "Bearer abc" ).when( request ).getHeader( "Authorization" );
        assertTrue( sharesThreadGuest( request ) );
    }

    @Test
    void everyIdentityCookieRequiresPersistentSession() {
        for ( final String name : new String[]{ "WikantikAssertedName", "JSPWikiAssertedName", "WikantikUID", "JSPWikiUID" } ) {
            final HttpServletRequest request = anonymousRequest();
            Mockito.doReturn( new Cookie[]{ new Cookie( "other", "1" ), new Cookie( name, "v" ) } )
                    .when( request ).getCookies();
            assertFalse( sharesThreadGuest( request ), name + " must force a persistent session" );
        }
    }

    @Test
    void persistentSessionIsBoundToEngineAndRequestLocale() {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/wiki/" );
        Mockito.doReturn( Locale.GERMANY ).when( request ).getLocale();
        final Session s = WikiSession.getWikiSession( engine, request );
        assertEquals( Locale.GERMANY, s.getLocale() );
        assertSame( s, WikiSession.getWikiSession( engine, request ), "monitor returns the same session" );
    }
}
