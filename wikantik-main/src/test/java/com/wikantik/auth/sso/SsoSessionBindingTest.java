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
package com.wikantik.auth.sso;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.DefaultAuthenticationManager;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.auth.login.ProviderSession;
import com.wikantik.auth.login.SsoLogin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.spi.LoginModule;
import java.security.Principal;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/** Every sign-in that came from the identity provider, at once or by a remember-me record, is tied to its session there. */
class SsoSessionBindingTest {

    private static final String REALM = "https://auth.example/realms/accounts";
    private static final Instant SIGNED_IN = Instant.now().minusSeconds( 2 ).truncatedTo( java.time.temporal.ChronoUnit.SECONDS );
    private static final ProviderSession FROM = new ProviderSession( REALM, "s1", "alice-sub", SIGNED_IN );

    private TestEngine engine;
    private SsoSessions sessions;
    private HttpSession browser;
    private HttpServletRequest request;
    /** The login module that recognises the reader. */
    private Class< ? extends LoginModule > recognisedBy;
    private DefaultAuthenticationManager mgr;

    @BeforeEach
    void setUp() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.cookieAuthentication", "true" );
        props.setProperty( "wikantik.baseURL", "http://localhost:8080" );
        engine = new TestEngine( props );
        mgr = new DefaultAuthenticationManager() {
            @Override
            public Set< Principal > doJAASLogin( final Class< ? extends LoginModule > clazz, final CallbackHandler handler,
                                                 final Map< String, String > options ) {
                return clazz == recognisedBy ? Set.of( new WikiPrincipal( "alice", WikiPrincipal.LOGIN_NAME ) ) : Set.of();
            }
        };
        mgr.initialize( engine, props );
        engine.setManager( AuthenticationManager.class, mgr ); // wiki sessions listen to the engine's own
        sessions = SSOConfigHolder.getConfig( engine ).sessions();

