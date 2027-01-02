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

import com.wikantik.MockEngineBuilder;
import com.wikantik.api.core.Engine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import com.wikantik.auth.login.LoginTokenStore;
import com.wikantik.core.registry.EngineServiceRegistry;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link SSOCallbackServlet} covering all {@code service()} branches.
 */
class SSOCallbackServletTest {

    private Engine engine;
    private HttpServletRequest request;
    private HttpServletResponse response;
    private SSOCallbackServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        engine = MockEngineBuilder.engine().build();
        // SSOConfigHolder is static and keyed by application name: drop anything another test class left behind
        SSOConfigHolder.removeConfig( engine );
        request = mock( HttpServletRequest.class );
        response = mock( HttpServletResponse.class );
        when( request.getContextPath() ).thenReturn( "/JSPWiki" );
        when( request.getRequestURI() ).thenReturn( "/JSPWiki/sso/callback" );

        // Stub getSession for JEEContext construction
        final HttpSession session = mock( HttpSession.class );
        when( request.getSession() ).thenReturn( session );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );

        servlet = new SSOCallbackServlet();
        injectEngine( servlet, engine );
    }

    @AfterEach
    void tearDown() {
        SSOConfigHolder.removeConfig( engine );
    }

    // ---- SSO not configured (null SSOConfig) → 404 ----

    @Test
    void serviceReturns404WhenSSOConfigIsNull() throws Exception {
        servlet.service( request, response );

        verify( response ).sendError( HttpServletResponse.SC_NOT_FOUND, "SSO is not enabled." );
    }

    // ---- SSO disabled → 404 ----

    @Test
    void serviceReturns404WhenSSOIsDisabled() throws Exception {
        final Properties props = new Properties();
        props.setProperty( SSOConfig.PROP_SSO_ENABLED, "false" );
        final SSOConfig ssoConfig = new SSOConfig( props, "http://localhost/sso/callback" );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.service( request, response );

        verify( response ).sendError( HttpServletResponse.SC_NOT_FOUND, "SSO is not enabled." );
    }

    // ---- SSO enabled but clients null → 500 ----

    @Test
    void serviceReturns500WhenClientsAreNull() throws Exception {
        final SSOConfig ssoConfig = mock( SSOConfig.class );
        when( ssoConfig.isEnabled() ).thenReturn( true );
        when( ssoConfig.clients() ).thenReturn( null );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.service( request, response );

        verify( response ).sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SSO configuration error." );
    }

    // ---- Callback logic throws → redirect to Login.jsp ----

    @Test
    void serviceRedirectsToLoginWhenCallbackLogicThrows() throws Exception {
        // The callback logic will throw because there is no client the answer could be for.
        final SSOConfig ssoConfig = mock( SSOConfig.class );
        when( ssoConfig.isEnabled() ).thenReturn( true );
        when( ssoConfig.clients() ).thenReturn( List.of() );
        when( ssoConfig.clientAnswered( any() ) ).thenThrow( new RuntimeException( "no client" ) );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        // The SsoCallbackLogic will fail when trying to process, causing the catch block
        // to execute and send a redirect
        servlet.service( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_callback_failed" );
    }

    // ---- Landing page: the page the user signed in from, else the front page ----

    @Test
    void serviceLandsOnTheRememberedReturnPathAndForgetsIt() throws Exception {
        final HttpSession session = request.getSession( false );
        when( session.getAttribute( SsoReturnPath.SESSION_ATTRIBUTE ) ).thenReturn( "/JSPWiki/edit/SomePage" );
        final SsoCallbackLogic logic = enableWithCapturingLogic();

        servlet.service( request, response );

        verify( logic ).perform( any( SSOConfig.class ), eq( "/JSPWiki/edit/SomePage" ), same( request ), any() );
        verify( session ).removeAttribute( SsoReturnPath.SESSION_ATTRIBUTE );
    }

    @Test
    void serviceLandsOnTheFrontPageWithoutARememberedReturnPath() throws Exception {
        final SsoCallbackLogic logic = enableWithCapturingLogic();

        servlet.service( request, response );

        verify( logic ).perform( any( SSOConfig.class ), eq( "/JSPWiki/wiki/Main" ), same( request ), any() );
    }

    @Test
    void serviceIgnoresATamperedReturnPath() throws Exception {
        final HttpSession session = request.getSession( false );
        when( session.getAttribute( SsoReturnPath.SESSION_ATTRIBUTE ) ).thenReturn( "https://evil.example/" );
        final SsoCallbackLogic logic = enableWithCapturingLogic();

        servlet.service( request, response );

        verify( logic ).perform( any( SSOConfig.class ), eq( "/JSPWiki/wiki/Main" ), same( request ), any() );
    }

    private SsoCallbackLogic enableWithCapturingLogic() {
        final SSOConfig ssoConfig = mock( SSOConfig.class );
        when( ssoConfig.isEnabled() ).thenReturn( true );
        when( ssoConfig.clients() ).thenReturn( List.of() );
        SSOConfigHolder.setConfig( engine, ssoConfig );
        final SsoCallbackLogic logic = mock( SsoCallbackLogic.class );
        servlet = new SSOCallbackServlet() {
            private static final long serialVersionUID = 1L;
            @Override
            SsoCallbackLogic newCallbackLogic() {
                return logic;
            }
        };
        injectEngine( servlet, engine );
        return logic;
    }

    // ---- Remember-me cookie for a signed-in SSO user ----

    private LoginTokenStore store;
    private boolean loginThrows;
    private boolean completes = true;
    private String signedInAs;

    /** Wires SSO, a store, and a callback logic that writes its redirect to the response it is handed. */
    private void enableRememberMeFlow( final String cookieAuth, final String hours ) throws Exception {
        final Properties props = new Properties();
        if( cookieAuth != null ) {
            props.setProperty( "wikantik.cookieAuthentication", cookieAuth );
        }
        if( hours != null ) {
            props.setProperty( "wikantik.cookieAuthentication.ssoExpiryHours", hours );
        }
        final com.wikantik.WikiEngine we = MockEngineBuilder.engine().properties( props ).build();
        engine = we;
        SSOConfigHolder.removeConfig( engine );
        store = mock( LoginTokenStore.class );
        final EngineServiceRegistry registry = new EngineServiceRegistry();
        registry.put( LoginTokenStore.class, store );
        when( we.serviceRegistry() ).thenReturn( registry );

        final SSOConfig ssoConfig = mock( SSOConfig.class );
        when( ssoConfig.isEnabled() ).thenReturn( true );
        when( ssoConfig.clients() ).thenReturn( List.of() );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        completes = true;
        final SsoCallbackLogic logic = mock( SsoCallbackLogic.class );
        doAnswer( inv -> {
            ( ( HttpServletResponse ) inv.getArgument( 3 ) ).sendRedirect( "/JSPWiki/wiki/Main" );
            return completes;
        } ).when( logic ).perform( any( SSOConfig.class ), anyString(), any(), any() );
        loginThrows = false;
        signedInAs = "alice";
        servlet = new SSOCallbackServlet() {
            private static final long serialVersionUID = 1L;
            @Override
            SsoCallbackLogic newCallbackLogic() {
                return logic;
            }
            @Override
            void completeLogin( final HttpServletRequest req ) {
                if( loginThrows ) {
                    throw new IllegalStateException( "login failed" );
                }
            }
            @Override
            String signedInLoginName( final HttpServletRequest req ) {
                return signedInAs;
            }
        };
        injectEngine( servlet, engine );
    }

    @Test
    void successfulCallbackIssuesCookieBeforeTheRedirect() throws Exception {
        enableRememberMeFlow( "true", null );
        final Instant before = Instant.now();

        servlet.service( request, response );

        final InOrder order = inOrder( response );
        final ArgumentCaptor< Cookie > cookie = ArgumentCaptor.forClass( Cookie.class );
        order.verify( response ).addCookie( cookie.capture() );
        order.verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
        assertEquals( "WikantikUID", cookie.getValue().getName() );
        assertEquals( 12 * 3600, cookie.getValue().getMaxAge() );
        final ArgumentCaptor< Instant > expires = ArgumentCaptor.forClass( Instant.class );
        verify( store ).issue( eq( cookie.getValue().getValue() ), eq( "alice" ), eq( LoginTokenStore.Origin.SSO ), expires.capture() );
        assertFalse( expires.getValue().isBefore( before.plus( Duration.ofHours( 12 ) ) ) );
        assertTrue( expires.getValue().isBefore( Instant.now().plus( Duration.ofHours( 12 ) ).plusSeconds( 1 ) ) );
    }

    /** A staff sign-in lasts as long as the browser session; an older cookie could bring somebody else back after it. */
    @Test
    void aStaffSignInLeavesNoCookie() throws Exception {
        enableRememberMeFlow( "true", null );
        when( request.getServletPath() ).thenReturn( "/sso/staff/callback" );
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        when( config.staff() ).thenReturn( java.util.Optional.of( mock( StaffRealm.class ) ) );
        when( request.getCookies() ).thenReturn( new Cookie[] { new Cookie( "WikantikUID", "older" ) } );

        servlet.service( request, response );

        verify( store, never() ).issue( anyString(), anyString(), any( LoginTokenStore.Origin.class ), any( Instant.class ) );
        verify( store ).delete( "older" );
        final ArgumentCaptor< Cookie > cookie = ArgumentCaptor.forClass( Cookie.class );
        verify( response, org.mockito.Mockito.atLeastOnce() ).addCookie( cookie.capture() );
        assertTrue( cookie.getAllValues().stream().allMatch( c -> c.getMaxAge() == 0 ) );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    /** At either address: it neither takes a cookie away nor leaves one that no provider session stands behind. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource( strings = { "/sso/staff/callback", "/sso/callback" } )
    void aCancelledSignInLeavesTheCookiesAlone( final String path ) throws Exception {
        enableRememberMeFlow( "true", null );
        completes = false;
        when( request.getServletPath() ).thenReturn( path );
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        when( config.staff() ).thenReturn( java.util.Optional.of( mock( StaffRealm.class ) ) );
        when( request.getCookies() ).thenReturn( new Cookie[] { new Cookie( "WikantikUID", "from a password" ) } );

        servlet.service( request, response );

        org.mockito.Mockito.verifyNoInteractions( store );
        verify( response, never() ).addCookie( any() );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    /** Beneath it is the same person's reader session, which the cookie may bring back: as a reader. */
    @Test
    void aStaffSignInOverTheReadersSessionKeepsItsCookie() throws Exception {
        enableRememberMeFlow( "true", null );
        when( request.getServletPath() ).thenReturn( "/sso/staff/callback" );
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        when( config.staff() ).thenReturn( java.util.Optional.of( mock( StaffRealm.class ) ) );
        final jakarta.servlet.http.HttpSession browser = SsoSessionsTest.browser();
        when( request.getSession( false ) ).thenReturn( browser );
        new SsoSessions( java.time.Clock.systemUTC() ).bind( browser, FROM );
        when( request.getCookies() ).thenReturn( new Cookie[] { new Cookie( "WikantikUID", "readers" ) } );

        servlet.service( request, response );

        verify( store, never() ).delete( anyString() );
        verify( response, never() ).addCookie( any() );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    @Test
    void configuredHoursSetTheLife() throws Exception {
        enableRememberMeFlow( "true", "2" );

        servlet.service( request, response );

        final ArgumentCaptor< Cookie > cookie = ArgumentCaptor.forClass( Cookie.class );
        verify( response ).addCookie( cookie.capture() );
        assertEquals( 2 * 3600, cookie.getValue().getMaxAge() );
    }

    @Test
    void zeroHoursIssuesNoCookie() throws Exception {
        enableRememberMeFlow( "true", "0" );

        servlet.service( request, response );

        verify( response, never() ).addCookie( any() );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    @Test
    void cookieAuthenticationOffIssuesNoCookie() throws Exception {
        enableRememberMeFlow( "false", null );

        servlet.service( request, response );

        verify( response, never() ).addCookie( any() );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    @Test
    void failedCallbackIssuesNoCookie() throws Exception {
        enableRememberMeFlow( "true", null );
        loginThrows = true;

        servlet.service( request, response );

        verify( response, never() ).addCookie( any() );
        verify( response, times( 1 ) ).sendRedirect( anyString() );
        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_callback_failed" );
    }

    @Test
    void anonymousAfterCallbackIssuesNoCookie() throws Exception {
        enableRememberMeFlow( "true", null );
        signedInAs = null;

        servlet.service( request, response );

        verify( response, never() ).addCookie( any() );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    // ---- A sign-in Wikantik declined: its own message, nobody signed in ----

    @Test
    void aRefusedSignInSaysWhyAndForgetsTheAssertion() throws Exception {
        enableRememberMeFlow( "true", null );
        signedInAs = null;
        when( request.getAttribute( SsoRefusal.REQUEST_ATTRIBUTE ) ).thenReturn( SsoRefusal.ACCOUNT_EXISTS );

        servlet.service( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_account_exists" );
        verify( response, never() ).sendRedirect( "/JSPWiki/wiki/Main" );
        verify( response, never() ).addCookie( any() );
        verify( request.getSession( false ) ).removeAttribute( SsoAssertion.SESSION_ATTRIBUTE );
    }

    @Test
    void theIdTokenIsKeptForSignOutEvenWhenTheSignInIsRefused() throws Exception {
        enableRememberMeFlow( "true", null );
        final var profile = AssertionBuilder.oidc();
        profile.setIdTokenString( "a.b.c" );
        final HttpSession session = request.getSession( false );
        when( session.getAttribute( SsoAssertion.SESSION_ATTRIBUTE ) )
                .thenReturn( profile.build() );
        when( request.getAttribute( SsoRefusal.REQUEST_ATTRIBUTE ) ).thenReturn( SsoRefusal.LOCKED );

        servlet.service( request, response );

        verify( session ).setAttribute( SsoSignOut.ID_TOKEN, "a.b.c" );
        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_account_locked" );
    }

    // ---- The provider session behind the sign-in, for a sign-out there ----

    private static final com.wikantik.auth.login.ProviderSession FROM =
            new com.wikantik.auth.login.ProviderSession( "https://auth.example", "s1", "alice-sub", Instant.now() );

    private static final com.wikantik.auth.login.SsoLogin LOGIN = new com.wikantik.auth.login.SsoLogin( FROM, "a.b.c" );

    /** The reader's browser session, tied to {@link #FROM} as the login does it. */
    private HttpSession tied( final SsoSessions sessions ) {
        when( SSOConfigHolder.getConfig( engine ).sessions() ).thenReturn( sessions );
        final HttpSession browser = SsoSessionsTest.browser();
        sessions.bind( browser, FROM );
        final AssertionBuilder assertion = AssertionBuilder.oidc();
        assertion.setIdTokenString( "a.b.c" );
        browser.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, assertion.build() );
        when( request.getSession( anyBoolean() ) ).thenReturn( browser );
        return browser;
    }

    @Test
    void theRecordCarriesTheProviderSessionAndItsIdToken() throws Exception {
        enableRememberMeFlow( "true", null );
        tied( new SsoSessions( java.time.Clock.systemUTC() ) );
        when( SSOConfigHolder.getConfig( engine ).endSessionEndpoint() ).thenReturn( Optional.of( "https://auth.example/logout" ) );

        servlet.service( request, response );

        final ArgumentCaptor< Cookie > cookie = ArgumentCaptor.forClass( Cookie.class );
        verify( response ).addCookie( cookie.capture() );
        assertEquals( 12 * 3600, cookie.getValue().getMaxAge() );
        verify( store ).issue( eq( cookie.getValue().getValue() ), eq( "alice" ), eq( LOGIN ), any( Instant.class ) );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    /** Google has no such address: the token would be personal data kept for nothing. */
    @Test
    void theIdTokenIsNotStoredForAProviderWithoutASignOutAddress() throws Exception {
        enableRememberMeFlow( "true", null );
        tied( new SsoSessions( java.time.Clock.systemUTC() ) );

        servlet.service( request, response );

        verify( store ).issue( anyString(), eq( "alice" ), eq( new com.wikantik.auth.login.SsoLogin( FROM, null ) ), any( Instant.class ) );
    }

    @Test
    void aProviderThatCannotBeAskedForItsSignOutAddressDoesNotStopTheSignIn() throws Exception {
        enableRememberMeFlow( "true", null );
        tied( new SsoSessions( java.time.Clock.systemUTC() ) );
        when( SSOConfigHolder.getConfig( engine ).endSessionEndpoint() ).thenThrow( new IllegalStateException( "down" ) );

        servlet.service( request, response );

        verify( store ).issue( anyString(), eq( "alice" ), eq( new com.wikantik.auth.login.SsoLogin( FROM, null ) ), any( Instant.class ) );
        verify( response ).sendRedirect( "/JSPWiki/wiki/Main" );
    }

    /** The sign-out deleted the records before this one was written, so nothing else would ever delete it. */
    @Test
    void aSignOutWhileTheRecordIsWrittenLeavesNoneBehind() throws Exception {
        enableRememberMeFlow( "true", null );
        final SsoSessions sessions = new SsoSessions( java.time.Clock.systemUTC() );
        final HttpSession browser = tied( sessions );
        when( SSOConfigHolder.getConfig( engine ).endSessionEndpoint() ).thenReturn( Optional.of( "https://auth.example/logout" ) );
        final java.util.concurrent.atomic.AtomicReference< String > written = new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer( inv -> {
            written.set( inv.getArgument( 0 ) );
            sessions.end( FROM, null );
            return null;
        } ).when( store ).issue( anyString(), anyString(), eq( LOGIN ), any( Instant.class ) );

        servlet.service( request, response );

        verify( store ).delete( written.get() );
        verify( browser, org.mockito.Mockito.atLeastOnce() ).invalidate();
        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_callback_failed" );
        verify( response, never() ).sendRedirect( "/JSPWiki/wiki/Main" );
        final ArgumentCaptor< Cookie > cookies = ArgumentCaptor.forClass( Cookie.class );
        verify( response, org.mockito.Mockito.atLeast( 2 ) ).addCookie( cookies.capture() );
        final Cookie last = cookies.getAllValues().stream().filter( c -> "WikantikUID".equals( c.getName() ) )
                .reduce( ( a, b ) -> b ).orElseThrow();
        assertEquals( 0, last.getMaxAge(), "the browser drops the cookie too" );
    }

    /** The sign-out ended the browser session right after the login: the reader is told, not left on the front page signed out. */
    @Test
    void aSignOutRightAfterTheLoginLeadsToTheLoginPage() throws Exception {
        enableRememberMeFlow( "true", null );
        final SsoSessions sessions = new SsoSessions( java.time.Clock.systemUTC() );
        when( SSOConfigHolder.getConfig( engine ).sessions() ).thenReturn( sessions );
        when( request.getAttribute( SsoSessions.SIGN_IN ) ).thenReturn( FROM );
        sessions.end( FROM, null );
        signedInAs = null;

        servlet.service( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_callback_failed" );
        verify( response, never() ).sendRedirect( "/JSPWiki/wiki/Main" );
        org.mockito.Mockito.verifyNoInteractions( store );
    }

    // ---- Helper: inject engine via reflection ----

    private static void injectEngine( final SSOCallbackServlet target, final Engine eng ) {
        try {
            final java.lang.reflect.Field f = SSOCallbackServlet.class.getDeclaredField( "engine" );
            f.setAccessible( true );
            f.set( target, eng );
        } catch ( final ReflectiveOperationException e ) {
            throw new RuntimeException( e );
        }
    }
}
