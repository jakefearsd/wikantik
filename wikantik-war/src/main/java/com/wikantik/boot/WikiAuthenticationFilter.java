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

import com.wikantik.RequestScopedSessions;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;

/**
 * Tells Spring who is signed in to the wiki. The wiki session stays the one place that knows: it is asked each time
 * somebody wants the security context, so a sign-in or sign-out during the request counts, and a request in which
 * nobody asks pays nothing. No session is created for the answer. {@link SecurityChains} clears the context when the
 * request ends.
 *
 * <p>Page permissions are not decided here; that is {@code AuthorizationManager}'s work.</p>
 */
final class WikiAuthenticationFilter implements Filter {

    private Engine engine;

    @Override
    public void init( final FilterConfig config ) {
        engine = Wiki.engine().find( config.getServletContext(), null );
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain )
            throws IOException, ServletException {
        SecurityContextHolder.setDeferredContext( () -> context( ( HttpServletRequest ) request ) );
        chain.doFilter( request, response );
    }

    private SecurityContext context( final HttpServletRequest request ) {
        final SecurityContext context = SecurityContextHolder.createEmptyContext();
        final Session session = session( request );
        if ( session != null && session.isAuthenticated() ) {
            context.setAuthentication( new WikiAuthentication( session ) );
        }
        return context;
    }

    /** The wiki session of the request, or null when it has none or acts as an API key, which is nobody's sign-in. */
    private Session session( final HttpServletRequest request ) {
        if ( request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) != null ) {
            return null;
        }
        final Session own = RequestScopedSessions.find( engine, request );
        return own != null || request.getSession( false ) == null ? own : Wiki.session().find( engine, request );
    }
}
