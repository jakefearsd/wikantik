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

import com.wikantik.core.registry.EngineServiceRegistry;
import com.wikantik.MockEngineBuilder;
import com.wikantik.WikiEngine;
import com.wikantik.auth.login.LoginTokenStore;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pac4j.core.util.Pac4jConstants;
import org.pac4j.oidc.profile.OidcProfile;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The address a signing-out browser visits to end the identity provider's session too. */
class SsoSignOutTest {

    private WikiEngine engine;
    private SSOConfig config;
    private LoginTokenStore tokens;
    private HttpServletRequest request;
    private HttpSession session;

    @BeforeEach
    void setUp() throws Exception {
        engine = MockEngineBuilder.engine().build();
        tokens = mock( LoginTokenStore.class );
        final EngineServiceRegistry registry = new EngineServiceRegistry();
        registry.put( LoginTokenStore.class, tokens );
        when( engine.serviceRegistry() ).thenReturn( registry );
        config = mock( SSOConfig.class );
        when( config.isEnabled() ).thenReturn( true );
        when( config.endSessionEndpoint() ).thenReturn( Optional.of( "https://auth.example/logout" ) );
        when( config.isOidcProviderReachable() ).thenReturn( true );
        when( config.getOidcClientId() ).thenReturn( "wiki client" );
        when( config.getPostLogoutUrl() ).thenReturn( "https://wiki.example/" );
        SSOConfigHolder.setConfig( engine, config );
        request = mock( HttpServletRequest.class );
        session = mock( HttpSession.class );
        when( request.getSession( false ) ).thenReturn( session );
    }

    @AfterEach
    void tearDown() {
        SSOConfigHolder.removeConfig( engine );
    }

    @Test
    void aSessionThatWentThroughTheProviderSignsOutThereWithItsIdToken() {
        when( session.getAttribute( SsoSignOut.ID_TOKEN ) ).thenReturn( "h.p+/=.s" );

        assertEquals( Optional.of( "https://auth.example/logout?client_id=wiki+client"
                + "&post_logout_redirect_uri=https%3A%2F%2Fwiki.example%2F&id_token_hint=h.p%2B%2F%3D.s" ),
                SsoSignOut.url( engine, request ) );
    }

    @Test
    void anEndpointWithAQueryKeepsIt() {
        when( config.endSessionEndpoint() ).thenReturn( Optional.of( "https://auth.example/logout?p=1" ) );
        when( session.getAttribute( SsoSignOut.ID_TOKEN ) ).thenReturn( "t" );

        assertEquals( "https://auth.example/logout?p=1&client_id=", SsoSignOut.url( engine, request ).orElseThrow().substring( 0, 42 ) );
    }

    @Test
    void aSessionRestoredByAnSsoRememberMeCookieSignsOutThereWithoutAToken() throws Exception {
        when( request.getCookies() ).thenReturn( new Cookie[] { new Cookie( "WikantikUID", "uid-1" ) } );
        when( tokens.isFromSso( "uid-1" ) ).thenReturn( true );

        assertEquals( Optional.of( "https://auth.example/logout?client_id=wiki+client"
                + "&post_logout_redirect_uri=https%3A%2F%2Fwiki.example%2F" ), SsoSignOut.url( engine, request ) );
    }

    @Test
    void aPasswordSignInNeverVisitsTheProvider() throws Exception {
        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );

        when( request.getCookies() ).thenReturn( new Cookie[] { new Cookie( "WikantikUID", "uid-1" ) } );
        when( tokens.isFromSso( "uid-1" ) ).thenReturn( false );
        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
        verify( config, never() ).endSessionEndpoint();
    }

    @Test
    void aProviderWithoutASignOutAddressOrOutOfReachLeavesTheSignOutLocal() throws Exception {
        when( session.getAttribute( SsoSignOut.ID_TOKEN ) ).thenReturn( "t" );
        when( config.endSessionEndpoint() ).thenReturn( Optional.empty() );
        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );

        when( config.endSessionEndpoint() ).thenThrow( new IllegalStateException( "down" ) );
        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
    }

    @Test
    void aFailedCookieLookupLeavesTheSignOutLocal() throws Exception {
        when( request.getCookies() ).thenReturn( new Cookie[] { new Cookie( "WikantikUID", "uid-1" ) } );
        when( tokens.isFromSso( "uid-1" ) ).thenThrow( new SQLException( "down" ) );

        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
    }

    @Test
    void withoutSsoOrASessionThereIsNothingToVisit() {
        when( request.getSession( false ) ).thenReturn( null );
        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
        SSOConfigHolder.removeConfig( engine );
        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
    }

    @Test
    void rememberKeepsTheIdTokenOfAnOidcProfileOnly() {
        final OidcProfile oidc = new OidcProfile();
        oidc.setIdTokenString( "a.b.c" );
        when( session.getAttribute( Pac4jConstants.USER_PROFILES ) ).thenReturn( new LinkedHashMap<>( Map.of( "OidcClient", oidc ) ) );
        SsoSignOut.remember( request );
        verify( session ).setAttribute( SsoSignOut.ID_TOKEN, "a.b.c" );

        final HttpSession saml = mock( HttpSession.class );
        when( request.getSession( false ) ).thenReturn( saml );
        when( saml.getAttribute( Pac4jConstants.USER_PROFILES ) )
                .thenReturn( new LinkedHashMap<>( Map.of( "SAML2Client", new org.pac4j.core.profile.CommonProfile() ) ) );
        SsoSignOut.remember( request );
        verify( saml, never() ).setAttribute( eq( SsoSignOut.ID_TOKEN ), any() );
        verify( request, never() ).getSession( eq( true ) );
        verify( request, never() ).getSession();
        when( request.getSession( anyBoolean() ) ).thenReturn( null );
        SsoSignOut.remember( request );
    }

    @Test
    void aProviderThatIsDownIsNotAskedForItsAddress() {
        when( session.getAttribute( SsoSignOut.ID_TOKEN ) ).thenReturn( "t" );
        when( config.isOidcProviderReachable() ).thenReturn( false );

        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
        verify( config, never() ).endSessionEndpoint();
    }

    @Test
    void withoutAnAbsoluteReturnAddressTheSignOutStaysLocal() {
        when( session.getAttribute( SsoSignOut.ID_TOKEN ) ).thenReturn( "t" );
        when( config.getPostLogoutUrl() ).thenReturn( "/" );

        assertEquals( Optional.empty(), SsoSignOut.url( engine, request ) );
    }
}
