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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code wikantik.ui.designSystem} is written into every page shell, so the first paint already has the right look. */
class SpaRoutingFilterDesignSystemTest {

    /** The parts of the built shell the switch works on; the frontend's scripts/check-dist.js holds the build to them. */
    private static final String SHELL = "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<title>Wikantik</title>\n"
            + "<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\" />\n"
            + "<link rel=\"stylesheet\" href=\"/assets/design-system-a1.css\" data-design-sheet disabled>\n"
            + "</head><body><div id=\"root\"></div>\n</body></html>";

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    private SpaRoutingFilter filter( final String value ) throws Exception {
        final Properties props = TestEngine.getTestProperties();
        if ( value != null ) {
            props.setProperty( "wikantik.ui.designSystem", value );
        }
        engine = TestEngine.build( props );
        // Text of a page that looks like the shell's own marks must come through as it is.
        engine.saveText( "DesignPage", "A link data-design-sheet disabled is not loaded." );
        final SpaRoutingFilter filter = new SpaRoutingFilter();
        filter.init( null );
        filter.setEngineForTest( engine );
        return filter;
    }

    private record Result( String body, String etag ) { }

    private static Result get( final SpaRoutingFilter filter, final String context, final String uri,
                               final String ifNoneMatch ) throws Exception {
        final ServletContext servletContext = mock( ServletContext.class );
        when( servletContext.getResourceAsStream( "/index.html" ) )
                .thenAnswer( inv -> new ByteArrayInputStream( SHELL.getBytes( StandardCharsets.UTF_8 ) ) );
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getContextPath() ).thenReturn( context );
        when( request.getRequestURI() ).thenReturn( context + uri );
        when( request.getHeader( "Accept" ) ).thenReturn( "text/html" );
        when( request.getHeader( "If-None-Match" ) ).thenReturn( ifNoneMatch );
        when( request.getServletContext() ).thenReturn( servletContext );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        when( response.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public void write( final int b ) { buffer.write( b ); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final WriteListener l ) { }
        } );
        filter.doFilter( request, response, mock( FilterChain.class ) );
        final ArgumentCaptor< String > etag = ArgumentCaptor.forClass( String.class );
        if ( uri.startsWith( "/wiki/" ) ) {
            verify( response ).setHeader( eq( "ETag" ), etag.capture() );
        }
        return new Result( buffer.toString( StandardCharsets.UTF_8 ), etag.getAllValues().isEmpty() ? null : etag.getValue() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "/", "/wiki/DesignPage", "/search", "/login", "/edit/Main", "/admin/users" } )
    void onEveryShellIsMarkedLoadsTheSheetAndHasTheSystemsIcon( final String uri ) throws Exception {
        final String html = get( filter( "true" ), "", uri, null ).body;
        assertTrue( html.contains( "<html data-design-system lang=\"en\">" ), html );
        assertTrue( html.contains( "href=\"/assets/design-system-a1.css\" data-design-sheet>" ), html );
        assertTrue( html.contains( "type=\"image/svg+xml\" href=\"/favicon-design.svg\"" ), html );
    }

    @ParameterizedTest
    @ValueSource( strings = { "", "false" } )
    void offTheShellIsSentAsItWasBuilt( final String value ) throws Exception {
        final String html = get( filter( value.isEmpty() ? null : value ), "", "/wiki/DesignPage", null ).body;
        assertFalse( html.contains( "data-design-system" ), html );
        assertTrue( html.contains( "data-design-sheet disabled>" ), html );
        assertTrue( html.contains( "type=\"image/svg+xml\" href=\"/favicon.svg\"" ), html );
    }

    @Test
    void underAContextPathSheetAndIconAreFoundThere() throws Exception {
        final String html = get( filter( "true" ), "/w", "/search", null ).body;
        assertTrue( html.contains( "href=\"/w/assets/design-system-a1.css\" data-design-sheet>" ), html );
        assertTrue( html.contains( "href=\"/w/favicon-design.svg\"" ), html );
    }

    @Test
    void theTextOfAPageIsNotChanged() throws Exception {
        final String html = get( filter( "true" ), "", "/wiki/DesignPage", null ).body;
        assertTrue( html.contains( "A link data-design-sheet disabled is not loaded." ), html );
    }

    /** Title, description, structured data and the page's text: what search engines and feeds read is the same. */
    @Test
    void theSwitchChangesItsThreePlacesAndNothingElse() throws Exception {
        final String off = get( filter( "false" ), "", "/wiki/DesignPage", null ).body;
        engine.stop();
        final String on = get( filter( "true" ), "", "/wiki/DesignPage", null ).body;
        assertTrue( off.contains( "application/ld+json" ), off );
        final String undone = on.replace( "<html data-design-system lang", "<html lang" )
                .replace( ".css\" data-design-sheet>", ".css\" data-design-sheet disabled>" )
                .replace( "href=\"/favicon-design.svg\"", "href=\"/favicon.svg\"" );
        assertEquals( withoutTimes( off ), withoutTimes( undone ) );
    }

    /** The page is saved anew for each engine, so its times differ by the seconds between the two. */
    private static String withoutTimes( final String html ) {
        return html.replaceAll( "\\d{4}-\\d{2}-\\d{2}T[\\d:.]+(?:Z|[+-]\\d{2}:?\\d{2})", "TIME" );
    }

    @Test
    void aCopyFromBeforeTheSwitchIsNotConfirmed() throws Exception {
        final Result off = get( filter( "false" ), "", "/wiki/DesignPage", null );
        engine.stop();
        final SpaRoutingFilter filter = filter( "true" );
        final Result on = get( filter, "", "/wiki/DesignPage", off.etag );
        assertNotEquals( off.etag.replaceAll( "-\\d+-\\d+-", "" ), on.etag.replaceAll( "-\\d+-\\d+-", "" ) );
        assertFalse( on.body.isEmpty() );
        assertEquals( "", get( filter, "", "/wiki/DesignPage", on.etag ).body );
    }
}
