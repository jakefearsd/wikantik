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
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Base of the wiki's controllers. A subclass declares its URLs with {@link RequestMapping} on the class ({@code /x/**}
 * for everything below a prefix, the prefix included) and has one annotated method per HTTP method, which takes the
 * request and the response and writes the answer itself; {@code HEAD} goes to the method for {@code GET}.
 *
 * <p>This class answers what a subclass has no method for, exactly as {@link HttpServlet} does, because the endpoints
 * were servlets and their clients know those answers: 405 with an {@code Allow} header (400 to HTTP/1.0), 501 for a
 * method nobody knows, and {@code OPTIONS} with the {@code Allow} header alone.</p>
 *
 * <p>One instance serves all requests, so request state belongs in local variables.</p>
 */
public abstract class HttpController {

    /** In the order {@link HttpServlet} lists them. */
    private static final List< RequestMethod > LISTED = List.of( RequestMethod.GET, RequestMethod.PATCH,
            RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE );

    private static final Refusal REFUSAL = new Refusal();

    /** Refuses every method, with the container's own texts. */
    private static final class Refusal extends HttpServlet {
        private static final long serialVersionUID = 1L;

        /**
         * Whether the container adds TRACE to the methods it lists for this request. Tomcat does when a filter has
         * wrapped the request, because it then cannot see that TRACE is off.
         */
        boolean listsTrace( final HttpServletRequest request, final HttpServletResponse response )
                throws ServletException, IOException {
            final AtomicReference< String > listed = new AtomicReference<>( "" );
            doOptions( request, new HttpServletResponseWrapper( response ) {
                @Override
                public void setHeader( final String name, final String value ) {
                    listed.set( value );
                }
            } );
            return listed.get().contains( RequestMethod.TRACE.name() );
        }
    }

    /** Any HTTP method this controller has no method of its own for. */
    @RequestMapping
    protected void otherMethod( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String method = request.getMethod();
        final boolean options = RequestMethod.OPTIONS.name().equals( method );
        if ( options || isKnown( method ) && !isOldProtocol( request.getProtocol() ) ) {
            response.setHeader( "Allow", allowed() + ( REFUSAL.listsTrace( request, response ) ? ", TRACE" : "" ) );
        }
        if ( !options ) {
            REFUSAL.service( request, response );
        }
    }

    private static boolean isKnown( final String method ) {
        return RequestMethod.HEAD.name().equals( method ) || LISTED.stream().anyMatch( m -> m.name().equals( method ) );
    }

    /** These clients get a 400 without an {@code Allow} header, since 405 came with HTTP/1.1. */
    private static boolean isOldProtocol( final String protocol ) {
        return protocol.isEmpty() || protocol.endsWith( "0.9" ) || protocol.endsWith( "1.0" );
    }

    private String allowed() {
        final Set< RequestMethod > own = ControllerMethods.of( getClass() ).httpMethods();
        return LISTED.stream().filter( own::contains )
                .map( m -> m == RequestMethod.GET ? "GET, HEAD, " : m.name() + ", " )
                .collect( Collectors.joining( "", "", RequestMethod.OPTIONS.name() ) );
    }
}
