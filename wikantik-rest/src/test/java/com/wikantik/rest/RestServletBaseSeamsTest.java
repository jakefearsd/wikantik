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

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSubsystems;
import com.wikantik.api.core.Engine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

/**
 * Characterizes the seams of {@link RestServletBase} that the decomposition moves: the CORS header policy, the
 * subsystem-bundle lookup with its legacy-engine fallback, and the permission helpers.
 */
class RestServletBaseSeamsTest {

    private static class Servlet extends RestServletBase {
        boolean crossOrigin = true;

        Servlet( final Engine engine ) {
            super( engine );
        }

        @Override protected boolean isCrossOriginAllowed() { return crossOrigin; }
        void cors( final HttpServletRequest rq, final HttpServletResponse rs ) { setCorsHeaders( rq, rs ); }
        WikiSubsystems subsystems() { return getSubsystems(); }
        boolean check( final HttpServletRequest rq, final HttpServletResponse rs, final String p, final String a )
                throws IOException { return checkPagePermission( rq, rs, p, a ); }
        boolean has( final HttpServletRequest rq, final String p, final String a ) {
            return hasPagePermission( rq, p, a );
        }
        Set< String > viewable( final HttpServletRequest rq, final List< String > n ) { return filterViewable( rq, n ); }
        String path( final HttpServletRequest rq ) { return extractPathParam( rq ); }
        String date( final Date d ) { return formatDate( d ); }
    }

    private static Engine engineWithOrigins( final String origins ) {
        final Engine eng = Mockito.mock( Engine.class );
        final Properties props = new Properties();
        props.setProperty( RestServletBase.PROP_ALLOWED_ORIGINS, origins );
        Mockito.when( eng.getWikiProperties() ).thenReturn( props );
        return eng;
    }

    private static HttpServletRequest originRequest( final String origin ) {
        final HttpServletRequest rq = Mockito.mock( HttpServletRequest.class );
        Mockito.when( rq.getHeader( "Origin" ) ).thenReturn( origin );
        return rq;
    }

    @Test
    void corsHeadersSuppressedWhenServletForbidsCrossOrigin() {
        final Servlet s = new Servlet( null );
        s.crossOrigin = false;
        final HttpServletResponse rs = Mockito.mock( HttpServletResponse.class );
        s.cors( originRequest( "https://a.example" ), rs );
        Mockito.verifyNoInteractions( rs );
    }

    @Test
    void corsMethodAndHeaderListsAlwaysSetButOriginNotEchoedWithoutOrigin() {
        final Servlet s = new Servlet( engineWithOrigins( "https://a.example" ) );
        final HttpServletResponse rs = Mockito.mock( HttpServletResponse.class );
        s.cors( originRequest( null ), rs );
        Mockito.verify( rs ).setHeader( "Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS" );
        Mockito.verify( rs ).setHeader( "Access-Control-Allow-Headers", "Content-Type, Authorization" );
        Mockito.verify( rs, Mockito.never() ).setHeader( Mockito.eq( "Vary" ), Mockito.anyString() );
        Mockito.verify( rs, Mockito.never() ).setHeader( Mockito.eq( "Access-Control-Allow-Origin" ), Mockito.anyString() );
    }

    @Test
    void corsOriginWithControlCharactersIsIgnoredEntirely() {
        final Servlet s = new Servlet( engineWithOrigins( "*" ) );
        final HttpServletResponse rs = Mockito.mock( HttpServletResponse.class );
        s.cors( originRequest( "https://a.example\r\nX-Evil: 1" ), rs );
        Mockito.verify( rs, Mockito.never() ).setHeader( Mockito.eq( "Vary" ), Mockito.anyString() );
        Mockito.verify( rs, Mockito.never() ).setHeader( Mockito.eq( "Access-Control-Allow-Origin" ), Mockito.anyString() );
    }

    @Test
    void corsWithNoEngineSetsVaryButNeverAllowsAnOrigin() {
        final Servlet s = new Servlet( null );
        final HttpServletResponse rs = Mockito.mock( HttpServletResponse.class );
        s.cors( originRequest( "https://a.example" ), rs );
        Mockito.verify( rs ).setHeader( "Vary", "Origin" );
        Mockito.verify( rs, Mockito.never() ).setHeader( Mockito.eq( "Access-Control-Allow-Origin" ), Mockito.anyString() );
    }

