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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Optional;
import java.util.Properties;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link SSORedirectServlet} covering all doGet() branches.
 * The engine is not actually started; all dependencies are mocked.
 */
class SSORedirectServletTest {

    private Engine engine;
    private HttpServletRequest request;
    private HttpServletResponse response;
    private SSORedirectServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        engine = MockEngineBuilder.engine().build();
        // SSOConfigHolder is static and keyed by application name: drop anything another test class left behind
        SSOConfigHolder.removeConfig( engine );
        request = mock( HttpServletRequest.class );
        response = mock( HttpServletResponse.class );
        when( request.getContextPath() ).thenReturn( "/JSPWiki" );
        when( request.getParameter( "client_name" ) ).thenReturn( null );

        // Build servlet and inject engine via reflection (init() normally calls Wiki.engine().find())
        servlet = new SSORedirectServlet();
        injectEngine( servlet, engine );
    }

    @AfterEach
    void tearDown() {
        SSOConfigHolder.removeConfig( engine );
    }

    // ---- SSO not configured (null SSOConfig) → 404 ----

    @Test
    void doGetReturns404WhenSSOConfigIsNull() throws Exception {
        // No config registered → SSOConfigHolder.getConfig returns null
        servlet.doGet( request, response );

        verify( response ).sendError( HttpServletResponse.SC_NOT_FOUND, "SSO is not enabled." );
    }

    // ---- SSO disabled → 404 ----

    @Test
    void doGetReturns404WhenSSOIsDisabled() throws Exception {
        final Properties props = new Properties();
        props.setProperty( SSOConfig.PROP_SSO_ENABLED, "false" );
        final SSOConfig ssoConfig = new SSOConfig( props, "http://localhost/sso/callback" );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.doGet( request, response );

        verify( response ).sendError( HttpServletResponse.SC_NOT_FOUND, "SSO is not enabled." );
    }

    // ---- SSO enabled but clients null → 500 ----

    @Test
    void doGetReturns500WhenClientsAreNull() throws Exception {
        // A disabled SSOConfig has null clients; we manually stub it
        final SSOConfig ssoConfig = mock( SSOConfig.class );
        when( ssoConfig.isEnabled() ).thenReturn( true );
        when( ssoConfig.clients() ).thenReturn( null );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.doGet( request, response );

        verify( response ).sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SSO configuration error." );
    }

    // ---- SSO enabled, no client found for requested name → redirect to /login ----

    @Test
    void doGetRedirectsToLoginWhenClientNameNotFound() throws Exception {
        when( request.getParameter( "client_name" ) ).thenReturn( "UnknownClient" );

        final SSOConfig ssoConfig = configured();
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.doGet( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=no_sso_client" );
    }

    // ---- SSO enabled, no clients at all (no client_name param) → redirect to /login ----

    @Test
    void doGetRedirectsToLoginWhenNoClientsConfigured() throws Exception {
        when( request.getParameter( "client_name" ) ).thenReturn( null );

        final SSOConfig ssoConfig = configured();
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.doGet( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=no_sso_client" );
    }

    // ---- SSO enabled, client found, redirect action with location ----

    @Test
    void doGetRedirectsToIdpWhenClientProvidesLocation() throws Exception {
        when( request.getParameter( "client_name" ) ).thenReturn( null );

        final SsoClient client = mock( SsoClient.class );
        when( client.name() ).thenReturn( "OidcClient" );
        when( client.start( any(), any() ) )
                .thenReturn( Optional.of( "https://idp.example.com/auth" ) );

        final SSOConfig ssoConfig = configured( client );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        // The client keeps things in the session
        final jakarta.servlet.http.HttpSession session = mock( jakarta.servlet.http.HttpSession.class );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );
        when( request.getSession() ).thenReturn( session );

        servlet.doGet( request, response );

        verify( response ).sendRedirect( "https://idp.example.com/auth" );
    }

    // ---- return path: remembered in the session so the callback can land the user back on it ----

    @Test
    void doGetRemembersASafeReturnPathInTheSession() throws Exception {
        final jakarta.servlet.http.HttpSession session = stubRedirectingClient();
        when( request.getParameter( "return" ) ).thenReturn( "/JSPWiki/edit/SomePage" );

        servlet.doGet( request, response );

        verify( session ).setAttribute( SsoReturnPath.SESSION_ATTRIBUTE, "/JSPWiki/edit/SomePage" );
        verify( response ).sendRedirect( "https://idp.example.com/auth" );
    }

    @Test
    void doGetDropsAnOffSiteReturnPathAndClearsAnyStaleOne() throws Exception {
        final jakarta.servlet.http.HttpSession session = stubRedirectingClient();
        when( request.getParameter( "return" ) ).thenReturn( "//evil.example/phish" );

        servlet.doGet( request, response );

        verify( session, never() ).setAttribute( eq( SsoReturnPath.SESSION_ATTRIBUTE ), any() );
        verify( session ).removeAttribute( SsoReturnPath.SESSION_ATTRIBUTE );
        verify( response ).sendRedirect( "https://idp.example.com/auth" );
    }

    private jakarta.servlet.http.HttpSession stubRedirectingClient() throws Exception {
        final SsoClient client = mock( SsoClient.class );
        when( client.name() ).thenReturn( "OidcClient" );
        when( client.start( any(), any() ) )
                .thenReturn( Optional.of( "https://idp.example.com/auth" ) );
        final SSOConfig ssoConfig = configured( client );
        SSOConfigHolder.setConfig( engine, ssoConfig );
        final jakarta.servlet.http.HttpSession session = mock( jakarta.servlet.http.HttpSession.class );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );
        when( request.getSession() ).thenReturn( session );
        return session;
    }

    // ---- SSO enabled, client throws exception → redirect to /login ----

    @Test
    void doGetRedirectsToLoginOnClientException() throws Exception {
        when( request.getParameter( "client_name" ) ).thenReturn( null );

        final SsoClient client = mock( SsoClient.class );
        when( client.name() ).thenReturn( "BrokenClient" );
        when( client.start( any(), any() ) )
                .thenThrow( new RuntimeException( "broken client" ) );

        final SSOConfig ssoConfig = configured( client );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        final jakarta.servlet.http.HttpSession session = mock( jakarta.servlet.http.HttpSession.class );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );
        when( request.getSession() ).thenReturn( session );

        servlet.doGet( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_redirect_failed" );
    }

    // ---- SSO enabled, client produces nothing → redirect to /login ----

    @Test
    void doGetRedirectsToLoginWhenTheClientProducesNothing() throws Exception {
        when( request.getParameter( "client_name" ) ).thenReturn( null );

        final SsoClient client = mock( SsoClient.class );
        when( client.name() ).thenReturn( "OidcClient" );
        when( client.start( any(), any() ) )
                .thenReturn( null );

        final SSOConfig ssoConfig = configured( client );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        final jakarta.servlet.http.HttpSession session = mock( jakarta.servlet.http.HttpSession.class );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );
        when( request.getSession() ).thenReturn( session );

        servlet.doGet( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_redirect_failed" );
    }

    // ---- Helper: enabled, with these clients ----

    private static SSOConfig configured( final SsoClient... clients ) {
        final SSOConfig ssoConfig = mock( SSOConfig.class );
        when( ssoConfig.isEnabled() ).thenReturn( true );
        when( ssoConfig.clients() ).thenReturn( Arrays.asList( clients ) );
        when( ssoConfig.clientFor( any() ) ).thenCallRealMethod();
        return ssoConfig;
    }

    // ---- Helper: inject engine via reflection ----

    private static void injectEngine( final SSORedirectServlet target, final Engine eng ) {
        try {
            final java.lang.reflect.Field f = SSORedirectServlet.class.getDeclaredField( "engine" );
            f.setAccessible( true );
            f.set( target, eng );
        } catch ( final ReflectiveOperationException e ) {
            throw new RuntimeException( e );
        }
    }

    // ---- provider down: say so instead of sending the browser to a dead address ----

    @Test
    void doGetSaysSignInIsUnavailableWhenTheProviderIsDown() throws Exception {
        final OidcSsoClient client = mock( OidcSsoClient.class );
        final SSOConfig ssoConfig = configured( client );
        when( ssoConfig.isOidcProviderReachable() ).thenReturn( false );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        servlet.doGet( request, response );

        verify( response ).sendRedirect( "/JSPWiki/login?error=sso_unavailable" );
        verify( client, never() ).start( any(), any() );
    }

    @Test
    void doGetAsksForTheAccountChooserOnlyWhenToldTo() throws Exception {
        final OidcSsoClient client = mock( OidcSsoClient.class );
        when( client.start( any(), any() ) ).thenReturn( Optional.of( "https://idp.example.com/auth?a=1" ) );
        final SSOConfig ssoConfig = configured( client );
        when( ssoConfig.isOidcProviderReachable() ).thenReturn( true );
        SSOConfigHolder.setConfig( engine, ssoConfig );

        when( request.getParameter( "prompt" ) ).thenReturn( "select_account" );
        servlet.doGet( request, response );
        verify( response ).sendRedirect( "https://idp.example.com/auth?a=1&prompt=select_account" );

        when( request.getParameter( "prompt" ) ).thenReturn( "none&x=y" );
        servlet.doGet( request, response );
        verify( response ).sendRedirect( "https://idp.example.com/auth?a=1" );
    }
}
