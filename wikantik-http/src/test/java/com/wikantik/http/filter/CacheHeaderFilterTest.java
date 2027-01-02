/*
 * Copyright 2025 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.wikantik.http.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import static org.mockito.Mockito.*;

/**
 * Tests for {@link CacheHeaderFilter} — ensures correct Cache-Control headers
 * for hashed assets, index.html, and passthrough for everything else.
 */
class CacheHeaderFilterTest {

    private CacheHeaderFilter filter;
    private HttpServletResponse response;
    private FilterChain chain;

    @BeforeEach
    void setUp() throws Exception {
        filter = new CacheHeaderFilter();
        filter.init( mock( FilterConfig.class ) );
        response = mock( HttpServletResponse.class );
        chain = mock( FilterChain.class );
    }

    @Test
    void testHashedJsAssetGetsImmutableCache() throws Exception {
        final HttpServletRequest request = mockRequest( "/assets/index-BCNdZRMf.js" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Cache-Control", "public, max-age=31536000, immutable" );
        verify( chain ).doFilter( eq( request ), any() );
    }

    /** Vite hashes are base64url, so they can hold '-' and '_'; these names are from a production build. */
    @ParameterizedTest
    @ValueSource( strings = {
        "/assets/index-BgKu-zJ-.js",
        "/assets/AdminPage-_meFKPGl.js",
        "/assets/AdminApiKeysPage-BT-hS9-N.js",
        "/assets/InsightsPanel-D0t_wQnV.js",
        "/assets/KaTeX_Caligraphic-Regular-Di6jR-x-.woff2",
        "/assets/KaTeX_Fraktur-Regular-CB_wures.ttf"
    } )
    void testHashWithDashOrUnderscoreGetsImmutableCache( final String path ) throws Exception {
        final HttpServletRequest request = mockRequest( path );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Cache-Control", "public, max-age=31536000, immutable" );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/assets/logo.svg", "/assets/site-theme.css", "/assets/index-ABCDEFG.js" } )
    void testUnhashedAssetNameIsNotCachedAsImmutable( final String path ) throws Exception {
        final HttpServletRequest request = mockRequest( path );

        filter.doFilter( request, response, chain );

        verify( response, never() ).setHeader( eq( "Cache-Control" ), anyString() );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void theSameFilesAreKnownUnderAContextPath() throws Exception {
        final HttpServletRequest asset = mockRequest( "/wiki/assets/dm-sans-latin-Bf69Tn_J.woff2" );
        when( asset.getContextPath() ).thenReturn( "/wiki" );
        filter.doFilter( asset, response, chain );
        verify( response ).setHeader( "Cache-Control", "public, max-age=31536000, immutable" );

        final HttpServletRequest shell = mockRequest( "/wiki/" );
        when( shell.getContextPath() ).thenReturn( "/wiki" );
        filter.doFilter( shell, response, chain );
        verify( response ).setHeader( "Cache-Control", "no-store" );
    }

    @Test
    void testHashedCssAssetGetsImmutableCache() throws Exception {
        final HttpServletRequest request = mockRequest( "/assets/index-CCel3tKT.css" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Cache-Control", "public, max-age=31536000, immutable" );
        verify( chain ).doFilter( eq( request ), any() );
    }

    @Test
    void testIndexHtmlGetsNoStore() throws Exception {
        final HttpServletRequest request = mockRequest( "/index.html" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Cache-Control", "no-store" );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void testIndexHtmlGetsPragmaNoCache() throws Exception {
        final HttpServletRequest request = mockRequest( "/index.html" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Pragma", "no-cache" );
    }

    @Test
    void testIndexHtmlGetsExpiresZero() throws Exception {
        final HttpServletRequest request = mockRequest( "/index.html" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Expires", "0" );
    }

    @Test
    void testIndexHtmlGetsVaryStar() throws Exception {
        final HttpServletRequest request = mockRequest( "/index.html" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Vary", "*" );
    }

    @Test
    void testRootPathGetsNoStore() throws Exception {
        // The context root serves the SPA shell (welcome-file) and must not be cached,
        // or the SSO callback's redirect to "/" can load a stale bundle.
        final HttpServletRequest request = mockRequest( "/" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Cache-Control", "no-store" );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void testEmptyContextRootGetsNoStore() throws Exception {
        final HttpServletRequest request = mockRequest( "" );

        filter.doFilter( request, response, chain );

        verify( response ).setHeader( "Cache-Control", "no-store" );
    }

    @Test
    void testNonHashedAssetDoesNotSetCacheHeader() throws Exception {
        final HttpServletRequest request = mockRequest( "/favicon.svg" );

        filter.doFilter( request, response, chain );

        verify( response, never() ).setHeader( eq( "Cache-Control" ), anyString() );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void testApiCallDoesNotSetCacheHeader() throws Exception {
        final HttpServletRequest request = mockRequest( "/api/pages/Main" );

        filter.doFilter( request, response, chain );

        verify( response, never() ).setHeader( eq( "Cache-Control" ), anyString() );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void testSpaRouteDoesNotSetCacheHeader() throws Exception {
        final HttpServletRequest request = mockRequest( "/wiki/Main" );

        filter.doFilter( request, response, chain );

        verify( response, never() ).setHeader( eq( "Cache-Control" ), anyString() );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void testShortHashNotMatchedAsImmutable() throws Exception {
        final HttpServletRequest request = mockRequest( "/assets/index-AB.js" );

        filter.doFilter( request, response, chain );

        verify( response, never() ).setHeader( eq( "Cache-Control" ), anyString() );
        verify( chain ).doFilter( request, response );
    }

    @Test
    void testMissingHashedAssetIsNotCached() throws Exception {
        // A cached 404 keeps a chunk missing after it exists again, so Reload could never recover.
        final HttpServletRequest request = mockRequest( "/assets/Dashboard-CXjxTuGR.js" );
        doAnswer( inv -> {
            ( ( HttpServletResponse ) inv.getArgument( 1 ) ).sendError( 404 );
            return null;
        } ).when( chain ).doFilter( any(), any() );

        filter.doFilter( request, response, chain );

        final InOrder order = inOrder( response );
        order.verify( response ).setHeader( "Cache-Control", "public, max-age=31536000, immutable" );
        order.verify( response ).setHeader( "Cache-Control", "no-store" );
        order.verify( response ).sendError( 404 );
    }

    @Test
    void testFailedHashedAssetWithMessageIsNotCached() throws Exception {
        final HttpServletRequest request = mockRequest( "/assets/Dashboard-CXjxTuGR.js" );
        doAnswer( inv -> {
            ( ( HttpServletResponse ) inv.getArgument( 1 ) ).sendError( 503, "busy" );
            return null;
        } ).when( chain ).doFilter( any(), any() );

        filter.doFilter( request, response, chain );

        final InOrder order = inOrder( response );
        order.verify( response ).setHeader( "Cache-Control", "no-store" );
        order.verify( response ).sendError( 503, "busy" );
    }

    @Test
    void testErrorStatusOnHashedAssetIsNotCachedButNotModifiedIs() throws Exception {
        final HttpServletRequest request = mockRequest( "/assets/Dashboard-CXjxTuGR.js" );
        doAnswer( inv -> {
            ( ( HttpServletResponse ) inv.getArgument( 1 ) ).setStatus( 404 );
            return null;
        } ).when( chain ).doFilter( any(), any() );
        filter.doFilter( request, response, chain );
        verify( response ).setHeader( "Cache-Control", "no-store" );
        verify( response ).setStatus( 404 );

        final HttpServletResponse notModified = mock( HttpServletResponse.class );
        doAnswer( inv -> {
            ( ( HttpServletResponse ) inv.getArgument( 1 ) ).setStatus( 304 );
            return null;
        } ).when( chain ).doFilter( any(), any() );
        filter.doFilter( request, notModified, chain );
        verify( notModified, never() ).setHeader( "Cache-Control", "no-store" );
        verify( notModified ).setStatus( 304 );
    }

    @Test
    void testHashedAssetThatThrowsIsNotCached() throws Exception {
        // The container turns the exception into a 500 on its own response, behind the wrapper's back.
        final HttpServletRequest request = mockRequest( "/assets/Dashboard-CXjxTuGR.js" );
        doThrow( new IllegalStateException( "boom" ) ).when( chain ).doFilter( any(), any() );

        org.junit.jupiter.api.Assertions.assertThrows( IllegalStateException.class,
                () -> filter.doFilter( request, response, chain ) );

        final InOrder order = inOrder( response );
        order.verify( response ).setHeader( "Cache-Control", "public, max-age=31536000, immutable" );
        order.verify( response ).setHeader( "Cache-Control", "no-store" );
    }

    private HttpServletRequest mockRequest( final String uri ) {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getRequestURI() ).thenReturn( uri );
        return request;
    }

    @Test
    void testDestroyIsANoOp() {
        org.junit.jupiter.api.Assertions.assertDoesNotThrow( filter::destroy );
    }
}
