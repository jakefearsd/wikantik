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

import com.wikantik.auth.GroupPrincipal;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiSecurityEvent;

import java.security.Principal;
import java.util.Set;

import static com.wikantik.api.core.Session.ANONYMOUS;
import static com.wikantik.api.core.Session.ASSERTED;
import static com.wikantik.api.core.Session.AUTHENTICATED;

/**
 * Applies a {@link WikiSecurityEvent} to one {@link WikiSession}: the anonymous, asserted and authenticated
 * login transitions, group membership changes and profile refreshes. It is separate from {@link WikiSession}
 * so the session keeps only state and accessors while this class owns the event-to-state mapping.
 *
 * <p>Invariant relied on by {@link com.wikantik.auth.SessionEventDispatcher}, which routes rather than broadcasts:
 * an event whose target is a session (or, for profile events, whose source is) changes only that session. Only an
 * event naming no session, such as a group change, may change any session.</p>
 */
final class SessionEventHandler {

    private SessionEventHandler() {
    }

    /**
     * Dispatches the event to the matching transition. Non-security events and events without a target are ignored.
     *
     * @param session the session the event is delivered to
     * @param event   the event
     */
    static void handle( final WikiSession session, final WikiEvent event ) {
        if ( event instanceof WikiSecurityEvent e && e.getTarget() != null ) {
            switch( e.getType() ) {
                case WikiSecurityEvent.GROUP_ADD          -> groupAdd( session, e );
                case WikiSecurityEvent.GROUP_REMOVE       -> groupRemove( session, e );
                case WikiSecurityEvent.GROUP_CLEAR_GROUPS -> groupClear( session );
                case WikiSecurityEvent.LOGIN_INITIATED    -> { /* no-op */ }
                case WikiSecurityEvent.PRINCIPAL_ADD      -> principalAdd( session, e );
                case WikiSecurityEvent.LOGIN_ANONYMOUS    -> applyLogin( session, e, ANONYMOUS, Role.ANONYMOUS );
                case WikiSecurityEvent.LOGIN_ASSERTED     -> applyLogin( session, e, ASSERTED, Role.ASSERTED );
                case WikiSecurityEvent.LOGIN_AUTHENTICATED -> loginAuthenticated( session, e );
                case WikiSecurityEvent.PROFILE_SAVE       -> profileSave( session, e );
                case WikiSecurityEvent.PROFILE_NAME_CHANGED -> profileNameChanged( session, e );
                default -> { /* unrecognized event — no action */ }
            }
        }
    }

    private static void groupAdd( final WikiSession session, final WikiSecurityEvent e ) {
        final Group groupAdd = ( Group )e.getTarget();
        if( session.isInGroup( groupAdd ) ) {
            session.getSubject().getPrincipals().add( groupAdd.getPrincipal() );
        }
    }

    private static void groupRemove( final WikiSession session, final WikiSecurityEvent e ) {
        final Group group = ( Group )e.getTarget();
        session.getSubject().getPrincipals().remove( group.getPrincipal() );
    }

    private static void groupClear( final WikiSession session ) {
        final Set< Principal > principals = session.getSubject().getPrincipals();
        principals.removeAll( session.getSubject().getPrincipals( GroupPrincipal.class ) );
    }

    private static void principalAdd( final WikiSession session, final WikiSecurityEvent e ) {
        final WikiSession targetPA = ( WikiSession )e.getTarget();
        if( session.equals( targetPA ) && AUTHENTICATED.equals( session.getStatus() ) ) {
            session.getSubject().getPrincipals().add( ( Principal )e.getPrincipal() );
        }
    }

    private static void loginAuthenticated( final WikiSession session, final WikiSecurityEvent e ) {
        applyLogin( session, e, AUTHENTICATED, Role.AUTHENTICATED );
        if( session.equals( ( WikiSession )e.getTarget() ) ) {
            session.injectUserProfilePrincipals();  // Add principals for the user profile
            session.injectGroupPrincipals();        // Inject group principals
        }
    }

    /**
     * Shared helper for the three login transitions (anonymous, asserted, authenticated). Sets the session status, clears all
     * existing principals, then populates with the login principal plus {@link Role#ALL} and the given status role.
     *
     * @param session    the session receiving the event
     * @param e          the security event carrying the target session and login principal
     * @param newStatus  one of {@link com.wikantik.api.core.Session#ANONYMOUS}, {@code ASSERTED}, {@code AUTHENTICATED}
     * @param statusRole the Role constant matching {@code newStatus}
     */
    private static void applyLogin( final WikiSession session, final WikiSecurityEvent e, final String newStatus,
                                    final Role statusRole ) {
        final WikiSession target = ( WikiSession )e.getTarget();
        if( session.equals( target ) ) {
            session.establishLogin( newStatus, ( Principal )e.getPrincipal(), statusRole );
        }
    }

    private static void profileSave( final WikiSession session, final WikiSecurityEvent e ) {
        final WikiSession sourcePS = e.getSrc();
        if( session.equals( sourcePS ) ) {
            session.injectUserProfilePrincipals();  // Add principals for the user profile
            session.injectGroupPrincipals();        // Inject group principals
        }
    }

    private static void profileNameChanged( final WikiSession session, final WikiSecurityEvent e ) {
        // Refresh user principals based on new user profile
        final WikiSession sourcePNC = e.getSrc();
        if( session.equals( sourcePNC ) && AUTHENTICATED.equals( session.getStatus() ) ) {
            // To prepare for refresh, set the new full name as the primary principal
            final UserProfile[] profiles = ( UserProfile[] )e.getTarget();
            final UserProfile newProfile = profiles[ 1 ];
            if( newProfile.getFullname() == null ) {
                throw new IllegalStateException( "User profile FullName cannot be null." );
            }

            session.replaceLoginPrincipal( new WikiPrincipal( newProfile.getLoginName() ) );

            // Add the user and group principals
            session.injectUserProfilePrincipals();  // Add principals for the user profile
            session.injectGroupPrincipals();        // Inject group principals
        }
    }
}
