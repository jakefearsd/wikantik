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

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.ApplicationContext;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.servlet.FlashMapManager;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.ViewResolver;

import java.io.IOException;
import java.util.List;

/**
 * Spring's dispatcher servlet, for controllers that write their own answers. Every HTTP method goes to the controller,
 * and what a controller throws reaches the container as it was thrown, so the container answers and logs it as it does
 * for a servlet.
 */
public final class ControllerDispatcher extends DispatcherServlet {

    private static final long serialVersionUID = 1L;

    private static final FlashMapManager NO_FLASH_MAPS = new FlashMapManager() {
        @Override
        public FlashMap retrieveAndUpdate( final HttpServletRequest request, final HttpServletResponse response ) {
            return null;
        }

        @Override
        public void saveOutputFlashMap( final FlashMap flashMap, final HttpServletRequest request,
                                        final HttpServletResponse response ) {
            // nothing uses them
        }
    };

    private final transient List< Class< ? > > atStartup;

    /**
     * @param application holds the {@link ControllerMapping}, the {@link ControllerAdapter} and the controllers
     * @param atStartup   controllers to create together with this servlet; the others wait for their first request
     */
    public ControllerDispatcher( final WebApplicationContext application, final List< Class< ? > > atStartup ) {
        super( application );
        this.atStartup = List.copyOf( atStartup );
        setPublishContext( false );
        setPublishEvents( false );
    }

    @Override
    protected void initFrameworkServlet() {
        atStartup.forEach( getWebApplicationContext()::getBean );
    }

    /** {@code DispatcherServlet} answers some HTTP methods itself; here the controller answers them all. */
    @Override
    protected void service( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        try {
            processRequest( request, response );
        } catch ( final ControllerAdapter.HandlerFailure e ) {
            switch ( e.getCause() ) {
                case final IOException thrown -> throw thrown;
                case final ServletException thrown -> throw thrown;
                case final RuntimeException thrown -> throw thrown;
                case final Error thrown -> throw thrown;
                default -> throw new ServletException( e.getCause() ); // a controller's methods declare nothing else
            }
        }
    }

    /** Leaves the response as the controller left it: the container resets what it can and sends the error page. */
    @Override
    protected ModelAndView processHandlerException( final HttpServletRequest request, final HttpServletResponse response,
                                                    final Object handler, final Exception failure ) throws Exception {
        throw failure;
    }

    /**
     * No views, no other answer to an exception than the container's, and no look at the session for attributes left by
     * a redirect: Spring's defaults for these stay out.
     */
    @Override
    protected < T > List< T > getDefaultStrategies( final ApplicationContext context, final Class< T > strategy ) {
        if ( strategy == ViewResolver.class || strategy == HandlerExceptionResolver.class ) {
            return List.of();
        }
        return strategy == FlashMapManager.class ? List.of( strategy.cast( NO_FLASH_MAPS ) )
                : super.getDefaultStrategies( context, strategy );
    }

    /** Does not close the application, as the superclass would: it is not this servlet's, and the other dispatchers use it. */
    @Override
    public void destroy() {
        // the controllers go with the application
    }
}
