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
package com.wikantik.boot;

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.EngineSPI;
import com.wikantik.api.spi.SessionSPI;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.GroupPrincipal;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.authorize.Role;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.security.Principal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** When the wiki session is asked, and how often. {@code FilterChainRecordTest} has the outcome with a real engine. */
class WikiAuthenticationFilterTest {

    private final SessionSPI sessions = mock( SessionSPI.class );
    private final Session session = mock( Session.class );
    private final HttpServletRequest request = mock( HttpServletRequest.class );
    private final WikiAuthenticationFilter filter = new WikiAuthenticationFilter();
    private MockedStatic< Wiki > wiki;

    @BeforeEach
    void startFilter() {
        wiki = Mockito.mockStatic( Wiki.class );
        final EngineSPI engines = mock( EngineSPI.class );
        when( engines.find( any( jakarta.servlet.ServletContext.class ), any() ) ).thenReturn( mock( Engine.class ) );
        wiki.when( Wiki::engine ).thenReturn( engines );
        wiki.when( Wiki::session ).thenReturn( sessions );
        when( sessions.find( any(), any() ) ).thenReturn( session );
        final FilterConfig config = mock( FilterConfig.class );
        when( config.getServletContext() ).thenReturn( mock( jakarta.servlet.ServletContext.class ) );
        filter.init( config );

        when( session.getLoginPrincipal() ).thenReturn( new WikiPrincipal( "janne" ) );
        when( session.getRoles() ).thenReturn( new Principal[] { Role.AUTHENTICATED, new GroupPrincipal( "Authenticated" ) } );
        when( request.getSession( false ) ).thenReturn( mock( HttpSession.class ) );
    }

    @AfterEach
    void forget() {
        wiki.close();
        SecurityContextHolder.clearContext();
    }

    private static Authentication known() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void nobodyAsksSoNothingIsLookedUp() throws Exception {
        filter.doFilter( request, mock( HttpServletResponse.class ), ( q, a ) -> { } );
        verifyNoInteractions( sessions, session, request );
    }

    /** A sign-in and a sign-out during the request both count at once. */
    @Test
    void theAnswerFollowsTheWikiSession() throws Exception {
        filter.doFilter( request, mock( HttpServletResponse.class ), ( q, a ) -> {
            assertNull( known() );
            when( session.isAuthenticated() ).thenReturn( true );
            assertTrue( known().isAuthenticated() );
            assertEquals( "janne", known().getName() );
            assertNull( known().getCredentials() );
            when( session.isAuthenticated() ).thenReturn( false );
            assertNull( known() );
        } );
    }

    /** A group may be called like a role; that does not give its members the role. */
    @Test
    void rolesAndGroupsStayApart() throws Exception {
        when( session.isAuthenticated() ).thenReturn( true );
        filter.doFilter( request, mock( HttpServletResponse.class ), ( q, a ) ->
                assertEquals( List.of( "ROLE_Authenticated", "GROUP_Authenticated" ),
                        known().getAuthorities().stream().map( Object::toString ).toList() ) );
    }

    @Test
    void aRequestWithoutASessionGetsNone() throws Exception {
        when( request.getSession( false ) ).thenReturn( null );
        filter.doFilter( request, mock( HttpServletResponse.class ), ( q, a ) -> assertNull( known() ) );
        verify( request, never() ).getSession();
        verify( request, never() ).getSession( true );
        verifyNoInteractions( sessions );
    }

    @Test
    void anApiKeyIsNobodysSignIn() throws Exception {
        when( session.isAuthenticated() ).thenReturn( true );
        when( request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) ).thenReturn( new Object() );
        filter.doFilter( request, mock( HttpServletResponse.class ), ( q, a ) -> assertNull( known() ) );
        verifyNoInteractions( sessions );
    }
}