        browser = SsoSessionsTest.browser();
        doReturn( "browser-1" ).when( browser ).getId();
        request = HttpMockFactory.createHttpRequest();
        doReturn( browser ).when( request ).getSession();
        doReturn( browser ).when( request ).getSession( anyBoolean() );
        final Map< String, Object > attributes = new HashMap<>();
        doAnswer( inv -> attributes.put( inv.getArgument( 0 ), inv.getArgument( 1 ) ) ).when( request ).setAttribute( anyString(), any() );
        doAnswer( inv -> attributes.get( inv.getArgument( 0, String.class ) ) ).when( request ).getAttribute( anyString() );
    }

    @AfterEach
    void tearDown() {
        SSOConfigHolder.removeConfig( engine );
        engine.stop();
    }

    private void comesBackFromTheProvider( final String sid ) {
        final AssertionBuilder profile = AssertionBuilder.oidc();
        profile.setIdTokenString( new PlainJWT( new JWTClaimsSet.Builder().issuer( REALM ).subject( "alice-sub" )
                .claim( "sid", sid ).issueTime( Date.from( SIGNED_IN ) ).build() ).serialize() );
        browser.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, profile.build() );
        recognisedBy = SSOLoginModule.class;
    }

    private void comesBackWithARememberMeCookie( final String idToken ) {
        request.setAttribute( CookieAuthenticationLoginModule.SSO_LOGIN, new SsoLogin( FROM, idToken ) );
        recognisedBy = CookieAuthenticationLoginModule.class;
    }

    private boolean signedIn() {
        final Session session = Wiki.session().find( engine, request );
        return session.isAuthenticated();
    }

    @Test
    void aSignInThroughTheProviderIsTied() throws Exception {
        comesBackFromTheProvider( "s1" );
        mgr.login( request );

        assertTrue( signedIn() );
        assertEquals( Optional.of( FROM ), SsoSessions.of( request ) );
        assertEquals( 1, sessions.end( FROM, null ) );
    }

    @Test
    void aProviderWithoutSessionIdsTiesByPerson() throws Exception {
        comesBackFromTheProvider( null );
        mgr.login( request );

        assertNull( SsoSessions.of( request ).orElseThrow().sid() );
        assertEquals( 1, sessions.end( new ProviderSession( REALM, null, "alice-sub", Instant.now() ), null ) );
    }

    @Test
    void aSignInThatIsOverAlreadyIsRefusedForGood() throws Exception {
        comesBackFromTheProvider( "s1" );
        sessions.end( FROM, null );
        mgr.login( request );

        assertFalse( signedIn() );
        assertEquals( SsoRefusal.ENDED, request.getAttribute( SsoRefusal.REQUEST_ATTRIBUTE ) );
        assertTrue( SsoSessions.of( request ).isEmpty() );
        assertNull( browser.getAttribute( SsoAssertion.SESSION_ATTRIBUTE ), "or the next request would sign in with it" );
    }

    @Test
    void aSamlSignInIsNotTied() throws Exception {
        browser.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, AssertionBuilder.saml().build() );
        recognisedBy = SSOLoginModule.class;
        mgr.login( request );

        assertTrue( signedIn() );
        assertTrue( SsoSessions.of( request ).isEmpty() );
    }

    /** With both kinds configured: the callback carries every attribute into the renewed session, the old tie included. */
    @Test
    void aSamlSignInUntiesTheBrowserFromAnEarlierProviderSession() throws Exception {
        sessions.bind( browser, FROM );
        browser.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, AssertionBuilder.saml().build() );
        recognisedBy = SSOLoginModule.class;
        mgr.login( request );

        assertTrue( signedIn() );
        assertTrue( SsoSessions.of( request ).isEmpty() );
        assertEquals( 0, sessions.end( FROM, null ) );
    }

    @Test
    void theCallbackLearnsOfASignOutEvenWhenTheSessionIsGone() throws Exception {
        comesBackFromTheProvider( "s1" );
        mgr.login( request );
        assertFalse( sessions.signInEnded( request ) );

        sessions.end( FROM, null );
        doReturn( null ).when( request ).getSession( false );

        assertTrue( sessions.signInEnded( request ) );
    }

    @Test
    void aRestoredSessionIsTiedThroughItsRecord() throws Exception {
        comesBackWithARememberMeCookie( "a.b.c" );
        mgr.login( request );

        assertTrue( signedIn() );
        assertEquals( Optional.of( FROM ), SsoSessions.of( request ) );
    }

    /** The provider signs a person out without a question only when it is shown the token of their sign-in. */
    @Test
    void aRestoredSessionHasTheIdTokenForItsSignOut() throws Exception {
        comesBackWithARememberMeCookie( "a.b.c" );
        mgr.login( request );

        assertEquals( "a.b.c", browser.getAttribute( SsoSignOut.ID_TOKEN ) );
    }

    /** The wiki refused another person's sign-in in this browser: "Use a different account" has to end that one's session. */
    @Test
    void aRestoredSessionKeepsTheTokenOfASignInRefusedInIt() throws Exception {
        browser.setAttribute( SsoSignOut.ID_TOKEN, "refused.b.c" );
        comesBackWithARememberMeCookie( "a.b.c" );
        mgr.login( request );

        assertTrue( signedIn() );
        assertEquals( "refused.b.c", browser.getAttribute( SsoSignOut.ID_TOKEN ) );
    }

    @Test
    void aRecordFromBeforeTokensWereKeptStillRestoresTheReader() throws Exception {
        comesBackWithARememberMeCookie( null );
        mgr.login( request );

        assertTrue( signedIn() );
        assertNull( browser.getAttribute( SsoSignOut.ID_TOKEN ) );
    }

    /** The record was read just before the sign-out deleted it. */
    @Test
    void aRecordWhoseSessionHasJustEndedRestoresNobody() throws Exception {
        comesBackWithARememberMeCookie( "a.b.c" );
        sessions.end( FROM, null );
        mgr.login( request );

        assertFalse( signedIn() );
        assertTrue( SsoSessions.of( request ).isEmpty() );
        assertNull( browser.getAttribute( SsoSignOut.ID_TOKEN ) );
    }

    @Test
    void aSessionRestoredFromAPasswordRecordIsNotTied() throws Exception {
        recognisedBy = CookieAuthenticationLoginModule.class;
        mgr.login( request );

        assertTrue( signedIn() );
        assertTrue( SsoSessions.of( request ).isEmpty() );
    }
}
