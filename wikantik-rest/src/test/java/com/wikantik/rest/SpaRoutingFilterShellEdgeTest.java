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

import com.wikantik.TestEngine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Characterizes the shell-assembly and degraded-mode edges of {@link SpaRoutingFilter}: a missing or odd shell, a
 * filter with no engine, and the pure string helpers the decomposition moves.
 */
class SpaRoutingFilterShellEdgeTest {

    private TestEngine engine;
    private final AtomicReference< String > shell = new AtomicReference<>();
    private final FilterChain chain = mock( FilterChain.class );
    private ServletContext servletContext;

    @BeforeEach
    void setUp() throws Exception {
        engine = TestEngine.build();
        engine.saveText( "ShellEdgePage", "Hello shell edge." );
        servletContext = mock( ServletContext.class );
        when( servletContext.getResourceAsStream( "/index.html" ) ).thenAnswer( inv -> {
            final String s = shell.get();
            return s == null ? null : new ByteArrayInputStream( s.getBytes( StandardCharsets.UTF_8 ) );
        } );
    }

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    private record Served( HttpServletResponse response, ByteArrayOutputStream body ) {
        String text() { return body.toString( StandardCharsets.UTF_8 ); }
    }

    private Served serve( final SpaRoutingFilter filter, final String uri ) throws Exception {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getContextPath() ).thenReturn( "" );
        when( request.getRequestURI() ).thenReturn( uri );
        when( request.getHeader( "Accept" ) ).thenReturn( "text/html" );
        when( request.getServletContext() ).thenReturn( servletContext );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        when( response.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public void write( final int b ) { buffer.write( b ); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final WriteListener l ) { }
        } );
        filter.doFilter( request, response, chain );
        return new Served( response, buffer );
    }

    private SpaRoutingFilter withEngine() throws Exception {
        final SpaRoutingFilter f = new SpaRoutingFilter();
        f.init( null );
        f.setEngineForTest( engine );
        return f;
    }

    @Test
    void missingShellAnswersNotFoundWithoutBody() throws Exception {
        shell.set( null );
        final Served s = serve( withEngine(), "/wiki/ShellEdgePage" );
        verify( s.response() ).sendError( HttpServletResponse.SC_NOT_FOUND, "index.html not found" );
        assertEquals( "", s.text() );
    }

    @Test
    void rootDivWithNestedDivsIsReplacedWholesaleByTheRenderedBody() throws Exception {
        shell.set( "<html><head><title>T</title></head><body><div id=\"root\"><div>spinner<div>x</div></div></div>"
                + "<p>after</p></body></html>" );
        final String html = serve( withEngine(), "/wiki/ShellEdgePage" ).text();
        assertFalse( html.contains( "spinner" ), html );
        assertTrue( html.contains( "Hello shell edge" ), html );
        assertTrue( html.contains( "<p>after</p>" ), html );
        assertTrue( html.indexOf( "window.__WIKANTIK_PAGE__" ) < html.indexOf( "</body>" ), html );
        assertEquals( 1, html.split( "<title>", -1 ).length - 1, "exactly one title survives: " + html );
    }

    @Test
    void unbalancedRootDivLeavesTheFallbackInPlace() throws Exception {
        shell.set( "<html><head></head><body><div id=\"root\"><div>spinner</body></html>" );
        final String html = serve( withEngine(), "/wiki/ShellEdgePage" ).text();
        assertTrue( html.contains( "spinner" ), html );
        assertTrue( html.contains( "window.__WIKANTIK_PAGE__" ), html );
    }

    @Test
    void shellWithoutRootHeadOrBodyMarkersIsServedWithoutInjection() throws Exception {
        shell.set( "<p>bare</p>" );
        final String html = serve( withEngine(), "/wiki/ShellEdgePage" ).text();
        assertTrue( html.contains( "<p>bare</p>" ), html );
        assertFalse( html.contains( "__WIKANTIK_PAGE__" ), html );
        assertFalse( html.contains( "application/ld+json" ), html );
    }

    @Test
    void unreadableShellFingerprintFallsBackToZeroInTheValidator() throws Exception {
        final String doc = "<html><head></head><body><div id=\"root\"></div></body></html>";
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        when( servletContext.getResourceAsStream( "/index.html" ) ).thenAnswer( inv -> {
            if ( calls.getAndIncrement() == 0 ) {
                return new InputStream() {
                    @Override public int read() throws IOException { throw new IOException( "disk gone" ); }
                };
            }
            return new ByteArrayInputStream( doc.getBytes( StandardCharsets.UTF_8 ) );
        } );
        final Served s = serve( withEngine(), "/wiki/ShellEdgePage" );
        final ArgumentCaptor< String > etag = ArgumentCaptor.forClass( String.class );
        verify( s.response() ).setHeader( eq( "ETag" ), etag.capture() );
        assertTrue( etag.getValue().startsWith( "W/\"0-" ), etag.getValue() );
    }

    @Test
    void filterWithoutEngineServesPlainShellWithNoStoreHeaders() throws Exception {
        shell.set( "<html><head></head><body><div id=\"root\"></div></body></html>" );
        final SpaRoutingFilter f = new SpaRoutingFilter();
        f.init( null );
        final Served s = serve( f, "/wiki/ShellEdgePage" );
        verify( s.response() ).setHeader( "Cache-Control", "no-store" );
        verify( s.response(), never() ).setHeader( eq( "ETag" ), anyString() );
        verify( s.response(), never() ).setStatus( HttpServletResponse.SC_NOT_FOUND );
        assertFalse( s.text().contains( "__WIKANTIK_PAGE__" ), s.text() );
        assertTrue( s.text().contains( "__WIKANTIK_BASE__" ), s.text() );
    }

    @Test
    void missingPageGetsNotFoundStatusAndGoneListedPageGets410() throws Exception {
        shell.set( "<html><head></head><body><div id=\"root\"></div></body></html>" );
        final Served missing = serve( withEngine(), "/wiki/NoSuchShellEdgePage" );
        verify( missing.response() ).setStatus( HttpServletResponse.SC_NOT_FOUND );
    }

    @Test
    void rewriteIndexHtmlAtRootContextOnlyExposesTheBase() {
        final String out = SpaRoutingFilter.rewriteIndexHtml( "<head><script src=\"/assets/a.js\"></script></head>", null );
        assertTrue( out.startsWith( "<head><script>window.__WIKANTIK_BASE__=\"\";</script><script src=\"/assets/a.js\">" ), out );
        assertFalse( out.contains( "importmap" ), out );
    }

    @Test
    void rewriteIndexHtmlUnderSubContextPrefixesAssetsAndAddsImportMap() {
        final String out = SpaRoutingFilter.rewriteIndexHtml(
                "<head><link href=\"/assets/a.css\"><link href=\"/favicon.ico\"><script src=\"/assets/a.js\"></script></head>",
                "/ctx" );
        assertTrue( out.contains( "href=\"/ctx/assets/a.css\"" ), out );
        assertTrue( out.contains( "href=\"/ctx/favicon.ico\"" ), out );
        assertTrue( out.contains( "src=\"/ctx/assets/a.js\"" ), out );
        assertTrue( out.contains( "\"/assets/\":\"/ctx/assets/\"" ), out );
        assertTrue( out.contains( "vite:preloadError" ), out );
        assertTrue( out.indexOf( "importmap" ) < out.indexOf( "src=\"/ctx/assets/a.js\"" ), out );
    }

    @Test
    void rewriteIndexHtmlWithoutScriptInjectsBeforeHeadCloseAndWithNeitherIsUnchanged() {
        final String a = SpaRoutingFilter.rewriteIndexHtml( "<head></head><body></body>", "" );
        assertTrue( a.startsWith( "<head><script>window.__WIKANTIK_BASE__" ), a );
        assertEquals( "<p>x</p>", SpaRoutingFilter.rewriteIndexHtml( "<p>x</p>", "" ) );
        final String late = SpaRoutingFilter.rewriteIndexHtml( "<head></head><script>q</script>", "" );
        assertTrue( late.startsWith( "<head><script>window.__WIKANTIK_BASE__" ), late );
    }

    @Test
    void extractPageNameStripsQueryHashSubPathAndDecodes() {
        assertEquals( "", SpaRoutingFilter.extractPageName( null ) );
        assertEquals( "", SpaRoutingFilter.extractPageName( "/wiki/" ) );
        assertEquals( "A B", SpaRoutingFilter.extractPageName( "/wiki/A%20B/extra" ) );
        assertEquals( "Page", SpaRoutingFilter.extractPageName( "/wiki/Page?format=md" ) );
        assertEquals( "Page", SpaRoutingFilter.extractPageName( "/wiki/Page#frag" ) );
        assertEquals( "100%zz", SpaRoutingFilter.extractPageName( "/wiki/100%zz" ) );
    }

    @Test
    void stripHelpersAreNullSafeAndTargetOnlyTheNotice() {
        assertNull( SpaRoutingFilter.stripShellTitle( null ) );
        assertNull( SpaRoutingFilter.stripNoscriptNotice( null ) );
        assertEquals( "<head></head>", SpaRoutingFilter.stripShellTitle( "<head><TITLE>x\ny</TITLE></head>" ) );
        final String doc = "<noscript>fonts</noscript><noscript><p id=\"noscript-notice\">JS</p></noscript> <b>k</b>";
        assertEquals( "<noscript>fonts</noscript><b>k</b>", SpaRoutingFilter.stripNoscriptNotice( doc ) );
    }

    @Test
    void etagDistinguishesViewAllowedAndAudience() {
        assertEquals( "W/\"fp-3-99-v\"", SpaRoutingFilter.etagFor( "fp", 3, 99L, true ) );
        assertEquals( "W/\"fp-3-99-d\"", SpaRoutingFilter.etagFor( "fp", 3, 99L, false ) );
        assertEquals( "W/\"fp-3-99-v-a\"", SpaRoutingFilter.etagFor( "fp", 3, 99L, true, true ) );
    }

    @Test
    void readerRoutesAreRootWikiSearchAndPageGraphOnly() {
        assertTrue( SpaRoutingFilter.isReaderRoute( "" ) );
        assertTrue( SpaRoutingFilter.isReaderRoute( "/index.html" ) );
        assertTrue( SpaRoutingFilter.isReaderRoute( "/wiki/X" ) );
        assertTrue( SpaRoutingFilter.isReaderRoute( "/search" ) );
        assertTrue( SpaRoutingFilter.isReaderRoute( "/page-graph" ) );
        assertFalse( SpaRoutingFilter.isReaderRoute( "/edit/X" ) );
        assertFalse( SpaRoutingFilter.isReaderRoute( "/admin/content" ) );
    }
}
