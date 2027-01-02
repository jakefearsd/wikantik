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

import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests for {@link AdminAuthFilter} — the filter that enforces AllPermission on /admin/* endpoints.
 */
class AdminAuthFilterTest {

    private TestEngine engine;
    private AdminAuthFilter filter;

    @BeforeEach
    void setUp() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );

        filter = new AdminAuthFilter();
        final FilterConfig filterConfig = Mockito.mock( FilterConfig.class );
        Mockito.doReturn( engine.getServletContext() ).when( filterConfig ).getServletContext();
        filter.init( filterConfig );
    }

    @AfterEach
    void tearDown() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void testOptionsPreflightPassesThroughWithoutAuth() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/admin/users" );
        Mockito.doReturn( "OPTIONS" ).when( request ).getMethod();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        // Chain must be called — OPTIONS passes through without auth check
        verify( chain ).doFilter( request, response );
        // No status set (no 403)
        verify( response, never() ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    @Test
    void testAnonymousRequestReturnsForbidden() throws Exception {
        // Use a fresh anonymous session (not the shared id, which saveText() authenticates)
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/users" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        // Chain must NOT be called — request is blocked
        verify( chain, never() ).doFilter( any(), any() );
        // Must return 403
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    /** Whoever reads a session id in the log can take the session over. */
    @Test
    void theDenialIsLoggedWithoutTheSessionsId() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/users" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        final java.util.List< String > lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        final var appender = new org.apache.logging.log4j.core.appender.AbstractAppender( "denials", null, null, true,
                org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY ) {
            @Override
            public void append( final org.apache.logging.log4j.core.LogEvent event ) {
                lines.add( event.getMessage().getFormattedMessage() );
            }
        };
        appender.start();
        final var logger = ( org.apache.logging.log4j.core.Logger ) org.apache.logging.log4j.LogManager.getLogger( AdminAuthFilter.class );
        final var level = logger.getLevel();
        logger.addAppender( appender );
        logger.setLevel( org.apache.logging.log4j.Level.WARN ); // the tests' own configuration is quieter
        try {
            filter.doFilter( request, response, Mockito.mock( FilterChain.class ) );
        } finally {
            logger.removeAppender( appender );
            logger.setLevel( level );
            appender.stop();
        }
        final String line = lines.stream().filter( l -> l.startsWith( "Admin access denied" ) ).findFirst().orElseThrow();
        final String id = request.getSession( false ).getId();
        assertTrue( id != null && !id.isBlank() );
        assertTrue( !line.contains( id ), line );
        assertTrue( line.contains( "session=" + com.wikantik.auth.SessionTag.ofId( id ) ), line );
    }

    @Test
    void testForbiddenResponseIsValidJson() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/groups" );
        Mockito.doReturn( "POST" ).when( request ).getMethod();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        // Verify JSON structure
        final JsonObject obj = new Gson().fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 403, obj.get( "status" ).getAsInt() );
        assertEquals( "Forbidden", obj.get( "message" ).getAsString() );

        // Verify content type
        verify( response ).setContentType( "application/json" );
        verify( response ).setCharacterEncoding( "UTF-8" );
    }

    /**
     * Verifies that authenticated admin sessions pass through the filter.
     * <p>
     * Note: JAAS authentication is not available in the wikantik-rest test context
     * (user database file path resolves relative to wikantik-main). Admin pass-through
     * is verified indirectly by all AdminGroupResource/AdminPolicyResource tests that
     * successfully return data — those tests bypass the filter (unit-testing the servlet
     * directly), but the filter's logic is structurally identical: check AllPermission,
     * call chain.doFilter if granted.
     * <p>
     * This test verifies the deny path is correctly structured (403 + no chain call)
     * using a non-admin GET request, complementing the POST test above.
     */
    @Test
    void testNonAdminGetRequestReturnsForbidden() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/policy" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    /**
     * SPA navigation (browser GET asking for HTML) bypasses the auth check so
     * the SpaRoutingFilter can serve the React shell. Without this the user
     * sees the static "Access Denied" HTML on every /admin/* navigation when
     * the JSESSIONID cookie is stale or absent — kicking them out of the SPA
     * even though the SPA's own login flow could have recovered.
     */
    @Test
    void testBrowserNavigationPassesThroughForSpaShell() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/knowledge-graph" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html,application/xhtml+xml" ).when( request ).getHeader( "Accept" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        // Pass-through: chain called, no 403.
        verify( chain ).doFilter( request, response );
        verify( response, never() ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    /**
     * fetch() / XHR API calls do NOT advertise text/html in Accept, so the
     * pass-through guard does not apply. The auth check still runs and an
     * unauthenticated request is denied with the JSON 403 envelope.
     */
    @Test
    void testFetchApiCallStillForbiddenWhenUnauthenticated() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/users" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "*/*" ).when( request ).getHeader( "Accept" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( response ).setContentType( "application/json" );
    }

    /**
     * SECURITY REGRESSION (unauthenticated admin bypass, fixed 2026-08-19).
     *
     * The SPA-navigation pass-through keyed only on GET + Accept: text/html.
     * SpaRoutingFilter, further down the chain, treats any path containing a dot
     * (and not ending .html) as a STATIC ASSET and forwards it to the servlet
     * instead of serving the SPA shell. So a browser-shaped request to a dotted
     * admin path — e.g. GET /admin/apikeys/a.b with Accept: text/html — skipped
     * auth here AND fell through to the real admin servlet, which returned live
     * admin data with no authentication. Confirmed live: /admin/apikeys/a.b
     * returned the API-key inventory to an anonymous caller.
     *
     * The bypass must apply ONLY to paths SpaRoutingFilter will actually answer
     * with the shell, i.e. never to a dotted non-.html path.
     */
    @Test
    void testDottedAdminPathWithHtmlAcceptIsStillAuthChecked() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/apikeys/a.b" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html,application/xhtml+xml" ).when( request ).getHeader( "Accept" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        // A dotted path must never bypass auth: it would reach the servlet, not the shell.
        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    /**
     * The container matches this filter on the decoded, normalised path, so an address that only decodes to
     * {@code /admin/...} arrives here too. SpaRoutingFilter judges the raw address and does not take it for a
     * shell route, so letting it through unchecked hands the admin controller to an anonymous caller: the
     * API-key list, the audit log, every admin GET.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource( strings = { "/%61dmin/apikeys", "//admin/apikeys",
            "/admin;x=1/apikeys", "/x/../admin/apikeys", "/%2Fadmin/apikeys", "/Admin/apikeys" } )
    void anAddressThatOnlyDecodesToAnAdminPathIsAuthChecked( final String address ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( address );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html,application/xhtml+xml" ).when( request ).getHeader( "Accept" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    /**
     * The legitimate SPA route (no dot) must still pass through so the shell is
     * served — the UX reason the bypass exists. Guards against over-correcting
     * the security fix into a broken admin SPA.
     */
    @Test
    void testExtensionlessAdminNavigationStillPassesThrough() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/connectors/42" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html,application/xhtml+xml" ).when( request ).getHeader( "Accept" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain ).doFilter( request, response );
        verify( response, never() ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    /**
     * A non-GET request — even one whose Accept includes text/html — still
     * gets auth-checked. SPA navigation is GET-only.
     */
    @Test
    void testHtmlAcceptOnPostStillForbidden() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/users/bulk-action" );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "text/html,application/json" ).when( request ).getHeader( "Accept" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    // ---- mutation-testing follow-up: the allow path and the exact shape of each refusal

    @Test
    void anAuthenticatedAdminReachesTheServlet() throws Exception {
        // saveText authenticates the shared mock session as admin; the request below resolves to that session.
        engine.saveText( "AdminAuthProbe", "x" );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/admin/users" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain ).doFilter( request, response );
        verify( response, never() ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        engine.deleteQuietly( "AdminAuthProbe" );
    }

    @Test
    void aBrowserThatIsRefusedOnANonNavigationRequestGetsTheHtmlDeniedPage() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/users/bulk-action" );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "text/html" ).when( request ).getHeader( "Accept" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        filter.doFilter( request, response, Mockito.mock( FilterChain.class ) );

        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
        verify( response ).setContentType( "text/html" );
        verify( response, never() ).setContentType( "application/json" );
        assertTrue( sw.toString().contains( "<h1>Access Denied</h1>" ), sw.toString() );
        assertFalse( sw.toString().contains( "https://" ), "the page asks nobody else for anything (SDS-32)" );
    }

    @Test
    void aClientWithNoAcceptHeaderIsRefusedWithJsonNotHtml() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/users" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( null ).when( request ).getHeader( "Accept" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setContentType( "application/json" );
        assertEquals( "{\"error\":true,\"status\":403,\"message\":\"Forbidden\"}", sw.toString() );
    }

    @Test
    void aBrowserNavigationToAnHtmlFilePassesThroughButAnyOtherDottedPathIsAuthChecked() throws Exception {
        for ( final String path : new String[] { "/admin/page.html", "/admin/a.b", "/admin/x.json", "/admin/a.html.js" } ) {
            final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( path );
            Mockito.doReturn( "GET" ).when( request ).getMethod();
            Mockito.doReturn( "text/html" ).when( request ).getHeader( "Accept" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
            final FilterChain chain = Mockito.mock( FilterChain.class );

            filter.doFilter( request, response, chain );

            if ( path.endsWith( ".html" ) ) {
                verify( chain ).doFilter( request, response );
            } else {
                verify( chain, never() ).doFilter( any(), any() );
                verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
            }
        }
    }

    @Test
    void aDotInTheContextPathDoesNotMakeAnAdminNavigationLookLikeAStaticAsset() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/wiki.v2/admin/connectors" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html" ).when( request ).getHeader( "Accept" );
        Mockito.doReturn( "/wiki.v2" ).when( request ).getContextPath();
        Mockito.doReturn( "/wiki.v2/admin/connectors" ).when( request ).getRequestURI();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain ).doFilter( request, response );
    }

    @Test
    void aDottedPathBehindAContextPathIsStillAuthChecked() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/wikantik/admin/apikeys/a.b" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html" ).when( request ).getHeader( "Accept" );
        Mockito.doReturn( "/wikantik" ).when( request ).getContextPath();
        Mockito.doReturn( "/wikantik/admin/apikeys/a.b" ).when( request ).getRequestURI();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }

    @Test
    void aNullContextPathAndANullRequestUriAreTolerated() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/x" );
        Mockito.doReturn( "GET" ).when( request ).getMethod();
        Mockito.doReturn( "text/html" ).when( request ).getHeader( "Accept" );
        Mockito.doReturn( null ).when( request ).getContextPath();
        Mockito.doReturn( null ).when( request ).getRequestURI();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        final FilterChain chain = Mockito.mock( FilterChain.class );

        filter.doFilter( request, response, chain );

        // No address is not an address the shell filter serves: it is checked like any other request.
        verify( chain, never() ).doFilter( any(), any() );
        verify( response ).setStatus( HttpServletResponse.SC_FORBIDDEN );
    }
}
