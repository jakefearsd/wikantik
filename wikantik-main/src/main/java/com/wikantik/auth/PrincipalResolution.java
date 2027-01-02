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

import com.wikantik.api.core.Session;
import com.wikantik.auth.acl.UnresolvedPrincipal;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * How {@link DefaultAuthorizationManager} turns a name from an ACL into a principal, and how a user principal from
 * an ACL matches a session.
 *
 * <p>Why it exists: both halves encode one rule, kept together so they cannot drift apart: <b>a user is identified
 * by login name only</b>. Full and wiki names are editable profile data, so they never name an account and never
 * match a session; a name that is neither a role, a group nor a login stays an {@link UnresolvedPrincipal}, which
 * matches only a session whose login is exactly that name (a container-authenticated user with no profile row).
 * Logs go to the manager's logger.</p>
 */
final class PrincipalResolution {

    private static final Logger LOG = LogManager.getLogger( DefaultAuthorizationManager.class );

    private PrincipalResolution() {
    }

    /**
     * Resolves {@code name}: a built-in role, else a role the authorizer knows, else a group, else an account's
     * login name, else an {@link UnresolvedPrincipal}. Each manager is consulted only when the step before missed.
     */
    static Principal resolve( final String name, final Authorizer authorizer, final ManagerLookup managers ) {
        // Check built-in Roles first
        final Role role = new Role(name);
        if ( Role.isBuiltInRole( role ) ) {
            return role;
        }

        // Check Authorizer Roles
        Principal principal = authorizer.findRole( name );
        if ( principal != null ) {
            return principal;
        }

        // Check Groups
        principal = managers.groupManager().findRole( name );
        if ( principal != null ) {
            return principal;
        }

        // Otherwise it names a user by login name.
        final UserDatabase db = managers.userManager().getUserDatabase();
        final Optional< String > account = ( db == null || name == null || name.isBlank() ) ? Optional.empty()
                : loginOf( db, name );
        return account
                .map( login -> ( Principal ) new WikiPrincipal( login, WikiPrincipal.LOGIN_NAME ) )
                .orElseGet( () -> new UnresolvedPrincipal( name ) );
    }

    /** What grants can name to reach the account {@code login} once it is signed in: the built-in roles, its groups, itself. */
    static Principal[] rolesAndLogin( final String login, final ManagerLookup managers ) {
        final Principal self = new WikiPrincipal( login, WikiPrincipal.LOGIN_NAME );
        final List< Principal > all = new ArrayList<>( List.of( Role.ALL, Role.AUTHENTICATED, self ) );
        for ( final Principal group : managers.groupManager().getRoles() ) {
            try {
                if ( managers.groupManager().getGroup( group.getName() ).isMember( self ) ) {
                    all.add( group );
                }
            } catch ( final NoSuchPrincipalException e ) {
                LOG.debug( "The group '{}' has gone meanwhile: {}", group.getName(), e.getMessage() );
            }
        }
        return all.toArray( Principal[]::new );
    }

    /** The login name of the account whose login is {@code name}, if there is one. */
    private static Optional< String > loginOf( final UserDatabase db, final String name ) {
        try {
            final UserProfile profile = db.findByLoginName( name );
            return profile == null ? Optional.empty() : Optional.ofNullable( profile.getLoginName() );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.debug( "'{}' is not a login name: {}", name, e.getMessage() );
            return Optional.empty();
        }
    }

    /**
     * Matches a user principal named by an ACL against the session. An ACL user entry is a login name
     * (see {@link #resolve}), so a user principal matches only the session's login principal,
     * by exact name. Full and wiki names are editable profile data and never identify a user. A name
     * that did not resolve ({@link UnresolvedPrincipal}) matches only a session whose login is exactly
     * that name, which is a container-authenticated user with no profile row (an account with that
     * login would have resolved).
     */
    static boolean matchesUserPrincipal( final Session session, final Principal principal ) {
        if ( principal instanceof WikiPrincipal wp && !isLoginTyped( wp ) ) {
            return false;
        }
        // An UnresolvedPrincipal names no account, but it may still be the login of a user the web
        // container authenticated without a profile row; it matches that login and nothing else.
        final Principal login = session.getLoginPrincipal();
        if ( login == null || login instanceof WikiPrincipal lw && !isLoginTyped( lw ) ) {
            return false;
        }
        return principal.getName().equals( login.getName() );
    }

    /** A login-name principal, or an untyped one (WikiSession sets an untyped login on profile change). */
    private static boolean isLoginTyped( final WikiPrincipal p ) {
        return WikiPrincipal.LOGIN_NAME.equals( p.getType() ) || WikiPrincipal.UNSPECIFIED.equals( p.getType() );
    }
}
