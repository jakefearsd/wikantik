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
package com.wikantik.auth;

import com.wikantik.TestEngine;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.authorize.Role;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.event.WikiSecurityEvent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * The per-engine {@link SessionEventDispatcher} must not make one login cost O(live sessions). Under a stateless
 * Basic-auth soak every request minted a session that stayed live for the 60-minute HTTP session timeout, and every
 * login event (one {@code LOGIN_AUTHENTICATED} plus several {@code PRINCIPAL_ADD}s) was handed to every one of them,
 * so CPU grew from ~3% to ~33% within an hour (CAMPAIGN-2026-12-05-bluegreen, finding 2).
 */
class SessionEventDispatcherTest {

    private static final int LIVE_SESSIONS = 2_000;

    /** Cost: an isolated dispatcher over mocked sessions, counting {@code actionPerformed} calls (not timing). */
    @Nested
    class Cost {

        private SessionEventDispatcher dispatcher;
        private final List< WikiSession > bystanders = new ArrayList<>();

        @BeforeEach
        void setUp() {
            dispatcher = SessionEventDispatcher.forEngine( mock( Engine.class ), mock( GroupManager.class ),
                    mock( AuthenticationManager.class ), mock( UserManager.class ) );
            for( int i = 0; i < LIVE_SESSIONS; i++ ) {
                final WikiSession s = mock( WikiSession.class );
                bystanders.add( s );
                dispatcher.register( s );
            }
        }

        private long bystanderCalls() {
            long calls = 0;
            for( final WikiSession s : bystanders ) {
                for( final Invocation inv : Mockito.mockingDetails( s ).getInvocations() ) {
                    if( "actionPerformed".equals( inv.getMethod().getName() ) ) {
                        calls++;
                    }
                }
            }
            return calls;
        }

        private WikiSession registeredTarget() {
            final WikiSession target = mock( WikiSession.class );
            dispatcher.register( target );
            return target;
        }

        @Test
        void loginAuthenticated_reachesOnlyTheTargetSession() {
            final WikiSession target = registeredTarget();
            final WikiSecurityEvent e = new WikiSecurityEvent( this, WikiSecurityEvent.LOGIN_AUTHENTICATED,
                    new WikiPrincipal( "janne" ), target );

            dispatcher.actionPerformed( e );

            Mockito.verify( target ).actionPerformed( e );
            assertEquals( 0, bystanderCalls(), "one login must not touch the other " + LIVE_SESSIONS + " live sessions" );
        }

        @Test
        void principalAdd_reachesOnlyTheTargetSession() {
            final WikiSession target = registeredTarget();
            final WikiSecurityEvent e = new WikiSecurityEvent( this, WikiSecurityEvent.PRINCIPAL_ADD, Role.AUTHENTICATED, target );

            dispatcher.actionPerformed( e );

            Mockito.verify( target ).actionPerformed( e );
            assertEquals( 0, bystanderCalls() );
        }

        @Test
        void loginFailedAndInitiated_touchNoBystander() {
            final WikiSession target = registeredTarget();
            dispatcher.actionPerformed( new WikiSecurityEvent( this, WikiSecurityEvent.LOGIN_FAILED, new WikiPrincipal( "x" ), target ) );
            dispatcher.actionPerformed( new WikiSecurityEvent( this, WikiSecurityEvent.LOGIN_INITIATED, new WikiPrincipal( "x" ), target ) );

            assertEquals( 0, bystanderCalls() );
        }

        @Test
        void profileSave_reachesOnlyTheSourceSession() {
            final WikiSession source = registeredTarget();
            final WikiSecurityEvent e = new WikiSecurityEvent( source, WikiSecurityEvent.PROFILE_SAVE, new Object() );

            dispatcher.actionPerformed( e );

            Mockito.verify( source ).actionPerformed( e );
            assertEquals( 0, bystanderCalls() );
        }

        @Test
        void eventForAnUnregisteredSession_reachesNobody() {
            final WikiSession stranger = mock( WikiSession.class );
            dispatcher.actionPerformed( new WikiSecurityEvent( this, WikiSecurityEvent.LOGIN_AUTHENTICATED,
                    new WikiPrincipal( "janne" ), stranger ) );

            Mockito.verifyNoInteractions( stranger );
            assertEquals( 0, bystanderCalls() );
        }

