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
package com.wikantik;

import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Decides whether an incoming request needs a persistent (HttpSession-backed, SessionMonitor-registered)
 * {@link WikiSession}, or can share the transient per-thread guest. It is separate from {@link WikiSession}
 * because it is pure request inspection that touches no session state.
 *
 * <p>Invariant: when uncertain it answers {@code true}. A false positive costs one extra session; a false
 * negative would silently drop identity.</p>
 */
final class SessionRequestClassifier {

    private SessionRequestClassifier() {
    }

    /**
     * Returns {@code true} if this request carries any signal that requires a persistent session. The signals are:
     * <ul>
     *   <li>An existing {@link jakarta.servlet.http.HttpSession} is already associated with the request.</li>
     *   <li>The servlet container or an upstream filter has already bound a user principal.</li>
     *   <li>The asserted-name cookie is present ({@code WikantikAssertedName} or legacy
     *       {@code JSPWikiAssertedName}).</li>
     *   <li>The remember-me / cookie-auth UID is present ({@code WikantikUID} or legacy
     *       {@code JSPWikiUID}).</li>
     * </ul>
     *
     * @param request the incoming HTTP request
     * @return {@code true} if a persistent session is required; {@code false} for provably
     *         anonymous requests that can share the transient thread-local guest
     */
    static boolean needsPersistentSession( final HttpServletRequest request ) {
        // 0. A verified API-key request is stateless whatever else it carries: an identity cookie or another
        //    user's JSESSIONID is not the key's credential and must neither join nor create a session.
        if ( request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) != null
                && ApiKeyPrincipalRequest.AUTH_TYPE.equals( request.getAuthType() ) ) {
            return false;
        }
        // 1. Already has an HttpSession — keep current behavior.
        if ( request.getSession( false ) != null ) {
            return true;
        }
        // 2. A bound principal requires a persistent session UNLESS it came from a
        //    stateless API-key/bearer token. Token auth (MCP, tool server) is
        //    re-verified per request and authorized at the access filter — the
        //    WikiSession is an incidental guest either way, so creating + retaining
        //    an HttpSession per call only leaks. Session-based schemes (container,
        //    SSO, form/basic login) still get a persistent session.
        if ( request.getUserPrincipal() != null
                && !ApiKeyPrincipalRequest.AUTH_TYPE.equals( request.getAuthType() ) ) {
            return true;
        }
        // 2b. A Basic-auth request that names a session (a session cookie, even a stale one) logs into a
        //     persistent session (BasicAuthFilter does find()-then-login on the returned session), so it must
        //     resolve to one — never the shared transient guest. A cookieless Basic request never comes here
        //     to log in: BasicAuthFilter gives it its own request-scoped session (RequestScopedSessions),
        //     which getWikiSession resolves before this classifier; on a path BasicAuthFilter does not cover,
        //     its header authenticates nothing and the request is anonymous. Bearer/API-key is handled above
        //     via the API_KEY auth-type and stays stateless.
        final String authz = request.getHeader( "Authorization" );
        if ( authz != null && authz.regionMatches( true, 0, "Basic ", 0, 6 ) && request.getRequestedSessionId() != null ) {
            return true;
        }
        // 3. Scan cookies for any identity-bearing name.
        return hasIdentityCookie( request.getCookies() );
    }

    private static boolean hasIdentityCookie( final Cookie[] cookies ) {
        if ( cookies != null ) {
            for ( final Cookie cookie : cookies ) {
                final String name = cookie.getName();
                if ( "WikantikAssertedName".equals( name ) || "JSPWikiAssertedName".equals( name )
                        || "WikantikUID".equals( name ) || "JSPWikiUID".equals( name ) ) {
                    return true;
                }
            }
        }
        return false;
    }
}
