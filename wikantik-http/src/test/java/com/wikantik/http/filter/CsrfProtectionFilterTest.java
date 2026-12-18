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
package com.wikantik.http.filter;

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.EngineSPI;
import com.wikantik.api.spi.SessionSPI;
import com.wikantik.api.spi.Wiki;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CsrfProtectionFilterTest {

    @Test
    void sparqlEndpointIsCsrfExemptLikeRestApi() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/sparql" ).when( request ).getServletPath();
        assertTrue( CsrfProtectionFilter.isRestApiEndpoint( request ),
                "/sparql is public read-only and must be CSRF-exempt" );
    }

    @Test
    void nonApiEndpointIsNotCsrfExempt() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/some/other/path" ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isRestApiEndpoint( request ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "POST", "PUT", "DELETE", "PATCH", "post", "put", "delete", "patch" } )
    void testIsStateChangingRecognizesAllMutatingMethods( final String method ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( method ).when( request ).getMethod();
        assertTrue( CsrfProtectionFilter.isStateChanging( request ),
                    method + " must be treated as a state-changing method" );
    }

    @ParameterizedTest
    @ValueSource( strings = { "GET", "HEAD", "OPTIONS", "TRACE" } )
    void testIsStateChangingRejectsSafeMethods( final String method ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( method ).when( request ).getMethod();
        assertFalse( CsrfProtectionFilter.isStateChanging( request ),
                     method + " must not be treated as state-changing" );
    }

    @Test
    void testIsOriginAllowedWhenHeaderAbsent() {
        // Server-to-server / curl has no Origin header — allow through.
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getHeader( "Origin" );
        assertTrue( CsrfProtectionFilter.isOriginAllowed( request, "https://wiki.example.com" ) );
    }

    @Test
    void testIsOriginAllowedWhenHeaderMatches() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "https://wiki.example.com" ).when( request ).getHeader( "Origin" );
        assertTrue( CsrfProtectionFilter.isOriginAllowed( request, "https://wiki.example.com,https://other.example.com" ) );
    }

    @Test
    void testIsOriginAllowedWhenHeaderMismatches() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "https://evil.example.com" ).when( request ).getHeader( "Origin" );
        assertFalse( CsrfProtectionFilter.isOriginAllowed( request, "https://wiki.example.com" ) );
    }

    @Test
    void testIsOriginAllowedWithEmptyWhitelistRejectsCrossOrigin() {
        // No whitelist configured — any browser-originating request is suspicious.
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "https://evil.example.com" ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "https" ).when( request ).getScheme();
        Mockito.doReturn( "wiki.example.com" ).when( request ).getHeader( "Host" );
        assertFalse( CsrfProtectionFilter.isOriginAllowed( request, "" ) );
    }

    @Test
    void testIsOriginAllowedForSameOriginLocalhost() {
        // Regression for "Rejected state-changing request from Origin 'http://localhost:8080'":
        // browsers send Origin on same-origin state-changing requests, and same-origin must
        // always be allowed regardless of the whitelist (even when the whitelist is empty).
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "http://localhost:8080" ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "http" ).when( request ).getScheme();
        Mockito.doReturn( "localhost:8080" ).when( request ).getHeader( "Host" );

        assertTrue( CsrfProtectionFilter.isOriginAllowed( request, "" ),
                "Same-origin request must be allowed even with an empty whitelist" );
    }

    @Test
    void testIsOriginAllowedForSameOriginProductionHost() {
        // Same-origin over HTTPS against the public host with a non-empty whitelist
        // that does NOT mention the public host: must still be allowed.
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "https://wiki.example.com" ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "https" ).when( request ).getScheme();
        Mockito.doReturn( "wiki.example.com" ).when( request ).getHeader( "Host" );

        assertTrue( CsrfProtectionFilter.isOriginAllowed( request, "https://other.example.com" ) );
    }

    @Test
    void testIsOriginAllowedRejectsCrossOriginMatchingHostPrefix() {
        // Naive substring / prefix matching would allow https://localhost:8080.evil.com —
        // verify the same-origin path uses exact scheme+host comparison.
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "http://localhost:8080.evil.com" ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "http" ).when( request ).getScheme();
        Mockito.doReturn( "localhost:8080" ).when( request ).getHeader( "Host" );

        assertFalse( CsrfProtectionFilter.isOriginAllowed( request, "" ),
                "Host prefix that happens to start with the server host must not be treated as same-origin" );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/wikantik-admin-mcp", "/knowledge-mcp" } )
    void testIsMcpEndpointReturnsTrue( final String servletPath ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( servletPath ).when( request ).getServletPath();
        assertTrue( CsrfProtectionFilter.isMcpEndpoint( request ) );
    }

    @Test
    void workMcpIsNoLongerAnMcpEndpoint() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/work-mcp" ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isMcpEndpoint( request ) );
    }

    @Test
    void aPostToWorkMcpWithoutATokenIsRefusedLikeAnyOtherPath() throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/work-mcp" ).when( request ).getServletPath();
        Mockito.doReturn( "/work-mcp" ).when( request ).getRequestURI();
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( null ).when( request ).getHeader( "Origin" );
        final ServletContext servletContext = Mockito.mock( ServletContext.class );
        Mockito.doReturn( servletContext ).when( request ).getServletContext();
        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( servletContext, null );
        final Session session = Mockito.mock( Session.class );
        Mockito.doReturn( "real-token" ).when( session ).antiCsrfToken();
        final SessionSPI sessionSpi = Mockito.mock( SessionSPI.class );
        Mockito.doReturn( session ).when( sessionSpi ).find( engine, request );
        try ( MockedStatic< Wiki > wikiMock = Mockito.mockStatic( Wiki.class ) ) {
            wikiMock.when( Wiki::engine ).thenReturn( engineSpi );
            wikiMock.when( Wiki::session ).thenReturn( sessionSpi );
            new CsrfProtectionFilter().doFilter( request, response, chain );
        }
        Mockito.verify( response ).sendRedirect( "/error/Forbidden.html" );
        Mockito.verify( chain, Mockito.never() ).doFilter( request, response );
    }

    @Test
    void testIsMcpEndpointReturnsFalseForOther() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/api/auth" ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isMcpEndpoint( request ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/api/pages", "/api/auth/login", "/api/search", "/api/history/Main", "/api/backlinks/Main" } )
    void testIsRestApiEndpointReturnsTrue( final String servletPath ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( servletPath ).when( request ).getServletPath();
        assertTrue( CsrfProtectionFilter.isRestApiEndpoint( request ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/wikantik-admin-mcp", "/wiki/Main", "/login", "/edit/Main" } )
    void testIsRestApiEndpointReturnsFalseForOther( final String servletPath ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( servletPath ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isRestApiEndpoint( request ) );
    }

    @Test
    void testIsRestApiEndpointReturnsFalseForNull() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isRestApiEndpoint( request ) );
    }

    /**
     * Admin endpoints (under /admin/) are exempt from CSRF token checks because they
     * use JSON Content-Type which provides natural CSRF protection via CORS preflight.
     */
    @ParameterizedTest
    @ValueSource( strings = { "/admin/groups", "/admin/policy", "/admin/users", "/admin/content" } )
    void testIsRestApiEndpointReturnsTrueForAdminPaths( final String servletPath ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( servletPath ).when( request ).getServletPath();
        assertTrue( CsrfProtectionFilter.isRestApiEndpoint( request ),
                "Admin path '" + servletPath + "' should be recognized as a REST API endpoint" );
    }

    // D3: Bearer-token requests are CSRF-exempt — Authorization headers cannot be forged
    // by browsers cross-origin, so the token itself is the proof of intent. Without this
    // exemption, /tools/* POSTs from API-key clients hit the synchronizer-token branch
    // and get 302-redirected to /error/Forbidden.html.
    @Test
    void testHasBearerAuthRecognizesBearerToken() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "Bearer abc123" ).when( request ).getHeader( "Authorization" );
        assertTrue( CsrfProtectionFilter.hasBearerAuth( request ) );
    }

    @Test
    void testHasBearerAuthRecognizesLowercaseBearer() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "bearer abc123" ).when( request ).getHeader( "Authorization" );
        assertTrue( CsrfProtectionFilter.hasBearerAuth( request ) );
    }

    @Test
    void testHasBearerAuthIgnoresBasicAuth() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "Basic Zm9vOmJhcg==" ).when( request ).getHeader( "Authorization" );
        assertFalse( CsrfProtectionFilter.hasBearerAuth( request ) );
    }

    @Test
    void testHasBearerAuthFalseWhenAbsent() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );
        assertFalse( CsrfProtectionFilter.hasBearerAuth( request ) );
    }

    @Test
    void testIsSsoCallbackEndpointReturnsTrueForCallbackPath() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/sso/callback" ).when( request ).getServletPath();
        assertTrue( CsrfProtectionFilter.isSsoCallbackEndpoint( request ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/sso/login", "/api/auth/login", "/wiki/Main", "/admin/users" } )
    void testIsSsoCallbackEndpointReturnsFalseForOther( final String servletPath ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( servletPath ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isSsoCallbackEndpoint( request ) );
    }

    /**
     * A POST to /sso/callback from an IdP (SAML HTTP-POST binding) must pass through
     * the CSRF filter without a token — security is provided by the signed SAML assertion.
     */
    @Test
    void testSsoCallbackPostPassesThroughWithoutCsrfToken() throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/sso/callback" ).when( request ).getServletPath();
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );

        final jakarta.servlet.http.HttpServletResponse response = Mockito.mock( jakarta.servlet.http.HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );

        new CsrfProtectionFilter().doFilter( request, response, chain );

        Mockito.verify( chain ).doFilter( request, response );
        Mockito.verify( response, Mockito.never() ).sendRedirect( Mockito.anyString() );
    }

    /**
     * D3 end-to-end: a POST to /tools/search_wiki carrying a Bearer token must pass through
     * the filter without a CSRF token and without being redirected.
     */
    @Test
    void testBearerAuthPostToolsEndpointPassesThrough() throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/tools/search_wiki" ).when( request ).getServletPath();
        Mockito.doReturn( "Bearer abc123" ).when( request ).getHeader( "Authorization" );

        final jakarta.servlet.http.HttpServletResponse response = Mockito.mock( jakarta.servlet.http.HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );

        new CsrfProtectionFilter().doFilter( request, response, chain );

        Mockito.verify( chain ).doFilter( request, response );
        Mockito.verify( response, Mockito.never() ).sendRedirect( Mockito.anyString() );
    }

    /**
     * /tools/* is a key- or CIDR-gated machine API with no state-changing tool (page fetch and search only),
     * like the MCP endpoints: the CSRF filter leaves it to ToolsAccessFilter, which now runs after the
     * web.xml/fragment filters (stage D, D3.6) and must still answer an anonymous POST with its own 403.
     */
    @ParameterizedTest
    @ValueSource( strings = { "/tools", "/tools/search_wiki" } )
    void anonymousPostToToolsIsLeftToTheToolsAccessFilter( final String servletPath ) throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( servletPath ).when( request ).getServletPath();

        final jakarta.servlet.http.HttpServletResponse response = Mockito.mock( jakarta.servlet.http.HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );

        new CsrfProtectionFilter().doFilter( request, response, chain );

        Mockito.verify( chain ).doFilter( request, response );
        Mockito.verify( response, Mockito.never() ).sendRedirect( Mockito.anyString() );
    }

    @Test
    void toolsLookalikePathIsNotExempt() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/toolsx" ).when( request ).getServletPath();
        assertFalse( CsrfProtectionFilter.isToolsEndpoint( request ) );
    }

    /**
     * /api/ POSTs (incl. the fence-render preview) are protected by Origin validation rather than the
     * synchronizer token: a cross-origin browser POST is refused, a same-origin one passes.
     */
    @Test
    void csrfTokenRequired() throws Exception {
        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( Mockito.nullable( ServletContext.class ), Mockito.any() );
        try( final MockedStatic< Wiki > wiki = Mockito.mockStatic( Wiki.class, Mockito.CALLS_REAL_METHODS ) ) {
            wiki.when( Wiki::engine ).thenReturn( engineSpi );

            final HttpServletRequest cross = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( "POST" ).when( cross ).getMethod();
            Mockito.doReturn( "/api/fences" ).when( cross ).getServletPath();
            Mockito.doReturn( "https://evil.example" ).when( cross ).getHeader( "Origin" );
            Mockito.doReturn( "wiki.example" ).when( cross ).getHeader( "Host" );
            Mockito.doReturn( "https" ).when( cross ).getScheme();
            final jakarta.servlet.http.HttpServletResponse crossResp = Mockito.mock( jakarta.servlet.http.HttpServletResponse.class );
            final jakarta.servlet.FilterChain crossChain = Mockito.mock( jakarta.servlet.FilterChain.class );
            final java.io.StringWriter crossBody = capture( crossResp );
            new CsrfProtectionFilter().doFilter( cross, crossResp, crossChain );
            assertJson403( crossResp, crossBody );
            Mockito.verify( crossChain, Mockito.never() ).doFilter( cross, crossResp );

            final HttpServletRequest same = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( "POST" ).when( same ).getMethod();
            Mockito.doReturn( "/api/fences" ).when( same ).getServletPath();
            Mockito.doReturn( "https://wiki.example" ).when( same ).getHeader( "Origin" );
            Mockito.doReturn( "wiki.example" ).when( same ).getHeader( "Host" );
            Mockito.doReturn( "https" ).when( same ).getScheme();
            final jakarta.servlet.http.HttpServletResponse sameResp = Mockito.mock( jakarta.servlet.http.HttpServletResponse.class );
            final jakarta.servlet.FilterChain sameChain = Mockito.mock( jakarta.servlet.FilterChain.class );
            new CsrfProtectionFilter().doFilter( same, sameResp, sameChain );
            Mockito.verify( sameChain ).doFilter( same, sameResp );
        }
    }

    private static HttpServletRequest analyticsPost( final String contentType ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/analytics" ).when( request ).getServletPath();
        Mockito.doReturn( "/api/send" ).when( request ).getPathInfo();
        Mockito.doReturn( contentType ).when( request ).getContentType();
        return request;
    }

    @Test
    void analyticsBeaconJsonPostPassesWithoutCsrfToken() throws Exception {
        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( Mockito.nullable( ServletContext.class ), Mockito.any() );
        try( final MockedStatic< Wiki > wiki = Mockito.mockStatic( Wiki.class, Mockito.CALLS_REAL_METHODS ) ) {
            wiki.when( Wiki::engine ).thenReturn( engineSpi );
            final HttpServletRequest request = analyticsPost( "application/json" );
            final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
            final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
            new CsrfProtectionFilter().doFilter( request, response, chain );
            Mockito.verify( chain ).doFilter( request, response );
        }
    }

    @Test
    void analyticsBeaconIsOnlyExemptForJsonOnTheSendPath() {
        assertTrue( CsrfProtectionFilter.isRestApiEndpoint( analyticsPost( "application/json; charset=UTF-8" ) ) );
        assertFalse( CsrfProtectionFilter.isRestApiEndpoint( analyticsPost( "application/x-www-form-urlencoded" ) ) );
        assertFalse( CsrfProtectionFilter.isRestApiEndpoint( analyticsPost( null ) ) );
        final HttpServletRequest other = analyticsPost( "application/json" );
        Mockito.doReturn( "/script.js" ).when( other ).getPathInfo();
        assertFalse( CsrfProtectionFilter.isRestApiEndpoint( other ) );
    }

    @Test
    void analyticsFormPostIsStillCsrfChecked() throws Exception {
        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final Session session = Mockito.mock( Session.class );
        Mockito.doReturn( "real-token" ).when( session ).antiCsrfToken();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( Mockito.nullable( ServletContext.class ), Mockito.any() );
        final SessionSPI sessionSpi = Mockito.mock( SessionSPI.class );
        Mockito.doReturn( session ).when( sessionSpi ).find( Mockito.any(), Mockito.any() );
        try( final MockedStatic< Wiki > wiki = Mockito.mockStatic( Wiki.class, Mockito.CALLS_REAL_METHODS ) ) {
            wiki.when( Wiki::engine ).thenReturn( engineSpi );
            wiki.when( Wiki::session ).thenReturn( sessionSpi );
            final HttpServletRequest request = analyticsPost( "application/x-www-form-urlencoded" );
            final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
            final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
            new CsrfProtectionFilter().doFilter( request, response, chain );
            Mockito.verify( response ).sendRedirect( "/error/Forbidden.html" );
            Mockito.verify( chain, Mockito.never() ).doFilter( request, response );
        }
    }

    @Test
    void initIsANoOpAndDoesNotThrow() {
        assertDoesNotThrow( () -> new CsrfProtectionFilter().init( null ) );
    }

    @Test
    void destroyIsANoOpAndDoesNotThrow() {
        assertDoesNotThrow( () -> new CsrfProtectionFilter().destroy() );
    }

    @Test
    void testIsOriginAllowedWhenSchemeIsNull() {
        // isSameOrigin's null-scheme guard: a Host header present but no scheme
        // (e.g. a non-standard request object) must not be treated as same-origin.
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "https://wiki.example.com" ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "wiki.example.com" ).when( request ).getHeader( "Host" );
        Mockito.doReturn( null ).when( request ).getScheme();
        assertFalse( CsrfProtectionFilter.isOriginAllowed( request, "" ) );
    }

    @Test
    void testIsStateChangingReturnsFalseForNullMethod() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getMethod();
        assertFalse( CsrfProtectionFilter.isStateChanging( request ) );
    }

    /**
     * A state-changing REST API request whose Origin fails the whitelist check must be
     * rejected with 403 before the filter chain runs (doFilter's REST-endpoint branch).
     */
    @Test
    void doFilterRejectsRestApiRequestWithDisallowedOrigin() throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/api/pages" ).when( request ).getServletPath();
        Mockito.doReturn( "/api/pages" ).when( request ).getRequestURI();
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( "https://evil.example.com" ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "https" ).when( request ).getScheme();
        Mockito.doReturn( "wiki.example.com" ).when( request ).getHeader( "Host" );
        final ServletContext servletContext = Mockito.mock( ServletContext.class );
        Mockito.doReturn( servletContext ).when( request ).getServletContext();

        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
        final java.io.StringWriter body = capture( response );

        final Engine engine = Mockito.mock( Engine.class );
        final Properties props = new Properties();
        props.setProperty( CsrfProtectionFilter.PROP_ALLOWED_ORIGINS, "https://wiki.example.com" );
        Mockito.doReturn( props ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( servletContext, null );

        try ( MockedStatic< Wiki > wikiMock = Mockito.mockStatic( Wiki.class ) ) {
            wikiMock.when( Wiki::engine ).thenReturn( engineSpi );

            new CsrfProtectionFilter().doFilter( request, response, chain );
        }

        assertJson403( response, body );
        Mockito.verify( chain, Mockito.never() ).doFilter( request, response );
    }

    /**
     * A state-changing REST API request with no Origin header (curl, server-to-server) reaches the chain: the Origin
     * check passes it, and no CSRF token is asked of a REST endpoint.
     */
    @Test
    void doFilterPassesAnOriginlessRestApiPostThrough() throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/api/pages" ).when( request ).getServletPath();
        Mockito.doReturn( "/api/pages" ).when( request ).getRequestURI();
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( null ).when( request ).getHeader( "Origin" );
        final ServletContext servletContext = Mockito.mock( ServletContext.class );
        Mockito.doReturn( servletContext ).when( request ).getServletContext();

        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );

        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( servletContext, null );

        try ( MockedStatic< Wiki > wikiMock = Mockito.mockStatic( Wiki.class ) ) {
            wikiMock.when( Wiki::engine ).thenReturn( engineSpi );

            new CsrfProtectionFilter().doFilter( request, response, chain );
        }

        Mockito.verify( chain ).doFilter( request, response );
        Mockito.verify( response, Mockito.never() ).setStatus( Mockito.anyInt() );
        Mockito.verify( response, Mockito.never() ).sendRedirect( Mockito.anyString() );
    }

    /**
     * A state-changing non-REST request without a valid CSRF token must be redirected
     * to the Forbidden page (doFilter's synchronizer-token branch).
     */
    @Test
    void doFilterRedirectsNonRestRequestWithInvalidCsrfToken() throws Exception {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "POST" ).when( request ).getMethod();
        Mockito.doReturn( "/edit/Main" ).when( request ).getServletPath();
        Mockito.doReturn( "/edit/Main" ).when( request ).getRequestURI();
        Mockito.doReturn( null ).when( request ).getHeader( "Authorization" );
        Mockito.doReturn( null ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( "wrong-token" ).when( request ).getParameter( CsrfProtectionFilter.ANTICSRF_PARAM );
        final ServletContext servletContext = Mockito.mock( ServletContext.class );
        Mockito.doReturn( servletContext ).when( request ).getServletContext();

        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );

        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( servletContext, null );

        final Session session = Mockito.mock( Session.class );
        Mockito.doReturn( "real-token" ).when( session ).antiCsrfToken();
        final SessionSPI sessionSpi = Mockito.mock( SessionSPI.class );
        Mockito.doReturn( session ).when( sessionSpi ).find( engine, request );

        try ( MockedStatic< Wiki > wikiMock = Mockito.mockStatic( Wiki.class ) ) {
            wikiMock.when( Wiki::engine ).thenReturn( engineSpi );
            wikiMock.when( Wiki::session ).thenReturn( sessionSpi );

            new CsrfProtectionFilter().doFilter( request, response, chain );
        }

        Mockito.verify( response ).sendRedirect( "/error/Forbidden.html" );
        Mockito.verify( chain, Mockito.never() ).doFilter( request, response );
    }

    // ---- mutation-driven additions: pin allow/deny decisions at their boundaries ----

    private static HttpServletRequest originRequest( final String origin, final String scheme, final String host ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( origin ).when( request ).getHeader( "Origin" );
        Mockito.doReturn( scheme ).when( request ).getScheme();
        Mockito.doReturn( host ).when( request ).getHeader( "Host" );
        return request;
    }

    @Test
    void emptyOriginHeaderIsTreatedLikeNoOriginHeader() {
        assertTrue( CsrfProtectionFilter.isOriginAllowed( originRequest( "", "https", "wiki.example" ), "" ) );
    }

    @Test
    void absentOriginIsAllowedEvenWithANullWhitelist() {
        assertTrue( CsrfProtectionFilter.isOriginAllowed( originRequest( null, "https", "wiki.example" ), null ) );
    }

    @Test
    void crossOriginWithANullWhitelistIsRefused() {
        assertFalse( CsrfProtectionFilter.isOriginAllowed(
                originRequest( "https://evil.example", "https", "wiki.example" ), null ) );
    }

    @Test
    void whitelistEntriesAreTrimmedAndMatchedCaseInsensitively() {
        final HttpServletRequest request = originRequest( "https://Partner.Example", "https", "wiki.example" );
        assertTrue( CsrfProtectionFilter.isOriginAllowed( request, "https://a.example , https://partner.example" ) );
    }

    @Test
    void whitelistMatchIsExactNotAPrefixOrSuffix() {
        assertFalse( CsrfProtectionFilter.isOriginAllowed(
                originRequest( "https://partner.example.evil.com", "https", "wiki.example" ), "https://partner.example" ) );
        assertFalse( CsrfProtectionFilter.isOriginAllowed(
                originRequest( "https://partner.example", "https", "wiki.example" ), "https://partner.example.evil.com" ) );
    }

    @Test
    void sameOriginNeverMatchesWhenTheHostHeaderIsMissing() {
        // Without the guard the expected origin would be "https://null", which an attacker could send.
        assertFalse( CsrfProtectionFilter.isSameOrigin( originRequest( "https://null", "https", null ), "https://null" ) );
    }

    @Test
    void sameOriginNeverMatchesWhenTheHostHeaderIsEmpty() {
        assertFalse( CsrfProtectionFilter.isSameOrigin( originRequest( "https://", "https", "" ), "https://" ) );
    }

    @Test
    void sameOriginNeverMatchesWhenTheSchemeIsMissing() {
        assertFalse( CsrfProtectionFilter.isSameOrigin( originRequest( "null://wiki.example", null, "wiki.example" ),
                "null://wiki.example" ) );
    }

    @Test
    void sameOriginRequiresTheSchemeToMatchToo() {
        assertFalse( CsrfProtectionFilter.isSameOrigin( originRequest( "http://wiki.example", "https", "wiki.example" ),
                "http://wiki.example" ) );
        assertTrue( CsrfProtectionFilter.isSameOrigin( originRequest( "HTTPS://WIKI.example", "https", "wiki.example" ),
                "HTTPS://WIKI.example" ) );
    }

    @Test
    void aRequestWithoutAMethodIsNotStateChanging() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( null ).when( request ).getMethod();
        assertFalse( CsrfProtectionFilter.isStateChanging( request ) );
    }

    @Test
    void describePathPrefersTheRequestUriAndFallsBackToTheServletPath() {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.doReturn( "/wiki/api/x" ).when( request ).getRequestURI();
        Mockito.doReturn( "/api" ).when( request ).getServletPath();
        assertEquals( "/wiki/api/x", CsrfProtectionFilter.describePath( request ) );
        Mockito.doReturn( null ).when( request ).getRequestURI();
        assertEquals( "/api", CsrfProtectionFilter.describePath( request ) );
    }

    @Test
    void adminPrefixMatchRequiresTheTrailingSlash() {
        for( final String path : new String[] { "/admin", "/administrator", "/api", "/apix", "/sparql/x", "/sparq" } ) {
            final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( path ).when( request ).getServletPath();
            assertFalse( CsrfProtectionFilter.isRestApiEndpoint( request ), path + " must stay on the token path" );
        }
    }

    @Test
    void mcpEndpointMatchIsExactNotAPrefix() {
        for( final String path : new String[] { "/knowledge-mcp/x", "/wikantik-admin-mcp/", "/work" } ) {
            final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( path ).when( request ).getServletPath();
            assertFalse( CsrfProtectionFilter.isMcpEndpoint( request ), path );
        }
    }

    @Test
    void bearerPrefixMustIncludeTheSpaceAndBeAtTheStart() {
        for( final String header : new String[] { "Bearer", "Bearerx abc", " Bearer abc", "Token Bearer abc", "" } ) {
            final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( header ).when( request ).getHeader( "Authorization" );
            assertFalse( CsrfProtectionFilter.hasBearerAuth( request ), "'" + header + "'" );
        }
    }

    @Test
    void ssoCallbackExemptionIsExactPathOnly() {
        for( final String path : new String[] { "/sso/callback/x", "/sso/callbac", "/SSO/callback" } ) {
            final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( path ).when( request ).getServletPath();
            assertFalse( CsrfProtectionFilter.isSsoCallbackEndpoint( request ), path );
        }
    }

    private static void runFilterOnForm( final String method, final String token, final String sessionToken,
                                         final HttpServletResponse response, final jakarta.servlet.FilterChain chain )
            throws Exception {
        final Engine engine = Mockito.mock( Engine.class );
        Mockito.doReturn( new Properties() ).when( engine ).getWikiProperties();
        final Session session = Mockito.mock( Session.class );
        Mockito.doReturn( sessionToken ).when( session ).antiCsrfToken();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( Mockito.nullable( ServletContext.class ), Mockito.any() );
        final SessionSPI sessionSpi = Mockito.mock( SessionSPI.class );
        Mockito.doReturn( session ).when( sessionSpi ).find( Mockito.any(), Mockito.any() );
        try( final MockedStatic< Wiki > wiki = Mockito.mockStatic( Wiki.class, Mockito.CALLS_REAL_METHODS ) ) {
            wiki.when( Wiki::engine ).thenReturn( engineSpi );
            wiki.when( Wiki::session ).thenReturn( sessionSpi );
            final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
            Mockito.doReturn( method ).when( request ).getMethod();
            Mockito.doReturn( "/Edit.jsp" ).when( request ).getServletPath();
            Mockito.doReturn( token ).when( request ).getParameter( CsrfProtectionFilter.ANTICSRF_PARAM );
            new CsrfProtectionFilter().doFilter( request, response, chain );
        }
    }

    @Test
    void formPostWithTheSessionTokenPassesTheFilter() throws Exception {
        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
        runFilterOnForm( "POST", "real-token", "real-token", response, chain );
        Mockito.verify( chain ).doFilter( Mockito.any(), Mockito.eq( response ) );
        Mockito.verify( response, Mockito.never() ).sendRedirect( Mockito.anyString() );
    }

    @Test
    void formPostWithAWrongOrMissingTokenIsRedirectedToForbidden() throws Exception {
        for( final String bad : new String[] { "other-token", "REAL-TOKEN", null, "" } ) {
            final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
            final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
            runFilterOnForm( "DELETE", bad, "real-token", response, chain );
            Mockito.verify( response ).sendRedirect( "/error/Forbidden.html" );
            Mockito.verify( chain, Mockito.never() ).doFilter( Mockito.any(), Mockito.any() );
        }
    }

    @Test
    void formGetNeedsNoToken() throws Exception {
        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
        runFilterOnForm( "GET", null, "real-token", response, chain );
        Mockito.verify( chain ).doFilter( Mockito.any(), Mockito.eq( response ) );
    }

    @Test
    void restPostIsAllowedFromAWhitelistedOriginAndRefusedFromOthers() throws Exception {
        final Engine engine = Mockito.mock( Engine.class );
        final Properties props = new Properties();
        props.setProperty( CsrfProtectionFilter.PROP_ALLOWED_ORIGINS, "https://partner.example" );
        Mockito.doReturn( props ).when( engine ).getWikiProperties();
        final EngineSPI engineSpi = Mockito.mock( EngineSPI.class );
        Mockito.doReturn( engine ).when( engineSpi ).find( Mockito.nullable( ServletContext.class ), Mockito.any() );
        try( final MockedStatic< Wiki > wiki = Mockito.mockStatic( Wiki.class, Mockito.CALLS_REAL_METHODS ) ) {
            wiki.when( Wiki::engine ).thenReturn( engineSpi );
            for( final String origin : new String[] { "https://partner.example", "https://evil.example" } ) {
                final boolean allowed = origin.contains( "partner" );
                final HttpServletRequest request = originRequest( origin, "https", "wiki.example" );
                Mockito.doReturn( "PUT" ).when( request ).getMethod();
                Mockito.doReturn( "/admin/users" ).when( request ).getServletPath();
                final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
                final jakarta.servlet.FilterChain chain = Mockito.mock( jakarta.servlet.FilterChain.class );
                final java.io.StringWriter body = capture( response );
                new CsrfProtectionFilter().doFilter( request, response, chain );
                if( allowed ) {
                    Mockito.verify( chain ).doFilter( request, response );
                } else {
                    assertJson403( response, body );
                    Mockito.verify( chain, Mockito.never() ).doFilter( Mockito.any(), Mockito.any() );
                }
            }
        }
    }

    /** Stubs the response writer and returns what is written to it. */
    private static java.io.StringWriter capture( final HttpServletResponse response ) throws java.io.IOException {
        final java.io.StringWriter body = new java.io.StringWriter();
        Mockito.doReturn( new java.io.PrintWriter( body ) ).when( response ).getWriter();
        return body;
    }

    private static void assertJson403( final HttpServletResponse response, final java.io.StringWriter body )
            throws java.io.IOException {
        Mockito.verify( response ).setStatus( 403 );
        Mockito.verify( response ).setContentType( "application/json" );
        Mockito.verify( response, Mockito.never() ).sendError( Mockito.anyInt(), Mockito.anyString() );
        org.junit.jupiter.api.Assertions.assertTrue( body.toString().contains( "\"status\":403" ), body.toString() );
        org.junit.jupiter.api.Assertions.assertFalse( body.toString().contains( "Licensed" ), body.toString() );
    }
}
