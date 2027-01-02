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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiSecurityEvent;
import com.wikantik.util.comparators.PrincipalComparator;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;
import java.security.Principal;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 *  <p>Manages Sessions for different Engines.</p>
 *  <p>The Sessions are stored both in the remote user HttpSession and in the SessionMonitor for the Engine.
 *  This class must be registered as a session listener of the wiki web application ({@code WikiContainer} does this).</p>
 */
public class SessionMonitor implements HttpSessionListener {

    private static final Logger LOG = LogManager.getLogger( SessionMonitor.class );

    /** Map with Engines as keys, and SessionMonitors as values. */
    private static final ConcurrentHashMap< Engine, SessionMonitor > monitors = new ConcurrentHashMap<>();

    /** Thread-safe map from HTTP session ID to WikiSession. Entries are removed
     *  explicitly via {@link #remove(HttpSession)} when the container destroys a session. */
    private final ConcurrentHashMap< String, Session > sessions = new ConcurrentHashMap<>();

    private Engine engine;

    private final PrincipalComparator comparator = new PrincipalComparator();

    /**
     * Returns the instance of the SessionMonitor for this wiki. Only one SessionMonitor exists per Engine.
     *
     * @param engine the wiki engine
     * @return the session monitor
     */
    public static SessionMonitor getInstance( final Engine engine ) {
        if( engine == null ) {
            throw new IllegalArgumentException( "Engine cannot be null." );
        }
        return monitors.computeIfAbsent( engine, SessionMonitor::new );
    }

    /**
     * For the servlet container, which instantiates the listener registered in {@code WikiContainer}. This instance is bound to no
     * engine and tracks nothing useful; sessions are tracked by the per-engine instance from {@link #getInstance(Engine)}.
     */
    public SessionMonitor() {
    }

    private SessionMonitor( final Engine engine ) {
        this.engine = engine;
    }

    /**
     * Looks up the wiki session for an HTTP session without creating one.
     * Returns {@code null} if no session is found.
     */
    private Session findSession( final HttpSession session ) {
        final String sid = ( session == null ) ? "(null)" : session.getId();
        return sessions.get( sid );
    }

    /**
     * Looks up the wiki session associated with a user's HTTP session. If none exists,
     * atomically creates a new guest session via {@link ConcurrentHashMap#computeIfAbsent}.
     * This method is guaranteed to return a non-{@code null} WikiSession and is lock-free
     * for the common case (session already exists).
     *
     * @param session the HTTP session
     * @return the wiki session
     */
    public final Session find( final HttpSession session ) {
        final String sid = ( session == null ) ? "(null)" : session.getId();
        return sessions.computeIfAbsent( sid, this::createGuestSession );
    }

    /**
     * Looks up the wiki session by session ID string. If none exists,
     * atomically creates a new guest session.
     *
     * @param sessionId the HTTP session ID
     * @return the wiki session
     */
    public final Session find( final String sessionId ) {
        final String sid = ( sessionId == null ) ? "(null)" : sessionId;
        return sessions.computeIfAbsent( sid, this::createGuestSession );
    }

    /**
     * Explicitly registers a WikiSession under an HTTP session's ID.
     * Used after {@code request.changeSessionId()} to re-associate the authenticated
     * WikiSession with the new session ID.
     *
     * @param httpSession the HTTP session (provides the new ID)
     * @param wikiSession the WikiSession to register
     */
    public final void register( final HttpSession httpSession, final Session wikiSession ) {
        sessions.put( httpSession.getId(), wikiSession );
    }

    /**
     * Removes the session entry for the given session ID string.
     *
     * @param sessionId the session ID to remove
     */
    public final void remove( final String sessionId ) {
        if ( sessionId != null ) {
            sessions.remove( sessionId );
        }
    }

    /**
     * Remaps a tracked session from {@code oldId} to {@code newId}, preserving the same
     * {@link Session} object. Called after {@code HttpServletRequest.changeSessionId()} rotates
     * the HTTP session ID on a successful login (session-fixation defense): {@code changeSessionId}
     * keeps the HttpSession and its attributes, but this map is keyed by the session ID, so the
     * authenticated session would otherwise be orphaned under the stale ID and a lookup by the new
     * ID would mint a fresh guest. No-ops when either ID is null or unchanged.
     *
     * @param oldId the pre-rotation session ID
     * @param newId the post-rotation session ID
     */
    public final void updateSessionId( final String oldId, final String newId ) {
        if ( oldId == null || newId == null || oldId.equals( newId ) ) {
            return;
        }
        final Session moved = sessions.remove( oldId );
        if ( moved != null ) {
            sessions.put( newId, moved );
        }
    }

    /**
     * Creates a new guest session for the given session ID.
     * Called by {@link ConcurrentHashMap#computeIfAbsent} — guaranteed to run at most once per key.
     */
    private Session createGuestSession( final String sessionId ) {
        LOG.debug( "Session {} not found. Creating guestSession()", SessionTag.ofId( sessionId ) );
        return Wiki.session().guest( engine );
    }