        @Test
        void eventsNoSessionActsOn_reachNobody() {
            dispatcher.actionPerformed( new WikiSecurityEvent( this, WikiSecurityEvent.LOGIN_AUTHENTICATED, null ) );
            dispatcher.actionPerformed( new WikiPageEvent( this, WikiPageEvent.PAGE_REQUESTED, "Main" ) );

            assertEquals( 0, bystanderCalls() );
        }

        @Test
        void groupEvents_stillReachEveryLiveSession() {
            final Group group = mock( Group.class );
            final WikiSecurityEvent e = new WikiSecurityEvent( this, WikiSecurityEvent.GROUP_REMOVE, group );

            dispatcher.actionPerformed( e );

            assertEquals( LIVE_SESSIONS, bystanderCalls(), "a group change may concern any session: broadcast" );
        }
    }

    /** Behaviour: real sessions and a real authentication manager; login semantics and listener-side events unchanged. */
    @Nested
    class Behaviour {

        private TestEngine engine;
        private AuthenticationManager auth;
        private final List< WikiSecurityEvent > managerEvents = new ArrayList<>();
        private final WikiEventListener recorder = ( final WikiEvent event ) -> {
            if( event instanceof WikiSecurityEvent e ) {
                managerEvents.add( e );
            }
        };

        @BeforeEach
        void setUp() throws Exception {
            engine = new TestEngine( TestEngine.getTestProperties() );
            auth = engine.getManager( AuthenticationManager.class );
            auth.addWikiEventListener( recorder );
        }

        @AfterEach
        void tearDown() {
            auth.removeWikiEventListener( recorder );
        }

        private HttpServletRequest request() {
            final HttpSession httpSession = mock( HttpSession.class );
            final HttpServletRequest request = mock( HttpServletRequest.class );
            Mockito.doReturn( httpSession ).when( request ).getSession( false );
            Mockito.doReturn( "rotated" ).when( request ).changeSessionId();
            return request;
        }

        @Test
        void passwordLogin_authenticatesTheTargetSessionOnly() throws Exception {
            final Session bystander = WikiSession.guestSession( engine );
            final Session session = WikiSession.guestSession( engine );

            assertTrue( auth.login( session, request(), Users.JANNE, Users.JANNE_PASS ) );

            assertTrue( session.isAuthenticated() );
            assertEquals( Users.JANNE, session.getLoginPrincipal().getName() );
            assertTrue( session.hasPrincipal( Role.AUTHENTICATED ) );
            assertTrue( session.hasPrincipal( Role.ALL ) );
            assertTrue( session.getPrincipals().length >= 2,
                    "the profile principals (login, full name, wiki name) are injected on LOGIN_AUTHENTICATED" );
            assertFalse( bystander.isAuthenticated() );
            assertTrue( bystander.isAnonymous() );
        }

        @Test
        void passwordLogin_stillFiresExactlyOneLoginAuthenticatedToManagerListeners() throws Exception {
            final Session session = WikiSession.guestSession( engine );

            assertTrue( auth.login( session, request(), Users.JANNE, Users.JANNE_PASS ) );

            final long loginOk = managerEvents.stream().filter( e -> e.getType() == WikiSecurityEvent.LOGIN_AUTHENTICATED ).count();
            assertEquals( 1, loginOk, "audit (login.ok), last-login and metrics listeners see one login: " + managerEvents );
            assertTrue( managerEvents.stream().allMatch( e -> e.getTarget() == session ) );
        }

        @Test
        void failedPasswordLogin_leavesTheSessionAnonymous_andStillFiresLoginFailed() throws Exception {
            final Session session = WikiSession.guestSession( engine );

            assertFalse( auth.login( session, request(), Users.JANNE, "wrong" ) );

            assertFalse( session.isAuthenticated() );
            assertEquals( 1, managerEvents.stream().filter( e -> e.getType() == WikiSecurityEvent.LOGIN_FAILED ).count() );
        }
    }
}
