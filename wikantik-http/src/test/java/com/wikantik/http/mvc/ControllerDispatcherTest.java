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
package com.wikantik.http.mvc;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.servlet.FlashMapManager;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The dispatcher with its mapping and adapter; what the container makes of it is in wikantik-war's ControllerParityTest. */
class ControllerDispatcherTest {

    private static final AtomicInteger CREATED = new AtomicInteger();
    private static final AtomicInteger DESTROYED = new AtomicInteger();
    private static Throwable toThrow;

    @RestController
    @RequestMapping( { "/thing", "/thing/**" } )
    static class Thing extends HttpController implements DisposableBean {
        Thing() {
            CREATED.incrementAndGet();
        }

        @GetMapping
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws Throwable {
            if ( toThrow != null ) {
                throw toThrow;
            }
            response.setStatus( 299 );
        }

        @Override
        public void destroy() {
            DESTROYED.incrementAndGet();
        }
    }

    @RestController
    @RequestMapping( "/thing/**" )
    static class SameUrl extends HttpController { }

    private final HandlerInterceptor before = mock( HandlerInterceptor.class );
    private final HttpServletRequest request = mock( HttpServletRequest.class );
    private final HttpServletResponse response = mock( HttpServletResponse.class );
    private GenericWebApplicationContext application;

    @BeforeEach
    void setUp() throws Exception {
        CREATED.set( 0 );
        DESTROYED.set( 0 );
        toThrow = null;
        when( before.preHandle( any(), any(), any() ) ).thenReturn( true );
        when( request.getMethod() ).thenReturn( "GET" );
        when( request.getRequestURI() ).thenReturn( "/thing" );
        when( request.getContextPath() ).thenReturn( "" );
        when( request.getLocale() ).thenReturn( Locale.ROOT );
        mapped( "/thing" );
    }

    private void mapped( final String pattern ) {
        final HttpServletMapping mapping = mock( HttpServletMapping.class );
        when( mapping.getPattern() ).thenReturn( pattern );
        when( request.getHttpServletMapping() ).thenReturn( mapping );
    }

    private ControllerDispatcher dispatcher( final List< Class< ? > > atStartup ) throws ServletException {
        final ServletContext context = mock( ServletContext.class );
        when( context.getInitParameterNames() ).thenReturn( Collections.emptyEnumeration() );
        when( context.getAttributeNames() ).thenReturn( Collections.emptyEnumeration() );
        application = new GenericWebApplicationContext( context );
        application.registerBean( Thing.class, definition -> definition.setLazyInit( true ) );
        application.registerBean( ControllerMapping.class, () -> new ControllerMapping( application, before ) );
        application.registerBean( ControllerAdapter.class );
        application.refresh();
        final ControllerDispatcher dispatcher = new ControllerDispatcher( application, atStartup );
        final ServletConfig config = mock( ServletConfig.class );
        when( config.getServletContext() ).thenReturn( context );
        when( config.getServletName() ).thenReturn( "test" );
        when( config.getInitParameterNames() ).thenReturn( Collections.emptyEnumeration() );
        dispatcher.init( config );
        return dispatcher;
    }

    @Test
    void aControllerIsCreatedAtItsFirstRequestAndDestroyedWithTheApplication() throws Exception {
        final ControllerDispatcher dispatcher = dispatcher( List.of() );
        assertEquals( 0, CREATED.get() );
        dispatcher.service( request, response );
        dispatcher.service( request, response );
        assertEquals( 1, CREATED.get() );
        verify( response, times( 2 ) ).setStatus( 299 );
        dispatcher.destroy();
        assertEquals( 0, DESTROYED.get(), "the application is not the dispatcher's to close" );
        application.close();
        assertEquals( 1, DESTROYED.get() );
    }

    @Test
    void aControllerCanBeCreatedWithTheDispatcher() throws Exception {
        dispatcher( List.of( Thing.class ) );
        assertEquals( 1, CREATED.get() );
    }

    @Test
    void theInterceptorSeesTheControllerFirstAlsoForARefusedMethod() throws Exception {
        when( request.getMethod() ).thenReturn( "DELETE" );
        when( request.getProtocol() ).thenReturn( "HTTP/1.1" );
        dispatcher( List.of() ).service( request, response );
        verify( before ).preHandle( any(), any(), argThat( h ->
                h instanceof final HandlerMethod m && m.getBean() instanceof Thing && "otherMethod".equals( m.getMethod().getName() ) ) );
        verify( response ).sendError( eq( 405 ), any() );
    }

    @Test
    void whateverTheControllerThrowsComesOutUnchanged() throws Exception {
        final ControllerDispatcher dispatcher = dispatcher( List.of() );
        for ( final Throwable thrown : List.of( new IOException( "a" ), new ServletException( "b" ),
                new IllegalStateException( "c" ), new LinkageError( "d" ) ) ) {
            toThrow = thrown;
            assertSame( thrown, assertThrows( Throwable.class, () -> dispatcher.service( request, response ) ) );
        }
        toThrow = new Exception( "undeclared" );
        assertSame( toThrow, assertThrows( ServletException.class, () -> dispatcher.service( request, response ) ).getCause() );
        verify( response, never() ).reset();
    }

    @Test
    void aRequestStartsNoSession() throws Exception {
        dispatcher( List.of() ).service( request, response );
        final ArgumentCaptor< Object > flashMaps = ArgumentCaptor.forClass( Object.class );
        verify( request ).setAttribute( eq( DispatcherServlet.FLASH_MAP_MANAGER_ATTRIBUTE ), flashMaps.capture() );
        ( ( FlashMapManager ) flashMaps.getValue() ).saveOutputFlashMap( new FlashMap(), request, response );
        verify( request, never() ).getSession();
        verify( request, never() ).getSession( anyBoolean() );
    }

    @Test
    void theMappingKnowsOnlyTheControllersPatterns() throws Exception {
        dispatcher( List.of() );
        final ControllerMapping mapping = application.getBean( ControllerMapping.class );
        assertEquals( Set.of( "/thing", "/thing/*" ), Set.copyOf( mapping.urlPatterns() ) );
        assertTrue( mapping.methods( "/thing/*" ).isPresent() );
        assertFalse( mapping.methods( "/other" ).isPresent() );
        mapped( "/other" );
        assertNull( mapping.getHandler( request ) );
    }

    @Test
    void twoControllersCannotAnswerOneUrl() {
        final GenericWebApplicationContext two = new GenericWebApplicationContext();
        two.registerBean( Thing.class );
        two.registerBean( SameUrl.class );
        two.refresh();
        assertTrue( assertThrows( IllegalStateException.class, () -> new ControllerMapping( two ) )
                .getMessage().contains( "/thing/*" ) );
    }

    @Test
    void theAdapterTakesOnlyControllerMethods() {
        assertTrue( new ControllerAdapter().supports( mock( HandlerMethod.class ) ) );
        assertFalse( new ControllerAdapter().supports( new Object() ) );
    }
}
