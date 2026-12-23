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

import com.wikantik.http.mvc.ControllerMapping;
import com.wikantik.http.mvc.ControllerMethods;
import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.springframework.web.bind.annotation.RequestMethod;

import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tomcat refuses {@code TRACE} before any servlet runs, and lists in {@code Allow} what the class of the servlet can
 * answer. For a controller that class is Spring's dispatcher, which can answer everything, so this valve lists what the
 * controller answers instead.
 */
class TraceRefusalValve extends ValveBase {

    /** Tomcat's list leaves {@code PATCH} out. */
    private static final List< RequestMethod > LISTED =
            List.of( RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE );
    private static final String TRACE = RequestMethod.TRACE.name();

    private final ControllerMapping controllers;

    TraceRefusalValve( final ControllerMapping controllers ) {
        super( true );
        this.controllers = controllers;
    }

    @Override
    public void invoke( final Request request, final Response response ) throws IOException, ServletException {
        if ( TRACE.equals( request.getMethod() ) ) {
            controllers.methods( request.getHttpServletMapping().getPattern() )
                    .ifPresent( m -> response.setHeader( "Allow", allowed( m ) ) );
        }
        getNext().invoke( request, response );
    }

    private static String allowed( final ControllerMethods controller ) {
        final Collection< RequestMethod > own = controller.httpMethods();
        final Set< String > names = new HashSet<>( List.of( "OPTIONS", TRACE ) ); // the set, and so the order, Tomcat makes
        LISTED.stream().filter( own::contains ).map( RequestMethod::name ).forEach( names::add );
        if ( own.contains( RequestMethod.GET ) ) {
            names.add( RequestMethod.HEAD.name() );
        }
        return names.stream().filter( n -> !TRACE.equals( n ) ).collect( Collectors.joining( ", " ) );
    }
}
