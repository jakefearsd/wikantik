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

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;

/**
 * A filter inside a security chain, with what the container would have given it had it been registered there: a name,
 * its init parameters, and whether the requests it sees may become asynchronous.
 */
final class ChainedFilter implements Filter {

    /** Tomcat's switch on a request. It turns this off itself when a registered filter does not support asynchronous requests. */
    private static final String ASYNC_SUPPORTED = "org.apache.catalina.ASYNC_SUPPORTED";

    private final String name;
    private final Filter filter;
    private final boolean async;
    private final Map< String, String > parameters;

    private ChainedFilter( final String name, final Filter filter, final boolean async, final Map< String, String > parameters ) {
        this.name = name;
        this.filter = filter;
        this.async = async;
        this.parameters = parameters;
    }

    static ChainedFilter of( final String name, final Filter filter ) {
        return new ChainedFilter( name, filter, true, Map.of() );
    }

    ChainedFilter with( final String parameter, final String value ) {
        return new ChainedFilter( name, filter, async, Map.of( parameter, value ) );
    }

    ChainedFilter synchronous() {
        return new ChainedFilter( name, filter, false, parameters );
    }

    void init( final ServletContext context ) throws ServletException {
        filter.init( new Configuration( name, context, parameters ) );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        if ( !async && request.isAsyncSupported() ) {
            request.setAttribute( ASYNC_SUPPORTED, Boolean.FALSE );
        }
        filter.doFilter( SecurityChains.bare( request ), response, chain );
    }

    @Override
    public void destroy() {
        filter.destroy();
    }

    String name() {
        return name;
    }

    Filter filter() {
        return filter;
    }

    boolean async() {
        return async;
    }

    Map< String, String > parameters() {
        return parameters;
    }

    @Override
    public String toString() {
        return name;
    }

    private record Configuration( String getFilterName, ServletContext getServletContext, Map< String, String > parameters )
            implements FilterConfig {

        @Override
        public String getInitParameter( final String parameter ) {
            return parameters.get( parameter );
        }

        @Override
        public Enumeration< String > getInitParameterNames() {
            return Collections.enumeration( parameters.keySet() );
        }
    }
}
