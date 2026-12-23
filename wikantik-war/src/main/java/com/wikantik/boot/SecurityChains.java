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
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.firewall.FirewalledRequest;
import org.springframework.security.web.firewall.HttpFirewall;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Spring Security's filter at one place of the container's chain. A request goes through the first of its chains that
 * matches. Unlike Spring's own it starts and stops the filters in it, which are the wiki's and ask for the engine then.
 */
final class SecurityChains extends FilterChainProxy {

    SecurityChains( final SecurityFilterChain... chains ) {
        super( List.of( chains ) );
        setFirewall( new OpenFirewall() );
    }

    /** Called by the container, when the engine is there. */
    @Override
    protected void initFilterBean() throws ServletException {
        for ( final ChainedFilter filter : filters() ) {
            filter.init( getServletContext() );
        }
    }

    @Override
    public void destroy() {
        filters().forEach( Filter::destroy );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        super.doFilter( request, response, ( q, a ) -> chain.doFilter( bare( q ), a ) );
    }

    /**
     * The container's own request instead of Spring's wrapper around it. The servlet API asks Tomcat's request whether
     * TRACE is on; behind a wrapper it finds no answer and lists TRACE in the {@code Allow} header of every 405.
     */
    static ServletRequest bare( final ServletRequest request ) {
        return request instanceof final Untouched wrapper ? wrapper.getRequest() : request;
    }

    /** Each filter once, however many chains it is in. */
    private Set< ChainedFilter > filters() {
        final Set< ChainedFilter > all = Collections.newSetFromMap( new IdentityHashMap<>() );
        getFilterChains().forEach( chain -> chain.getFilters().forEach( filter -> all.add( ( ChainedFilter ) filter ) ) );
        return all;
    }

    /**
     * Lets everything pass. Tomcat has already refused what it holds malformed, and the wiki answers the rest itself;
     * Spring's strict firewall would refuse page names the wiki has always served, such as those with a semicolon, a
     * percent sign or two slashes.
     */
    private static final class OpenFirewall implements HttpFirewall {

        @Override
        public FirewalledRequest getFirewalledRequest( final HttpServletRequest request ) {
            return new Untouched( request );
        }

        @Override
        public HttpServletResponse getFirewalledResponse( final HttpServletResponse response ) {
            return response;
        }
    }

    private static final class Untouched extends FirewalledRequest {

        Untouched( final HttpServletRequest request ) {
            super( request );
        }

        @Override
        public void reset() {
            // nothing was changed
        }
    }
}
