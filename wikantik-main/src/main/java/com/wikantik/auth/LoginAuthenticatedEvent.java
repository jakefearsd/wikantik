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
package com.wikantik.auth;

import com.wikantik.RequestScopedSessions;
import com.wikantik.api.core.Session;
import com.wikantik.core.subsystem.DefaultWikiEventBus;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiSecurityEvent;
import jakarta.servlet.http.HttpServletRequest;

import java.security.Principal;
import java.util.Map;

/**
 * Fires {@link WikiSecurityEvent#LOGIN_AUTHENTICATED}. A login on a stateless request's own session
 * ({@link RequestScopedSessions}) happens on every request, so its event carries
 * {@link WikiSecurityEvent#ATTR_REQUEST_SCOPED} and the security log records it at DEBUG rather than INFO. Every
 * listener, the audit trail included, receives the same event as for any other login: one {@code login.ok} per
 * request.
 */
final class LoginAuthenticatedEvent {

    private LoginAuthenticatedEvent() {
    }

    /**
     * @param source the authentication manager firing the event
     * @param login the login principal
     * @param session the session that logged in
     * @param request the request whose credentials logged in, or {@code null} for a container or SSO login
     */
    static void fire( final AuthenticationManager source, final Principal login, final Session session,
                      final HttpServletRequest request ) {
        if ( !RequestScopedSessions.isBoundTo( session, request ) ) {
            source.fireEvent( WikiSecurityEvent.LOGIN_AUTHENTICATED, login, session );
            return;
        }
        if ( WikiEventManager.isListening( source ) ) {
            new DefaultWikiEventBus().fireEvent( source, new WikiSecurityEvent( source, WikiSecurityEvent.LOGIN_AUTHENTICATED,
                login, session, Map.of( WikiSecurityEvent.ATTR_REQUEST_SCOPED, "true" ) ) );
        }
    }
}
