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
import com.wikantik.WikiEngine;
import com.wikantik.auth.login.LoginTokenStore;
import com.wikantik.auth.login.ProviderSession;
import com.wikantik.core.registry.EngineServiceRegistry;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The call by which the identity provider ends a reader's sessions here. */
class SsoBackChannelLogoutServletTest {

    private static final ProviderSession ALICE = new ProviderSession( "https://auth.example", "s1", "alice-sub", Instant.now() );

    private WikiEngine engine;
    private SSOConfig config;
    private LogoutTokens tokens;
    private final LogoutTokenSource source = mock( LogoutTokenSource.class );
    private LoginTokenStore records;
    private HttpSession browser;
    private HttpServletRequest request;
    private HttpServletResponse response;
    private SsoBackChannelLogoutServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        engine = MockEngineBuilder.engine().build();
        records = mock( LoginTokenStore.class );
        final EngineServiceRegistry registry = new EngineServiceRegistry();
        registry.put( LoginTokenStore.class, records );
        when( engine.serviceRegistry() ).thenReturn( registry );
        final SsoSessions sessions = new SsoSessions( Clock.systemUTC() );
        browser = SsoSessionsTest.browser();
        sessions.bind( browser, ALICE );
        tokens = mock( LogoutTokens.class );
        when( tokens.check( any() ) ).thenReturn( Optional.empty() );
        when( tokens.check( "good.to+ken" ) ).thenReturn( Optional.of( ALICE ) );
        config = mock( SSOConfig.class );
        when( config.isEnabled() ).thenReturn( true );
        when( config.hasOidcClient() ).thenReturn( true );
        when( config.sessions() ).thenReturn( sessions );
        when( config.logoutTokensOf( any() ) ).thenReturn( Optional.of( source ) );
        when( source.get() ).thenReturn( Optional.of( tokens ) );
        SSOConfigHolder.setConfig( engine, config );
        request = mock( HttpServletRequest.class );
        response = mock( HttpServletResponse.class );
        when( request.getMethod() ).thenReturn( "POST" );
        servlet = new SsoBackChannelLogoutServlet( engine );
    }

    @AfterEach
    void tearDown() {
        SSOConfigHolder.removeConfig( engine );
    }

    private void post( final String body ) throws Exception {
        final ByteArrayInputStream bytes = new ByteArrayInputStream( body.getBytes( StandardCharsets.UTF_8 ) );
        when( request.getInputStream() ).thenReturn( new ServletInputStream() {
            @Override public int read() { return bytes.read(); }
            @Override public boolean isFinished() { return bytes.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener( final ReadListener listener ) { throw new UnsupportedOperationException(); }
        } );
        servlet.service( request, response );
    }

    /** The status alone: the caller is told nothing else, and no cache keeps it. */
    private void assertAnswer( final int status ) throws Exception {
        verify( response ).setStatus( status );
        verify( response ).setHeader( "Cache-Control", "no-store" );
        verify( response, never() ).getWriter();
        verify( response, never() ).sendError( anyInt(), anyString() );
        verify( response, never() ).sendRedirect( anyString() );
    }

    @Test
    void aValidTokenEndsTheSessionAndItsRecords() throws Exception {
        post( "logout_token=good.to%2Bken" );

        assertAnswer( 200 );
        verify( browser ).invalidate();
        verify( records ).deleteFor( ALICE );
        verify( request, never() ).getParameter( anyString() );
    }

    @Test
    void aValidTokenThatMatchesNobodyIsAcceptedToo() throws Exception {
        browser.invalidate();
        post( "other=x&logout_token=good.to%2Bken" );
        assertAnswer( 200 );
    }

    @ParameterizedTest
    @ValueSource( strings = { "", "logout_token=", "logout_token", "logout_token=forged", "token=good.to%2Bken", "logout_token=%zz", "&&=&" } )
    void anythingElseIsRefusedAndEndsNobody( final String body ) throws Exception {
        post( body );
        assertAnswer( 400 );
        verify( browser, never() ).invalidate();
        verifyNoInteractions( records );
    }

    @Test
    void aLargeBodyIsRefusedUnread() throws Exception {
        post( "logout_token=good.to%2Bken&x=" + "a".repeat( SsoBackChannelLogoutServlet.MAX_BODY ) );
        assertAnswer( 400 );
        verifyNoInteractions( tokens );
    }

    @Test
    void withTheProviderUnknownNothingCanBeChecked() throws Exception {
        when( source.get() ).thenReturn( Optional.empty() );
        post( "logout_token=good.to%2Bken" );
        assertAnswer( 400 );
        verify( browser, never() ).invalidate();
    }

    @Test
    void recordsThatCannotBeDeletedAreAnErrorButTheSessionEnds() throws Exception {
        when( records.deleteFor( any( ProviderSession.class ) ) ).thenThrow( new SQLException( "down" ) );
        post( "logout_token=good.to%2Bken" );
        assertAnswer( 500 );
        verify( browser ).invalidate();
    }

    @ParameterizedTest
    @ValueSource( strings = { "GET", "HEAD", "PUT", "OPTIONS" } )
    void onlyPostIsAnswered( final String method ) throws Exception {
        when( request.getMethod() ).thenReturn( method );
        servlet.service( request, response );
        assertAnswer( 405 );
        verify( response ).setHeader( "Allow", "POST" );
    }

    @Test
    void withoutAnOidcProviderThereIsNoSuchPage() throws Exception {
        when( config.hasOidcClient() ).thenReturn( false );
        post( "logout_token=good.to%2Bken" );
        assertAnswer( 404 );
    }

    @Test
    void withSingleSignOnOffThereIsNoSuchPage() throws Exception {
        SSOConfigHolder.removeConfig( engine );
        post( "logout_token=good.to%2Bken" );
        assertAnswer( 404 );
    }
}