    @Test
    void corsSecondListedOriginMatchesAfterFirstFails() {
        final Servlet s = new Servlet( engineWithOrigins( "https://x.example , https://*.b.example" ) );
        final HttpServletResponse rs = Mockito.mock( HttpServletResponse.class );
        s.cors( originRequest( "https://w.b.example" ), rs );
        Mockito.verify( rs ).setHeader( "Access-Control-Allow-Origin", "https://w.b.example" );
    }

    @Test
    void originMatchesExactIsCaseInsensitive() {
        assertTrue( RestServletBase.originMatches( "HTTPS://A.EXAMPLE", "https://a.example" ) );
        assertFalse( RestServletBase.originMatches( "https://b.example", "https://a.example" ) );
    }

    @Test
    void isSafeHeaderValueRejectsDelAndLowControlCharacters() {
        assertFalse( RestServletBase.isSafeHeaderValue( "a\u007fb" ) );
        assertFalse( RestServletBase.isSafeHeaderValue( "a\tb" ) );
        assertTrue( RestServletBase.isSafeHeaderValue( "https://ok.example" ) );
    }

    @Test
    void getSubsystemsIsNullWithoutAnEngine() {
        assertNull( new Servlet( null ).subsystems() );
    }

    @Test
    void getSubsystemsFallsBackToSparseBundleForAPlainEngine() {
        final Servlet s = new Servlet( Mockito.mock( Engine.class ) );
        final WikiSubsystems subs = s.subsystems();
        assertNotNull( subs );
        assertNull( subs.page().pages() );
    }

    @Test
    void getSubsystemsFallsBackForARealEngineToo() throws Exception {
        final TestEngine eng = TestEngine.build();
        try {
            final TestEngine withoutBundle = spy( eng );
            doReturn( null ).when( withoutBundle ).getServletContext();
            final WikiSubsystems subs = new Servlet( withoutBundle ).subsystems();
            assertNotNull( subs );
            assertNotNull( subs.page().pages() );
        } finally {
            eng.stop();
        }
    }

    @Test
    void pagePermissionHelpersFollowTheViewAcl() throws Exception {
        final TestEngine eng = TestEngine.build();
        try {
            eng.saveText( "SeamsOpen", "open page" );
            eng.saveText( "SeamsLocked", "[{ALLOW view Admin}]\nlocked page" );
            final Servlet s = new Servlet( eng );
            final HttpServletRequest rq = HttpMockFactory.createIsolatedHttpRequest( "/api/x" );

            assertTrue( s.has( rq, "SeamsOpen", "view" ) );
            assertFalse( s.has( rq, "SeamsLocked", "view" ) );
            assertEquals( Set.of( "SeamsOpen" ), s.viewable( rq, List.of( "SeamsOpen", "SeamsLocked" ) ) );

            final HttpServletResponse ok = Mockito.mock( HttpServletResponse.class );
            assertTrue( s.check( rq, ok, "SeamsOpen", "view" ) );
            Mockito.verify( ok, Mockito.never() ).setStatus( Mockito.anyInt() );

            final HttpServletResponse denied = Mockito.mock( HttpServletResponse.class );
            final StringWriter body = new StringWriter();
            Mockito.when( denied.getWriter() ).thenReturn( new PrintWriter( body ) );
            assertFalse( s.check( rq, denied, "SeamsLocked", "view" ) );
            Mockito.verify( denied ).setStatus( HttpServletResponse.SC_FORBIDDEN );
            assertTrue( body.toString().contains( "Forbidden" ) );
        } finally {
            eng.stop();
        }
    }

    @Test
    void extractPathParamAndFormatDateEdges() {
        final Servlet s = new Servlet( null );
        final HttpServletRequest rq = Mockito.mock( HttpServletRequest.class );
        Mockito.when( rq.getPathInfo() ).thenReturn( "/Name/With/Slash" );
        assertEquals( "Name/With/Slash", s.path( rq ) );
        assertNull( s.date( null ) );
        assertEquals( "1970-01-01T00:00:00Z", s.date( new Date( 0L ) ) );
    }
}
