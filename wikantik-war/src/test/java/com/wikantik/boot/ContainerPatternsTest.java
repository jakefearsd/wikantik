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

import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tomcat itself is the measure: the same patterns are given to it for filters, and both must pick the same requests. */
class ContainerPatternsTest {

    private static final List< String > PATTERNS = List.of( "/*", "/api/*", "/api/attachments/*", "/admin/*", "/scim/v2/*",
            "/api/auth/logout", "/index.html" );

    private static final List< String > ADDRESSES = List.of( ( "/ /index.html /api /api/ /apix /api/pages/Main /api/attachments "
            + "/api/attachments/a/b /api/attachmentsx /admin /admin/ /admin/users /administrator /ADMIN/users /Api/pages "
            + "/scim/v2 /scim/v2/Users /scim /api/auth/logout /api/auth/logout/ /api/auth/logout/x /api/auth/logout;a=b /api;x/pages "
            + "/admin;x=1/users /admin/users;x=1 //admin/users /admin//users /./admin/users /x/../admin/users /admin/../api/pages "
            + "/%61dmin/users /admin%2Fusers /admin/%2e%2e/api/pages /%2e/admin/users /admin%5Cusers /admin/%zz /admin/%00 "
            + "/admin/<x> /admin/a?b=/api/ /admin?x /wiki/Main /nosuch \\admin\\users /admin%3Busers /admin%20/users /caf%C3%A9 "
            + "http://wiki.example/admin/users *" ).split( " " ) );

    @Test
    void picksTheRequestsThatTomcatPicks( @TempDir final Path base ) throws Exception {
        final Set< String > byTomcat = new ConcurrentSkipListSet<>();
        final Set< String > byUs = new ConcurrentSkipListSet<>();
        final String[] address = new String[ 1 ];
        final Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir( base.toString() );
        tomcat.setPort( 0 );
        final Context context = tomcat.addContext( "", base.toString() );
        context.addWelcomeFile( "index.html" );
        context.addServletContainerInitializer( ( classes, servletContext ) -> {
            for ( final String pattern : PATTERNS ) {
                final Filter filter = ( request, response, chain ) -> {
                    byTomcat.add( pattern + " " + address[ 0 ] );
                    chain.doFilter( request, response );
                };
                servletContext.addFilter( pattern, filter ).addMappingForUrlPatterns( null, true, pattern );
            }
            final FilterRegistration.Dynamic ours = servletContext.addFilter( "ours", ( Filter ) ( request, response, chain ) -> {
                for ( final String pattern : PATTERNS ) {
                    if ( new ContainerPatterns( List.of( pattern ) ).matches( ( HttpServletRequest ) request ) ) {
                        byUs.add( pattern + " " + address[ 0 ] );
                    }
                }
                chain.doFilter( request, response );
            } );
            ours.addMappingForUrlPatterns( null, true, "/*" );
            // of each way a servlet can be mapped, because that decides where servlet path and path info part
            servletContext.addServlet( "exact", new Answer() ).addMapping( "/admin/users", "/api/auth/logout", "/index.html" );
            servletContext.addServlet( "prefix", new Answer() ).addMapping( "/api/*", "/scim/v2/*" );
            servletContext.addServlet( "rest", new Answer() ).addMapping( "/" );
        }, null );
        tomcat.start();
        try {
            for ( final String a : ADDRESSES ) {
                address[ 0 ] = a;
                try ( Socket socket = new Socket( "127.0.0.1", tomcat.getConnector().getLocalPort() ) ) {
                    socket.getOutputStream().write( ( ( "*".equals( a ) ? "OPTIONS " : "GET " ) + a
                            + " HTTP/1.1\r\nHost: wiki.example\r\nConnection: close\r\n\r\n" ).getBytes( StandardCharsets.ISO_8859_1 ) );
                    assertTrue( socket.getInputStream().readAllBytes().length > 0, a );
                }
            }
        } finally {
            tomcat.stop();
            tomcat.destroy();
        }
        assertEquals( new TreeSet<>( byTomcat ), new TreeSet<>( byUs ) );
        for ( final String expected : List.of( "/admin/* //admin/users", "/admin/* /%61dmin/users", "/admin/* /admin;x=1/users", "/admin/* /admin",
                "/api/* /admin/%2e%2e/api/pages", "/index.html /", "/api/auth/logout /api/auth/logout;a=b" ) ) {
            assertTrue( byTomcat.contains( expected ), expected + " in " + byTomcat );
        }
    }

    @Test
    void takesOnlyPathsAndPrefixes() {
        for ( final String pattern : List.of( "*.html", "/a/*/b", "/a*", "api/*", "" ) ) {
            assertThrows( IllegalArgumentException.class, () -> new ContainerPatterns( List.of( pattern ) ), pattern );
        }
        assertEquals( "/a/*, /b", new ContainerPatterns( List.of( "/a/*", "/b" ) ).toString() );
    }

    private static final class Answer extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void service( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
            response.getWriter().print( "ok" );
        }
    }
}
