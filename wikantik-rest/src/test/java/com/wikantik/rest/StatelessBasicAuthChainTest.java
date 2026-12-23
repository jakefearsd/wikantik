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
package com.wikantik.rest;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.RequestScopedSessions;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Session;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionEventDispatcher;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiSecurityEvent;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A cookieless HTTP Basic request through the real auth filters of {@code SecurityConfig} ({@link BasicAuthFilter},
 * {@link RememberMeAuthFilter}, {@link MustChangePasswordFilter}, and {@link AdminAuthFilter} on {@code /admin/*})
 * into a real resource, against a real engine: it authenticates, authorises and audits exactly as a session-backed
 * login did, but no {@link HttpSession} is ever created and the request's {@code WikiSession} is registered nowhere
 * that outlives the request. A Basic request that carries a live session cookie keeps using that session.
 */
class StatelessBasicAuthChainTest {

    private static TestEngine engine;
    private static PageResource pages;
    private static AdminUserResource adminUsers;
    private static List< Filter > apiFilters;
    private static List< Filter > adminFilters;

    private final Gson gson = new Gson();
    private final List< WikiSecurityEvent > loginEvents = new CopyOnWriteArrayList<>();
    private final WikiEventListener loginListener = this::captureLoginEvent;

    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
        pages = RestTestSupport.initServlet( PageResource::new, engine );
        adminUsers = RestTestSupport.initServlet( AdminUserResource::new, engine );
        final FilterConfig config = HttpMockFactory.createFilterConfig( engine.getServletContext() );
        final BasicAuthFilter basic = new BasicAuthFilter();
        basic.init( config );
        final RememberMeAuthFilter rememberMe = new RememberMeAuthFilter();
        rememberMe.init( config );
        final MustChangePasswordFilter mustChange = new MustChangePasswordFilter();
        mustChange.init( config );
        final AdminAuthFilter admin = new AdminAuthFilter();
        admin.init( config );
        // SecurityConfig order: BasicAuthFilter, (AttachmentApiKeyFilter: /api/attachments only), RememberMeAuthFilter,
        // MustChangePasswordFilter, AdminAuthFilter (/admin/* only).
        apiFilters = List.of( basic, rememberMe, mustChange );
        adminFilters = List.of( basic, rememberMe, mustChange, admin );
        engine.saveText( "StatelessBasicRead", "Readable by any authenticated caller." );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @BeforeEach
    void listen() {
        engine.getManager( AuthenticationManager.class ).addWikiEventListener( loginListener );
    }

    @AfterEach
    void unlisten() {
        engine.getManager( AuthenticationManager.class ).removeWikiEventListener( loginListener );
    }

    private void captureLoginEvent( final WikiEvent event ) {
        if ( event instanceof WikiSecurityEvent se
                && ( se.getType() == WikiSecurityEvent.LOGIN_AUTHENTICATED || se.getType() == WikiSecurityEvent.LOGIN_FAILED ) ) {
            loginEvents.add( se );
        }
    }

    // ---------------------------------------------------------------- stateless: no session, same identity

    @Test
    void aCookielessBasicReadAuthenticatesAndCreatesNoSession() throws Exception {
        final String login = newUser( false, false );
        final int registeredBefore = SessionMonitor.getInstance( engine ).sessions();
        final Call call = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );

        call.run( apiFilters, pages::doGet );

        assertEquals( 200, call.status(), call.body() );
        assertTrue( call.body().contains( "Readable by any authenticated caller." ), call.body() );
        assertNotNull( call.seen, "the request must reach the resource" );
        assertTrue( call.seen.isAuthenticated(), "the resource must see an authenticated caller" );
        assertEquals( login, call.seen.getLoginPrincipal().getName() );
        assertTrue( call.seen.hasPrincipal( Role.AUTHENTICATED ) );
        assertNoSession( call );
        assertEquals( registeredBefore, SessionMonitor.getInstance( engine ).sessions(),
            "nothing may be registered in the session monitor" );
        assertNotRegisteredWithDispatcher( call.seen );
        assertEquals( List.of( "LOGIN_AUTHENTICATED:" + login ), loginEventNames(),
            "one login.ok per request, as before" );
        assertEquals( "true", loginEvents.get( 0 ).getAttributes().get( WikiSecurityEvent.ATTR_REQUEST_SCOPED ),
            "a stateless login is marked so the security log keeps it at DEBUG" );
    }

    @Test
    void aCookielessBasicWriteSavesAsTheCallerAndCreatesNoSession() throws Exception {
        final String login = newUser( false, false );
        final String page = "StatelessBasicWrite" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 8 );
        final JsonObject json = new JsonObject();
        json.addProperty( "content", "Written over stateless Basic." );
        final Call call = Call.put( "/api/pages/" + page, "/" + page, basic( login, PASSWORD ), json.toString() );

        call.run( apiFilters, pages::doPut );

        assertEquals( 200, call.status(), call.body() );
        assertNoSession( call );
        assertNotRegisteredWithDispatcher( call.seen );
        assertEquals( login, engine.getManager( PageManager.class ).getPage( page ).getAuthor(),
            "the save is attributed to the Basic caller's login" );
    }

    @Test
    void consecutiveCookielessRequestsNeverShareAnIdentity() throws Exception {
        final String first = newUser( false, false );
        final String second = newUser( false, false );
        final Call a = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( first, PASSWORD ) );
        a.run( apiFilters, pages::doGet );
        final Call anon = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", null );
        anon.run( apiFilters, pages::doGet );
        final Call b = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( second, PASSWORD ) );
        b.run( apiFilters, pages::doGet );

        assertEquals( first, a.seen.getLoginPrincipal().getName() );
        assertFalse( anon.seen.isAuthenticated(), "a later anonymous request on the same thread must not inherit a login" );
        assertEquals( second, b.seen.getLoginPrincipal().getName() );
        assertNotSame( a.seen, b.seen );
        assertNoSession( a );
        assertNoSession( b );
    }

    @Test
    void anAdminGroupMemberPassesTheAdminFilterAndANonMemberIsRefused() throws Exception {
        final String adminLogin = newUser( false, false );
        engine.getManager( GroupManager.class ).getGroup( "Admin" ).add( new com.wikantik.auth.WikiPrincipal( adminLogin ) );
        try {
            final Call ok = Call.get( "/admin/users", null, basic( adminLogin, PASSWORD ) );
            ok.run( adminFilters, adminUsers::doGet );
            assertEquals( 200, ok.status(), ok.body() );
            assertNoSession( ok );

            final String plain = newUser( false, false );
            final Call refused = Call.get( "/admin/users", null, basic( plain, PASSWORD ) );
            refused.run( adminFilters, adminUsers::doGet );
            assertEquals( 403, refused.status(), refused.body() );
            assertNull( refused.seen, "a non-admin never reaches the resource" );
            assertNoSession( refused );
        } finally {
            engine.getManager( GroupManager.class ).getGroup( "Admin" )
                .remove( new com.wikantik.auth.WikiPrincipal( adminLogin ) );
        }
    }

    @Test
    void anAsynchronousRequestKeepsItsSessionUntilItCompletes() throws Exception {
        final String login = newUser( false, false );
        final Call call = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );
        final jakarta.servlet.AsyncContext async = Mockito.mock( jakarta.servlet.AsyncContext.class );
        final AtomicReference< jakarta.servlet.AsyncListener > listener = new AtomicReference<>();
        Mockito.doAnswer( inv -> {
            listener.set( inv.getArgument( 0 ) );
            return null;
        } ).when( async ).addListener( Mockito.any( jakarta.servlet.AsyncListener.class ) );
        Mockito.doReturn( async ).when( call.request ).getAsyncContext();

        call.run( apiFilters, ( req, resp ) -> Mockito.doReturn( true ).when( call.request ).isAsyncStarted() );

        assertSame( call.seen, RequestScopedSessions.find( engine, call.request ),
            "a parked request still resolves its own session" );
        assertNotNull( listener.get(), "the release waits for the asynchronous request to end" );
        listener.get().onComplete( new jakarta.servlet.AsyncEvent( async ) );
        assertNoSession( call );
        assertNotRegisteredWithDispatcher( call.seen );
    }

    // ---------------------------------------------------------------- review focus: refusals unchanged and audited

    @Test
    void wrongCredentialsAreRefusedAndAudited() throws Exception {
        final String login = newUser( false, false );
        final Call call = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, "not-the-password" ) );

        call.run( apiFilters, pages::doGet );

        assertEquals( 401, call.status(), call.body() );
        assertEquals( "Basic realm=\"Wikantik\"", call.header( "WWW-Authenticate" ) );
        assertTrue( call.body().contains( "Invalid credentials" ), call.body() );
        assertNull( call.seen, "a refused request never reaches the resource" );
        assertNoSession( call );
        assertEquals( List.of( "LOGIN_FAILED:" + login ), loginEventNames(), "the failure is still audited" );
    }

    @Test
    void anUnknownUserIsRefusedAndAudited() throws Exception {
        final String login = "nobody" + UUID.randomUUID().toString().substring( 0, 8 );
        final Call call = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );

        call.run( apiFilters, pages::doGet );

        assertEquals( 401, call.status(), call.body() );
        assertNull( call.seen );
        assertNoSession( call );
        assertEquals( List.of( "LOGIN_FAILED:" + login ), loginEventNames() );
    }

    @Test
    void aLockedAccountIsRefusedAndAudited() throws Exception {
        final String login = newUser( true, false );
        final Call call = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );

        call.run( apiFilters, pages::doGet );

        assertEquals( 401, call.status(), call.body() );
        assertNull( call.seen, "a locked account never reaches the resource" );
        assertNoSession( call );
        assertEquals( List.of( "LOGIN_FAILED:" + login ), loginEventNames(), "the refusal is still audited" );
    }

    @Test
    void aMustChangePasswordAccountIsGatedAndAudited() throws Exception {
        final String login = newUser( false, true );
        final Call call = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );

        call.run( apiFilters, pages::doGet );

        assertEquals( 403, call.status(), call.body() );
        assertTrue( call.body().contains( PasswordChangeGate.ERROR_CODE ), call.body() );
        assertNull( call.seen, "the gate stops the request before the resource" );
        assertNoSession( call );
        assertEquals( List.of( "LOGIN_AUTHENTICATED:" + login ), loginEventNames(),
            "the login itself succeeded and is audited, then the gate refuses" );
    }

    // ---------------------------------------------------------------- a request with a live session keeps it

    @Test
    void aBasicRequestWithALiveSessionCookieUsesThatSessionAsBefore() throws Exception {
        final String login = newUser( false, false );
        final HttpSession live = HttpMockFactory.createHttpSession( "live-" + UUID.randomUUID() );
        final Call first = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );
        first.withLiveSession( live );
        first.run( apiFilters, pages::doGet );

        assertEquals( 200, first.status(), first.body() );
        final Session persistent = SessionMonitor.getInstance( engine ).find( live );
        assertSame( persistent, first.seen, "a cookie-bearing Basic request logs into its HTTP session's WikiSession" );
        assertTrue( persistent.isAuthenticated() );

        final Call second = Call.get( "/api/pages/StatelessBasicRead", "/StatelessBasicRead", basic( login, PASSWORD ) );
        second.withLiveSession( live );
        second.run( apiFilters, pages::doGet );
        assertEquals( 200, second.status(), second.body() );
        assertSame( persistent, second.seen );
        assertEquals( List.of( "LOGIN_AUTHENTICATED:" + login ), loginEventNames(),
            "an already-authenticated session is not logged in again" );
        assertTrue( loginEvents.get( 0 ).getAttributes().isEmpty(), "a session login is logged at INFO as before" );
        SessionMonitor.getInstance( engine ).remove( live );
    }

    // ---------------------------------------------------------------- helpers

    private static final String PASSWORD = "Stateless-Basic-9x!";

    private static String newUser( final boolean locked, final boolean mustChange ) throws Exception {
        final String login = "sb" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 10 );
        final UserDatabase db = engine.getManager( UserManager.class ).getUserDatabase();
        final UserProfile profile = db.newProfile();
        profile.setLoginName( login );
        profile.setFullname( "Stateless " + login );
        profile.setEmail( login + "@example.org" );
        profile.setPassword( PASSWORD );
        if ( locked ) {
            profile.setLockExpiry( new Date( System.currentTimeMillis() + 3_600_000L ) );
        }
        profile.setPasswordMustChange( mustChange );
        db.save( profile );
        return login;
    }

    private static String basic( final String user, final String password ) {
        return "Basic " + Base64.getEncoder().encodeToString( ( user + ":" + password ).getBytes( StandardCharsets.UTF_8 ) );
    }

    private List< String > loginEventNames() {
        final List< String > out = new ArrayList<>();
        for ( final WikiSecurityEvent e : loginEvents ) {
            final Object p = e.getPrincipal();
            out.add( ( e.getType() == WikiSecurityEvent.LOGIN_AUTHENTICATED ? "LOGIN_AUTHENTICATED:" : "LOGIN_FAILED:" )
                + ( p instanceof Principal pr ? pr.getName() : String.valueOf( p ) ) );
        }
        return out;
    }

    private static void assertNoSession( final Call call ) {
        assertEquals( 0, call.sessionsCreated, "no HttpSession may be created for a cookieless Basic request" );
        assertNull( call.request.getSession( false ) );
        assertNull( call.request.getAttribute( RequestScopedSessions.ATTRIBUTE ),
            "the request-scoped WikiSession is released when the request ends" );
    }

    private static void assertNotRegisteredWithDispatcher( final Session seen ) {
        assertTrue( seen instanceof WikiSession );
        final SessionEventDispatcher dispatcher = SessionEventDispatcher.forEngine( engine,
            engine.getManager( GroupManager.class ), engine.getManager( AuthenticationManager.class ),
            engine.getManager( UserManager.class ) );
        assertFalse( dispatcher.isRegistered( ( WikiSession ) seen ),
            "the request-scoped WikiSession must not stay registered for events after the request" );
    }

    /** One request: a session-tracking mock request, a capturing response, and the session the resource saw. */
    private static final class Call {

        final HttpServletRequest request;
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter out = new StringWriter();
        final Map< String, String > headers = new HashMap<>();
        final AtomicReference< HttpSession > session = new AtomicReference<>();
        final int[] status = { 200 };
        int sessionsCreated;
        Session seen;
        String requestedSessionId;

        private Call( final String method, final String uri, final String pathInfo, final String authorization,
                      final String body ) throws IOException {
            request = HttpMockFactory.createHttpRequest( uri );
            Mockito.doReturn( method ).when( request ).getMethod();
            Mockito.doReturn( pathInfo ).when( request ).getPathInfo();
            Mockito.doReturn( uri ).when( request ).getRequestURI();
            Mockito.doReturn( "" ).when( request ).getContextPath();
            Mockito.doReturn( "application/json" ).when( request ).getHeader( "Accept" );
            Mockito.doReturn( authorization ).when( request ).getHeader( "Authorization" );
            Mockito.doReturn( null ).when( request ).getCookies();
            Mockito.doAnswer( inv -> requestedSessionId ).when( request ).getRequestedSessionId();
            Mockito.doReturn( false ).when( request ).isAsyncStarted();
            if ( body != null ) {
                Mockito.doReturn( new BufferedReader( new StringReader( body ) ) ).when( request ).getReader();
                Mockito.doReturn( "application/json" ).when( request ).getContentType();
            }
            final Map< String, Object > attributes = new HashMap<>();
            Mockito.doAnswer( inv -> {
                if ( inv.getArgument( 1 ) == null ) {
                    attributes.remove( ( String ) inv.getArgument( 0 ) );
                } else {
                    attributes.put( inv.getArgument( 0 ), inv.getArgument( 1 ) );
                }
                return null;
            } ).when( request ).setAttribute( Mockito.anyString(), Mockito.any() );
            Mockito.doAnswer( inv -> attributes.get( ( String ) inv.getArgument( 0 ) ) ).when( request )
                .getAttribute( Mockito.anyString() );
            Mockito.doAnswer( inv -> attributes.remove( ( String ) inv.getArgument( 0 ) ) ).when( request )
                .removeAttribute( Mockito.anyString() );
            Mockito.doAnswer( inv -> session.get() ).when( request ).getSession( false );
            Mockito.doAnswer( inv -> create() ).when( request ).getSession( true );
            Mockito.doAnswer( inv -> create() ).when( request ).getSession();
            Mockito.doReturn( new PrintWriter( out ) ).when( response ).getWriter();
            Mockito.doAnswer( inv -> {
                status[ 0 ] = inv.getArgument( 0 );
                return null;
            } ).when( response ).setStatus( Mockito.anyInt() );
            Mockito.doAnswer( inv -> {
                status[ 0 ] = inv.getArgument( 0 );
                return null;
            } ).when( response ).sendError( Mockito.anyInt() );
            Mockito.doAnswer( inv -> {
                status[ 0 ] = inv.getArgument( 0 );
                return null;
            } ).when( response ).sendError( Mockito.anyInt(), Mockito.anyString() );
            Mockito.doAnswer( inv -> headers.put( inv.getArgument( 0 ), inv.getArgument( 1 ) ) ).when( response )
                .setHeader( Mockito.anyString(), Mockito.anyString() );
        }

        static Call get( final String uri, final String pathInfo, final String authorization ) throws IOException {
            return new Call( "GET", uri, pathInfo, authorization, null );
        }

        static Call put( final String uri, final String pathInfo, final String authorization, final String body )
                throws IOException {
            return new Call( "PUT", uri, pathInfo, authorization, body );
        }

        void withLiveSession( final HttpSession live ) {
            session.set( live );
            requestedSessionId = live.getId();
        }

        private HttpSession create() {
            HttpSession s = session.get();
            if ( s == null ) {
                s = HttpMockFactory.createHttpSession( "created-" + UUID.randomUUID() );
                session.set( s );
                sessionsCreated++;
            }
            return s;
        }

        void run( final List< Filter > filters, final Endpoint endpoint ) throws IOException, ServletException {
            final FilterChain terminal = ( req, resp ) -> {
                seen = Wiki.session().find( engine, ( HttpServletRequest ) req );
                endpoint.serve( ( HttpServletRequest ) req, ( HttpServletResponse ) resp );
            };
            chain( filters, 0, terminal ).doFilter( request, response );
        }

        private static FilterChain chain( final List< Filter > filters, final int i, final FilterChain terminal ) {
            if ( i == filters.size() ) {
                return terminal;
            }
            return ( final ServletRequest req, final ServletResponse resp ) ->
                filters.get( i ).doFilter( req, resp, chain( filters, i + 1, terminal ) );
        }

        int status() {
            return status[ 0 ];
        }

        String body() {
            return out.toString();
        }

        String header( final String name ) {
            return headers.get( name );
        }
    }

    @FunctionalInterface
    private interface Endpoint {
        void serve( HttpServletRequest request, HttpServletResponse response ) throws IOException, ServletException;
    }
}