    /**
     * Removes the wiki session associated with the user's HttpRequest from the session cache.
     *
     * @param request the user's HTTP request
     */
    public final void remove( final HttpServletRequest request ) {
        if( request == null ) {
            throw new IllegalArgumentException( "Request cannot be null." );
        }
        // Only a session that exists: removing must not create one.
        java.util.Optional.ofNullable( request.getSession( false ) ).ifPresent( this::remove );
    }

    /**
     * Removes the wiki session associated with the user's HttpSession from the session cache.
     *
     * @param session the user's HTTP session
     */
    public final void remove( final HttpSession session ) {
        if( session == null ) {
            throw new IllegalArgumentException( "Session cannot be null." );
        }
        sessions.remove( session.getId() );
    }

    /**
     * Returns the current number of active wiki sessions.
     * @return the number of sessions
     */
    public final int sessions()
    {
        return userPrincipals().length;
    }

    /**
     * <p>Returns the current wiki users as a sorted array of Principal objects: one {@link Session#getUserPrincipal()}
     * per tracked session (guests included), so the same user in two sessions appears twice.</p>
     *
     * @return the array of user principals
     */
    public final Principal[] userPrincipals() {
        final Principal[] p = sessions.values().stream()
                .map( Session::getUserPrincipal )
                .toArray( Principal[]::new );
        Arrays.sort( p, comparator );
        return p;
    }

    /**
     * Re-reads the profile-derived principals (full and wiki name) of every live authenticated session that belongs to
     * {@code loginName}, after that profile was saved outside those sessions. One failing session never stops the others.
     *
     * @param loginName the account whose profile changed
     * @return how many sessions were refreshed
     */
    public final int refreshProfile( final String loginName ) {
        return forEachLiveSessionOf( loginName, WikiSession::refreshUserProfile, "refresh the profile principals of" );
    }

    /**
     * Demotes every live authenticated session of {@code loginName} to a guest session — used when the account is
     * deleted, so a session opened before the delete stops acting as the user. One failing session never stops the
     * others.
     *
     * @param loginName the deleted account
     * @return how many sessions were demoted
     */
    public final int invalidateSessionsOf( final String loginName ) {
        return forEachLiveSessionOf( loginName, WikiSession::invalidate, "invalidate" );
    }

    /** Applies {@code action} to every live authenticated session of {@code loginName}; one failure never stops the rest. */
    private int forEachLiveSessionOf( final String loginName, final java.util.function.Consumer< WikiSession > action,
                                      final String what ) {
        if ( loginName == null ) {
            return 0;
        }
        int applied = 0;
        for ( final Session s : sessions.values() ) {
            try {
                if ( s instanceof WikiSession ws && ws.isAuthenticated()
                        && ws.getLoginPrincipal() != null && loginName.equals( ws.getLoginPrincipal().getName() ) ) {
                    action.accept( ws );
                    applied++;
                }
            } catch ( final RuntimeException e ) {
                LOG.warn( "Could not {} one live session of '{}': {}", what, loginName, e.getMessage(), e );
            }
        }
        return applied;
    }

    /**
     * Registers a WikiEventListener with this instance.
     *
     * @param listener the event listener
     * @since 2.4.75
     */
    public final synchronized void addWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.addWikiEventListener( this, listener );
    }

    /**
     * Un-registers a WikiEventListener with this instance.
     *
     * @param listener the event listener
     * @since 2.4.75
     */
    public final synchronized void removeWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.removeWikiEventListener( this, listener );
    }

    /**
     * Fires a WikiSecurityEvent to all registered listeners.
     *
     * @param type  the event type
     * @param principal the user principal associated with this session
     * @param session the wiki session
     * @since 2.4.75
     */
    protected final void fireEvent( final int type, final Principal principal, final Session session ) {
        if( WikiEventManager.isListening( this ) ) {
            com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).eventBus().fireEvent( this, new WikiSecurityEvent( this, type, principal, session ) );
        }
    }

    /**
     * Fires when the web container creates a new HTTP session.
     * 
     * @param se the HTTP session event
     */
    @Override
    public void sessionCreated( final HttpSessionEvent se ) {
        final HttpSession session = se.getSession();
        LOG.debug( "Created session: {}.", SessionTag.of( session ) );
    }

    /**
     * Removes the user's WikiSession from the internal session cache when the web
     * container destroys an HTTP session.
     * @param se the HTTP session event
     */
    @Override
    public void sessionDestroyed( final HttpSessionEvent se ) {
        final HttpSession session = se.getSession();
        for( final SessionMonitor monitor : monitors.values() ) {
            final Session storedSession = monitor.findSession( session );
            monitor.remove( session );
            LOG.debug( "Removed session {}.", SessionTag.of( session ) );
            if( storedSession != null ) {
                // The container-created instance has no engine and no listeners: fire on the monitor that holds the session.
                monitor.fireEvent( WikiSecurityEvent.SESSION_EXPIRED, storedSession.getLoginPrincipal(), storedSession );
            }
        }
    }

}
