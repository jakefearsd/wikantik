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

import com.wikantik.WikiSession;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiSecurityEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-engine fan-out point for WikiSession event listeners.
 *
 * <p>Before this class, every {@link WikiSession} created by
 * {@link WikiSession#guestSession(Engine)} registered itself as a listener on
 * three managers ({@code GroupManager}, {@code AuthenticationManager},
 * {@code UserManager}) — under stress that produced thousands of per-session
 * registrations per second. Even after the
 * {@code WikiEventManager.WikiEventDelegate} mutex / O(1) rewrite, each
 * registration still cost three map ops and (more importantly) the listener
 * list grew monotonically with anonymous HTTP traffic.</p>
 *
 * <p>This dispatcher is registered <strong>once per engine</strong> on each of
 * the three managers. New {@link WikiSession}s call {@link #register} to join a
 * weak-keyed set; events broadcast from any manager fan out to every alive
 * session in that set. Dead sessions auto-clear via the {@link WeakHashMap}.</p>
 *
 * <p>The dispatcher implements {@link WikiEventListener} so it slots into the
 * existing manager-listener machinery without any manager-side changes. Events
 * are <em>routed</em>, not broadcast: an event that names one session (login,
 * principal-add and failure events target it; profile events come from it) is
 * delivered to that session alone, because {@link WikiSession#actionPerformed}
 * acts on such an event only in the session it names. Only events that may
 * concern any session (group changes) fan out to every alive session. A login
 * therefore costs O(1) whatever the number of live sessions; broadcasting each
 * login to every session made a stateless Basic-auth soak, which keeps one live
 * session per request for the HTTP session timeout, quadratic (2026-12-05
 * blue/green campaign, finding 2). Other listeners on the managers (audit,
 * last-login, metrics) are registered separately and are untouched.</p>
 */
public final class SessionEventDispatcher implements WikiEventListener {

    private static final Logger LOG = LogManager.getLogger( SessionEventDispatcher.class );

    /** One dispatcher per Engine, lazily created. Engine identity keys the map. */
    private static final ConcurrentHashMap< Engine, SessionEventDispatcher > PER_ENGINE =
        new ConcurrentHashMap<>();

    /**
     * Weak-keyed set of alive sessions. Dead sessions clear automatically via
     * the {@link WeakHashMap} backing. Wrapped in {@link Collections#synchronizedSet}
     * for thread-safe add/iterate; iteration is done via snapshot-then-release
     * (see {@link #broadcast}).
     */
    private final Set< WikiSession > sessions =
        Collections.synchronizedSet( Collections.newSetFromMap( new WeakHashMap<>() ) );

    private SessionEventDispatcher( final GroupManager g,
                                     final AuthenticationManager a,
                                     final UserManager u ) {
        g.addWikiEventListener( this );
        a.addWikiEventListener( this );
        u.addWikiEventListener( this );
        LOG.info( "SessionEventDispatcher initialised for engine — single per-engine listener registered on GroupManager + AuthenticationManager + UserManager (replaces per-session registration)." );
    }

    /**
     * Resolve (or create) the dispatcher for {@code engine}. Thread-safe and
     * idempotent — first caller constructs and registers; later callers receive
     * the same instance.
     */
    public static SessionEventDispatcher forEngine( final Engine engine,
                                                     final GroupManager groupMgr,
                                                     final AuthenticationManager authMgr,
                                                     final UserManager userMgr ) {
        if ( engine == null ) throw new IllegalArgumentException( "engine must not be null" );
        if ( groupMgr == null ) throw new IllegalArgumentException( "groupMgr must not be null" );
        if ( authMgr == null ) throw new IllegalArgumentException( "authMgr must not be null" );
        if ( userMgr == null ) throw new IllegalArgumentException( "userMgr must not be null" );
        return PER_ENGINE.computeIfAbsent( engine,
            e -> new SessionEventDispatcher( groupMgr, authMgr, userMgr ) );
    }

    /**
     * Add {@code session} to the alive-set. Sessions that become unreachable
     * are removed by GC automatically (weak-keyed backing map).
     */
    public void register( final WikiSession session ) {
        if ( session == null ) return;
        sessions.add( session );
    }

    /**
     * Remove {@code session} from the alive-set at once, without waiting for it to become unreachable. A
     * request-scoped session (a stateless Basic-auth request) leaves when its request ends.
     */
    public void unregister( final WikiSession session ) {
        if ( session == null ) return;
        sessions.remove( session );
    }

    /** Is {@code session} in the alive-set, so that events naming it reach it? */
    public boolean isRegistered( final WikiSession session ) {
        return session != null && sessions.contains( session );
    }

    /**
     * Route the event to the sessions that can act on it: the one session it
     * names, or every alive session for an event that names none (group
     * changes). Events {@link WikiSession#actionPerformed} ignores outright (not
     * a security event, or no target) go nowhere.
     */
    @Override
    public void actionPerformed( final WikiEvent event ) {
        if ( !( event instanceof WikiSecurityEvent e ) || e.getTarget() == null ) {
            return;
        }
        final Object named = isProfileEvent( e ) ? e.getSource() : e.getTarget();
        if ( named instanceof WikiSession session ) {
            deliverTo( session, e );
        } else {
            broadcast( e );
        }
    }

    /** Profile events carry the profile as target and the session that saved it as source. */
    private static boolean isProfileEvent( final WikiSecurityEvent e ) {
        return e.getType() == WikiSecurityEvent.PROFILE_SAVE || e.getType() == WikiSecurityEvent.PROFILE_NAME_CHANGED;
    }

    /** Deliver to {@code session} only if it registered here, exactly as the broadcast would have reached it. */
    private void deliverTo( final WikiSession session, final WikiEvent event ) {
        if ( sessions.contains( session ) ) {
            deliver( session, event );
        }
    }

    /**
     * Dispatch to every alive session. Snapshot-then-release pattern — listener
     * callbacks fire outside the set's intrinsic lock so a slow session callback
     * (a group check may read the user store) doesn't block concurrent
     * {@link #register} calls.
     */
    private void broadcast( final WikiEvent event ) {
        final List< WikiSession > snapshot;
        synchronized ( sessions ) {
            if ( sessions.isEmpty() ) return;
            snapshot = new ArrayList<>( sessions );
        }
        for ( final WikiSession s : snapshot ) {
            deliver( s, event );
        }
    }

    private static void deliver( final WikiSession s, final WikiEvent event ) {
        try {
            s.actionPerformed( event );
        } catch ( final Throwable t ) { //NOPMD — session-callback safety; preserves previous broad-catch posture.
            LOG.warn( "Session {} threw on event {}: {}", s, event, t.toString(), t );
        }
    }
}
