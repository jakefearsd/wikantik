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
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.security.auth.Subject;
import java.security.Principal;
import java.util.function.Supplier;

/**
 * Copies a user profile's principals (wiki name, full name, login name) into a session's {@link Subject}
 * and decides which of them becomes the session's user principal. It is separate from {@link WikiSession}
 * because it is a database-lookup step that owns no session state: the caller passes the subject and the
 * current user principal and stores the returned one.
 *
 * <p>Invariant: a full-name principal always wins as user principal; otherwise the current user principal is
 * replaced only while it is not a {@link WikiPrincipal}.</p>
 */
final class SessionProfilePrincipals {

    // Logged under WikiSession's logger so operators' existing log filters keep matching.
    private static final Logger LOG = LogManager.getLogger( WikiSession.class );

    private SessionProfilePrincipals() {
    }

    /**
     * Looks the profile up by login name and adds its principals to the subject.
     *
     * @param subject          the session subject receiving the principals
     * @param loginName        the login principal's name; with null nothing is added
     * @param userPrincipal    the session's current user principal
     * @param databaseSource   the user database, asked for only when there is a name; {@code null} is an error
     * @return the session's user principal after injection
     * @throws IllegalStateException if the database is null
     */
    static Principal inject( final Subject subject, final String loginName, final Principal userPrincipal,
                             final Supplier< UserDatabase > databaseSource ) {
        if( loginName == null ) {
            // Oh dear, this wasn't an authenticated user after all
            LOG.info( "Refresh principals failed because WikiSession had no user Principal; maybe not logged in?" );
            return userPrincipal;
        }
        final UserDatabase database = databaseSource.get();
        if( database == null ) {
            throw new IllegalStateException( "User database cannot be null." );
        }
        Principal user = userPrincipal;
        try {
            // The login principal carries the login name; look it up as such so another account
            // whose full or wiki name happens to equal it is never loaded instead.
            final UserProfile profile = database.findByLoginName( loginName );
            final Principal[] principals = database.getPrincipals( profile.getLoginName() );
            for( final Principal principal : principals ) {
                // Add the Principal to the Subject
                subject.getPrincipals().add( principal );

                // Set the user principal if needed; we prefer FullName, but the WikiName will also work
                if ( isFullName( principal ) || !( user instanceof WikiPrincipal ) ) {
                    user = principal;
                }
            }
        } catch ( final NoSuchPrincipalException e ) {
            // We will get here if the user has a principal but not a profile
            // For example, it's a container-managed user who hasn't set up a profile yet
            LOG.warn("User profile '{}' not found. This is normal for container-auth users who haven't set up a profile yet.", loginName);
        }
        return user;
    }

    /**
     * Replaces the subject's GroupPrincipals with those of the groups the session's user belongs to: the existing ones are
     * flushed, then {@link GroupManager#isUserInRole(com.wikantik.api.core.Session, Principal)} is asked for each role the
     * manager knows.
     *
     * @param subject the session subject
     * @param managerSource resolves the group manager; called only after the stale group principals are flushed
     * @param session the session whose membership is tested
     */
    static void injectGroups( final Subject subject, final Supplier< GroupManager > managerSource,
                              final WikiSession session ) {
        // Flush the existing GroupPrincipals BEFORE resolving the manager: if resolution fails, the session must already
        // have lost its stale group memberships (the original order, kept deliberately).
        subject.getPrincipals().removeAll( subject.getPrincipals( GroupPrincipal.class ) );
        final GroupManager manager = managerSource.get();

        // Test for each Group
        for( final Principal group : manager.getRoles() ) {
            if ( manager.isUserInRole( session, group ) ) {
                subject.getPrincipals().add( group );
            }
        }
    }

    /**
     * Whether an authenticated session's login principal belongs to the group. Groups list members by login name; the
     * session's full-name and wiki-name principals never establish membership.
     *
     * @param authenticated whether the session is authenticated
     * @param login         the session's login principal; may be null
     * @param group         the group to test
     * @return {@code true} only for an authenticated session with a login principal that the group lists
     */
    static boolean isLoginMember( final boolean authenticated, final Principal login, final Group group ) {
        return authenticated && login != null && group.isMember( login );
    }

    /**
     * With non-JSPWiki LoginModules the {@link Role#AUTHENTICATED} role may be missing although the user really is
     * authenticated: a session that is neither anonymous nor asserted gets the role added.
     *
     * @param subject the session subject
     * @param session the session being asked
     * @return {@code true} if the role was added, {@code false} if the session is anonymous or asserted
     */
    static boolean promoteToAuthenticated( final Subject subject, final WikiSession session ) {
        if ( !session.isAnonymous() && !session.isAsserted() ) {
            subject.getPrincipals().add( Role.AUTHENTICATED );
            return true;
        }
        return false;
    }

    /** Whether the principal is a full-name or wiki-name principal, i.e. one a profile refresh replaces. */
    static boolean isProfileName( final Principal principal ) {
        return principal instanceof WikiPrincipal wp
                && ( WikiPrincipal.FULL_NAME.equals( wp.getType() ) || WikiPrincipal.WIKI_NAME.equals( wp.getType() ) );
    }

    private static boolean isFullName( final Principal principal ) {
        return principal instanceof WikiPrincipal wp && WikiPrincipal.FULL_NAME.equals( wp.getType() );
    }
}
