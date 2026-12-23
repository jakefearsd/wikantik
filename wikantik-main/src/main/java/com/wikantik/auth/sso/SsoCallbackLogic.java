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
package com.wikantik.auth.sso;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The part of the callback that comes before the wiki's own sign-in: has the client check what the browser brought,
 * keeps the {@link SsoAssertion} in a new browser session, and writes where the browser goes next.
 */
class SsoCallbackLogic {

    private static final Logger LOG = LogManager.getLogger( SsoCallbackLogic.class );

    /**
     * @param landingUrl where a completed sign-in goes
     * @throws RuntimeException when the answer cannot be believed; nothing has been written or kept then
     */
    void perform( final SSOConfig config, final String landingUrl, final HttpServletRequest request,
                  final HttpServletResponse response ) throws IOException {
        final SsoClient client = config.clientAnswered( request.getParameter( SSOConfig.PARAM_CLIENT_NAME ) )
                .orElseThrow( () -> new IllegalArgumentException( "The answer is for no client of this wiki" ) );
        LOG.debug( "Checking an answer for {}", client.name() );
        switch( client.finish( request ) ) {
            case SsoAnswer.SignedIn( SsoAssertion assertion ) -> {
                renewedSession( request ).setAttribute( SsoAssertion.SESSION_ATTRIBUTE, assertion );
                land( request, response, landingUrl );
            }
            case SsoAnswer.Cancelled() -> land( request, response, landingUrl );
            case SsoAnswer.SignOut signOut -> answer( signOut, request, response );
        }
    }

    /**
     * A new session with everything the old one held. The id that was good before the sign-in may be known to somebody
     * who planted it in the browser, so it must not become the id of a signed-in session.
     */
    private static HttpSession renewedSession( final HttpServletRequest request ) {
        final HttpSession old = request.getSession( false );
        final Map< String, Object > kept = new LinkedHashMap<>();
        if( old != null ) {
            Collections.list( old.getAttributeNames() ).forEach( name -> kept.put( name, old.getAttribute( name ) ) );
            old.invalidate();
        }
        final HttpSession renewed = request.getSession( true );
        kept.forEach( renewed::setAttribute );
        return renewed;
    }

    /** After a POST the browser must fetch the page with GET, which is what 303 says. */
    private static void land( final HttpServletRequest request, final HttpServletResponse response, final String landingUrl ) {
        response.setStatus( "POST".equalsIgnoreCase( request.getMethod() ) ? HttpServletResponse.SC_SEE_OTHER : HttpServletResponse.SC_FOUND );
        response.setHeader( "Location", landingUrl );
    }

    private static void answer( final SsoAnswer.SignOut signOut, final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        final HttpSession session = request.getSession( false );
        if( signOut.sessionId() != null
                && SsoAssertion.in( session ).filter( a -> signOut.sessionId().equals( a.sessionId() ) ).isPresent() ) {
            SsoAssertion.forget( session );
        }
        response.setStatus( signOut.valid() ? HttpServletResponse.SC_OK : HttpServletResponse.SC_BAD_REQUEST );
        if( !signOut.valid() ) {
            return;
        }
        response.setHeader( "Cache-Control", "no-cache, no-store" );
        response.setHeader( "Pragma", "no-cache" );
        if( !signOut.page().isEmpty() ) {
            response.setContentType( "text/html;charset=UTF-8" );
            response.getWriter().write( signOut.page() );
        }
    }
}
