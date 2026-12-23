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
package com.wikantik.war;

import org.junit.jupiter.api.Test;


import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression guard: the {@code CSPFilter} and {@code ClickJackFilter} security-header filters
 * exist and are unit-tested, but for a long time they were never registered with the container —
 * so no {@code Content-Security-Policy} or {@code X-Frame-Options} header was ever emitted. This
 * test fails if either filter is dropped from the surface inventory or unmapped from {@code /*}, and if
 * the CSP loses a load-bearing directive. The wire-level counterpart (headers actually present on
 * a live response) is {@code SecurityHeadersIT}.
 */
class SecurityHeaderRegistrationTest {

    private static ContainerSurface surface() throws Exception {
        return ContainerSurface.read( ContainerSurface.INVENTORY );
    }

    /** The class declared for the named filter, or {@code null}. */
    private static String filterClass( final ContainerSurface surface, final String filterName ) {
        final ContainerSurface.Filter f = surface.filter( filterName );
        return f == null ? null : f.className();
    }

    /** Position of the named filter's mapping in chain order, or -1. */
    private static int firstMappingIndex( final ContainerSurface surface, final String filterName ) {
        final List< String > mapped = surface.filters().stream().filter( f -> !f.patterns().isEmpty() )
                .map( ContainerSurface.Filter::name ).toList();
        return mapped.indexOf( filterName );
    }

    /** All {@code url-pattern}s the named filter is mapped to. */
    private static Set< String > mappingsFor( final ContainerSurface surface, final String filterName ) {
        final ContainerSurface.Filter f = surface.filter( filterName );
        return f == null ? Set.of() : new HashSet<>( f.patterns() );
    }

    private static String initParam( final ContainerSurface surface, final String filterName, final String paramName ) {
        final ContainerSurface.Filter f = surface.filter( filterName );
        return f == null ? null : f.initParams().get( paramName );
    }

    @Test
    void cspFilter_isRegisteredAndMappedToEverything() throws Exception {
        final ContainerSurface surface = surface();
        assertEquals( "com.wikantik.http.filter.CSPFilter", filterClass( surface, "CSPFilter" ),
                "CSPFilter must be registered" );
        assertTrue( mappingsFor( surface, "CSPFilter" ).contains( "/*" ),
                "CSPFilter must be mapped to /* so every response carries a Content-Security-Policy header" );
    }

    @Test
    void clickJackFilter_isRegisteredAndMappedToEverything() throws Exception {
        final ContainerSurface surface = surface();
        assertEquals( "com.wikantik.http.filter.ClickJackFilter", filterClass( surface, "ClickJackFilter" ),
                "ClickJackFilter must be registered" );
        assertTrue( mappingsFor( surface, "ClickJackFilter" ).contains( "/*" ),
                "ClickJackFilter must be mapped to /* so every response carries an X-Frame-Options header" );
    }

    @Test
    void csp_policy_hasTheLoadBearingDirectives() throws Exception {
        final String csp = initParam( surface(), "CSPFilter", "CSPValue" );
        assertNotNull( csp, "CSPFilter must declare a CSPValue init-param (the production policy)" );
        // Directives whose absence would defeat the point of shipping the header at all.
        assertTrue( csp.contains( "default-src 'self'" ),
                "CSP must restrict default-src to 'self'; was: " + csp );
        assertTrue( csp.contains( "frame-ancestors 'none'" ),
                "CSP must set frame-ancestors 'none' (clickjacking defense); was: " + csp );
        assertTrue( csp.contains( "object-src 'none'" ),
                "CSP must set object-src 'none'; was: " + csp );
        assertTrue( csp.contains( "base-uri 'self'" ),
                "CSP must set base-uri 'self'; was: " + csp );
    }

    /**
     * KaTeX ships several of its math faces as {@code data:font/woff2} URIs embedded directly in
     * its stylesheet (KaTeX_Size3, the large-delimiter face, among them), so a font-src without
     * {@code data:} silently blocks them and every page with display math renders its big
     * delimiters and operators in a fallback face. Caught in production by a headless-browser probe
     * reporting a real CSP violation: blockedURI "data", violatedDirective "font-src".
     */
    @Test
    void csp_fontSrc_allowsTheDataUriFontsKatexShipsInline() throws Exception {
        final String csp = initParam( surface(), "CSPFilter", "CSPValue" );
        assertNotNull( csp, "CSPFilter must declare a CSPValue init-param (the production policy)" );
        final int fontSrc = csp.indexOf( "font-src" );
        assertTrue( fontSrc >= 0, "CSP must declare font-src; was: " + csp );
        final int end = csp.indexOf( ';', fontSrc );
        final String directive = end < 0 ? csp.substring( fontSrc ) : csp.substring( fontSrc, end );
        assertTrue( directive.contains( "data:" ),
                "font-src must allow data: or KaTeX's inline woff2 faces are blocked; was: " + directive );
    }

    @Test
    void coepFilter_isNotMapped() throws Exception {
        final ContainerSurface surface = surface();
        assertTrue( mappingsFor( surface, "COEPFilter" ).isEmpty(),
                "COEPFilter must not be mapped: Cross-Origin-Embedder-Policy: require-corp would block "
                + "the embedded YouTube player (nothing in Wikantik needs cross-origin isolation)" );
    }

    @Test
    void csp_allowsTheYouTubeNoCookiePlayerFrame() throws Exception {
        final String csp = initParam( surface(), "CSPFilter", "CSPValue" );
        assertNotNull( csp, "CSPFilter must declare a CSPValue init-param (the production policy)" );
        assertTrue( csp.contains( "frame-src https://www.youtube-nocookie.com" ),
                "CSP must allow frame-src https://www.youtube-nocookie.com for the YouTube plugin; was: " + csp );
    }

    @Test
    void securityHeaderFilters_runBeforeChainShortCircuitingContentFilters() throws Exception {
        final ContainerSurface surface = surface();
        // SpaRoutingFilter and WikiPageFormatFilter serve /wiki/* (and the SPA shell) by WRITING the
        // response body and returning WITHOUT calling chain.doFilter. Any /* security-header filter
        // mapped AFTER them in the chain therefore never runs on a server-rendered HTML page — the
        // exact bug behind "no security headers on rendered pages". These header filters must be
        // ordered earlier in the chain than the content-serving filters.
        final int spa = firstMappingIndex( surface, "SpaRoutingFilter" );
        final int fmt = firstMappingIndex( surface, "WikiPageFormatFilter" );
        assertTrue( spa >= 0, "SpaRoutingFilter must be mapped" );
        assertTrue( fmt >= 0, "WikiPageFormatFilter must be mapped" );
        final int earliestContent = Math.min( spa, fmt );

        for ( final String headerFilter : new String[] {
                "CSPFilter", "ClickJackFilter", "STSFilter", "ContentTypeOptionsFilter",
                "ReferrerPolicyFilter", "CORPFilter", "CrossDomainFilter" } ) {
            final int idx = firstMappingIndex( surface, headerFilter );
            assertTrue( idx >= 0, headerFilter + " must be mapped" );
            assertTrue( idx < earliestContent,
                    headerFilter + " (filter-mapping #" + idx + ") must be ordered BEFORE the "
                    + "chain-short-circuiting content filters SpaRoutingFilter/WikiPageFormatFilter "
                    + "(filter-mapping #" + earliestContent + ") so its header reaches "
                    + "server-rendered HTML pages" );
        }
    }
}
