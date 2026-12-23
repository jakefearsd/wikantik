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
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.DefaultSecurityFilterChain;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What the container would do for a registered filter, the chains must do for theirs. */
class SecurityChainsTest {

    private final List< String > events = new ArrayList<>();
    private final ServletContext context = Mockito.mock( ServletContext.class );

    @Test
    void startsAndStopsEachFilterOnceWithItsNameAndParameters() throws Exception {
        final ChainedFilter shared = ChainedFilter.of( "shared", new Recorded() ).with( "size", "7" );
        final ChainedFilter single = ChainedFilter.of( "single", new Recorded() );
        final SecurityChains chains = new SecurityChains( chain( "/a/*", shared, single ), chain( "/*", shared ) );

        chains.init( config() );
        Collections.sort( events );
        assertEquals( List.of( "start shared [size] 7 " + context, "start single [] null " + context ), events );

        events.clear();
        chains.destroy();
        assertEquals( List.of( "stop", "stop" ), events );
    }

    /** A filter that cannot start must stop the wiki from starting, as it does when the container starts it. */
    @Test
    void aFilterThatCannotStartIsNotHidden() {
        final Filter broken = new Recorded() {
            @Override
            public void init( final FilterConfig config ) throws ServletException {
                throw new ServletException( "no engine" );
            }
        };
        final SecurityChains chains = new SecurityChains( chain( "/*", ChainedFilter.of( "broken", broken ) ) );
        assertEquals( "no engine", assertThrows( ServletException.class, () -> chains.init( config() ) ).getMessage() );
    }

    @Test
    void theFirstChainThatMatchesTakesTheRequestAndOthersPassIt() throws Exception {
        final SecurityChains chains = new SecurityChains(
                chain( "/a/*", ChainedFilter.of( "one", new Recorded( "one" ) ), ChainedFilter.of( "two", new Recorded( "two" ) ) ),
                chain( "/a/b", ChainedFilter.of( "never", new Recorded( "never" ) ) ) );
        final FilterChain rest = ( request, response ) -> events.add( "servlet" );

        chains.doFilter( request( "/a/b", true ), Mockito.mock( HttpServletResponse.class ), rest );
        assertEquals( List.of( "one", "two", "servlet" ), events );

        events.clear();
        chains.doFilter( request( "/c", true ), Mockito.mock( HttpServletResponse.class ), rest );
        assertEquals( List.of( "servlet" ), events );
    }

    @Test
    void onlyASynchronousFilterRefusesAsynchronousRequests() throws Exception {
        final SecurityChains chains = new SecurityChains( chain( "/plain", ChainedFilter.of( "plain", new Recorded() ) ),
                chain( "/sync", ChainedFilter.of( "sync", new Recorded() ).synchronous() ) );
        final HttpServletRequest plain = request( "/plain", true );
        chains.doFilter( plain, Mockito.mock( HttpServletResponse.class ), ( request, response ) -> { } );
        Mockito.verify( plain, Mockito.never() ).setAttribute( "org.apache.catalina.ASYNC_SUPPORTED", false );

        final HttpServletRequest sync = request( "/sync", true );
        chains.doFilter( sync, Mockito.mock( HttpServletResponse.class ), ( request, response ) -> { } );
        Mockito.verify( sync ).setAttribute( "org.apache.catalina.ASYNC_SUPPORTED", false );
    }

    /** An exception reaches the container unchanged, and the thread forgets who was signed in. */
    @Test
    void anExceptionPassesThroughAndTheSecurityContextIsCleared() {
        final SecurityChains chains = new SecurityChains( chain( "/*", ChainedFilter.of( "plain", new Recorded() ) ) );
        final IOException gone = new IOException( "client went away" );
        assertSame( gone, assertThrows( IOException.class, () -> chains.doFilter( request( "/x", true ),
                Mockito.mock( HttpServletResponse.class ), ( request, response ) -> {
                    SecurityContextHolder.getContext().setAuthentication( Mockito.mock( org.springframework.security.core.Authentication.class ) );
                    throw gone;
                } ) ) );
        assertNull( SecurityContextHolder.getContext().getAuthentication() );
    }

    private static HttpServletRequest request( final String path, final boolean async ) {
        final HttpServletRequest request = Mockito.mock( HttpServletRequest.class );
        Mockito.when( request.getServletPath() ).thenReturn( path );
        Mockito.when( request.isAsyncSupported() ).thenReturn( async );
        return request;
    }

    private static DefaultSecurityFilterChain chain( final String pattern, final ChainedFilter... filters ) {
        return new DefaultSecurityFilterChain( new ContainerPatterns( List.of( pattern ) ), filters );
    }

    private FilterConfig config() {
        final FilterConfig config = Mockito.mock( FilterConfig.class );
        Mockito.when( config.getServletContext() ).thenReturn( context );
        Mockito.when( config.getInitParameterNames() ).thenReturn( Collections.emptyEnumeration() );
        return config;
    }

    private class Recorded implements Filter {

        private final String name;

        Recorded( final String... name ) {
            this.name = String.join( "", name );
        }

        @Override
        public void init( final FilterConfig config ) throws ServletException {
            events.add( "start " + config.getFilterName() + " " + Collections.list( config.getInitParameterNames() ) + " "
                    + config.getInitParameter( "size" ) + " " + config.getServletContext() );
        }

        @Override
        public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
                throws IOException, ServletException {
            events.add( name );
            chain.doFilter( request, response );
        }

        @Override
        public void destroy() {
            events.add( "stop" );
        }
    }
}
