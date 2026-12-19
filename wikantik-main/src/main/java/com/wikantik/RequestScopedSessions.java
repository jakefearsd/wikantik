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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.auth.SessionEventDispatcher;
import com.wikantik.auth.subsystem.AuthSubsystem;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The sessions of stateless requests: an HTTP Basic request that carries no session cookie logs in on a session of its
 * own that lives in a request attribute for that one request ({@code BasicAuthFilter}). It has no
 * {@link jakarta.servlet.http.HttpSession}, is never in the {@link com.wikantik.auth.SessionMonitor}, and is in the
 * engine's {@link SessionEventDispatcher} only while its request runs (a login reaches its session through the
 * dispatcher). {@link WikiSession#getWikiSession} resolves it for the rest of the request. Before, each such request
 * left a 60-minute container session behind (48k live sessions after a 2026-12-18 stress run).
 *
 * <p>Nothing here is shared between requests: every {@link #open} creates a new session, and nothing keyed by
 * credentials, session id or thread holds it.</p>
 */
public final class RequestScopedSessions {

    /** Request attribute holding the request's {@link Binding}. */
    public static final String ATTRIBUTE = RequestScopedSessions.class.getName() + ".binding";

    /** A request's session, the engine it belongs to, and the dispatcher it joined. */
    private record Binding( Engine engine, WikiSession session, SessionEventDispatcher dispatcher ) {}

    private RequestScopedSessions() {
    }

    /**
     * Opens a fresh, anonymous session for {@code request} and binds it to the request. It joins the engine's event
     * dispatcher, as every session does, until {@link #close}.
     *
     * @param engine the wiki engine
     * @param request a request that authenticates with its own credentials and names no session
     * @return the new session, anonymous until a login on it succeeds
     */
    public static Session open( final Engine engine, final HttpServletRequest request ) {
        if ( engine == null || request == null ) {
            throw new IllegalArgumentException( "Request or engine cannot be null." );
        }
        final WikiSession session = ( WikiSession ) WikiSession.guestSession( engine );
        final AuthSubsystem.Services auth = AuthSubsystemBridge.fromLegacyEngine( engine );
        final SessionEventDispatcher dispatcher =
            SessionEventDispatcher.forEngine( engine, auth.groups(), auth.authentication(), auth.users() );
        request.setAttribute( ATTRIBUTE, new Binding( engine, session, dispatcher ) );
        return session;
    }

    /**
     * Ends the session bound to {@code request}, if any: unbinds it and takes it out of the event dispatcher.
     * Idempotent.
     *
     * @param request the request whose session ends
     */
    public static void close( final HttpServletRequest request ) {
        if ( request != null && request.getAttribute( ATTRIBUTE ) instanceof Binding binding ) {
            request.removeAttribute( ATTRIBUTE );
            binding.dispatcher().unregister( binding.session() );
        }
    }

    /**
     * The session bound to {@code request} for {@code engine}, or {@code null} when the request has none.
     *
     * @param engine the wiki engine
     * @param request the request
     * @return the request's own session, or {@code null}
     */
    public static Session find( final Engine engine, final HttpServletRequest request ) {
        return request != null && request.getAttribute( ATTRIBUTE ) instanceof Binding binding && binding.engine() == engine
            ? binding.session() : null;
    }

    /**
     * Is {@code session} the request-scoped session of {@code request}? A login on such a session happens on every
     * request, so the security log keeps it at DEBUG.
     *
     * @param session a session
     * @param request the request it logs in on, or {@code null}
     * @return {@code true} if {@code session} is bound to {@code request}
     */
    public static boolean isBoundTo( final Session session, final HttpServletRequest request ) {
        return session != null && request != null && request.getAttribute( ATTRIBUTE ) instanceof Binding binding
            && binding.session() == session;
    }
}
