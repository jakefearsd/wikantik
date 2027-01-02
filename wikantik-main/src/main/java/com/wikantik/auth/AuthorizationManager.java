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

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Session;
import com.wikantik.api.engine.Initializable;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.permissions.PagePermission;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiSecurityEvent;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.Permission;
import java.security.Principal;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;


/**
 * <p>Manages all access control and authorization; determines what authenticated users are allowed to do.</p>
 * <p>Privileges in JSPWiki are expressed as Java-standard {@link java.security.Permission} classes. There are two types of permissions:</p>
 * <ul>
 *   <li>{@link com.wikantik.auth.permissions.WikiPermission} - privileges that apply to an entire wiki instance: <em>e.g.,</em>
 *   editing user profiles, creating pages, creating groups</li>
 *   <li>{@link com.wikantik.auth.permissions.PagePermission} - privileges that apply to a single wiki page or range of pages:
 *   <em>e.g.,</em> reading, editing, renaming
 * </ul>
 * <p>Calling classes determine whether they are entitled to perform a particular action by constructing the appropriate permission first,
 * then passing it and the current {@link Session} to the {@link #checkPermission(Session, Permission)} method. If
 * the session's Subject possesses the permission, the action is allowed.</p>
 * <p>For WikiPermissions, the decision criteria is relatively simple: the caller either possesses the permission, as granted by the wiki
 * security policy -- or not.</p>
 * <p>For PagePermissions, the logic is exactly the same if the page being checked does not have an access control list. However, if the
 * page does have an ACL, the authorization decision is made on the <em>intersection</em> of the permissions granted in the ACL and in the
 * security policy. In other words, the user must be named in the ACL (or belong to a group or role that is named in the ACL) <em>and</em>
 * be granted (at least) the same permission in the security policy. We do this to prevent a user from gaining more permissions than they
 * already have, based on the security policy.</p>
 * <p>See the implementation on {@link #checkPermission(Session, Permission)} method for more information on the authorization logic.</p>
 *
 * @since 2.3
 * @see AuthenticationManager
 */
public interface AuthorizationManager extends Initializable {

    /** The default external Authorizer is the {@link com.wikantik.auth.authorize.WebContainerAuthorizer} */
    String DEFAULT_AUTHORIZER = "com.wikantik.auth.authorize.WebContainerAuthorizer";

    /** Property that supplies the security policy file name, in WEB-INF. */
    String POLICY = "wikantik.policy.file";

    /** Name of the default security policy file, in WEB-INF. */
    String DEFAULT_POLICY = "wikantik.policy";

    /** The property name in wikantik.properties for specifying the external {@link Authorizer}. */
    String PROP_AUTHORIZER = "wikantik.authorizer";

    /**
     * Returns <code>true</code> or <code>false</code>, depending on whether a Permission is allowed for the Subject associated with
     * a supplied Session. The access control algorithm works this way:
     * <ol>
     * <li>A {@code null} session or permission is denied.</li>
     * <li>The configured bootstrap administrator, and any Subject holding {@code AllPermission}, are always allowed.</li>
     * <li>For all permissions, check to see if the Permission is allowed according to the default security policy. If it isn't, deny
     * the permission and halt further processing. A non-page permission that passes is allowed.</li>
     * <li>For a page permission: a write to an admin-edit-only page is denied, then a page hidden by a private cluster is denied
     * (before the page's own ACL is read, so an ACL can only narrow access further).</li>
     * <li>The {@link com.wikantik.api.core.Acl} for the page is obtained. If the page does not exist or its Acl is empty, the
     * Permission is allowed.</li>
     * <li>If there is an Acl, get the list of Principals assigned this Permission in the Acl: these will be role, group or user Principals,
     * or {@link com.wikantik.auth.acl.UnresolvedPrincipal}s (see below). Then iterate through the Subject's Principal set and determine
     * whether the user (Subject) possesses any one of these specified Roles or Principals.</li>
     * </ol>
     * <p>
     * Note that when iterating through the Acl's list of authorized Principals, it is possible that one or more of the Acl's Principal
     * entries are of type <code>UnresolvedPrincipal</code>. This means that the last time the ACL was read, the Principal (user, built-in
     * Role, authorizer Role, or wiki Group) could not be resolved: the Role was not valid, the user wasn't found in the UserDatabase, or
     * the Group wasn't known to (e.g., cached) in the GroupManager. If an <code>UnresolvedPrincipal</code> is encountered, this method
     * will attempt to resolve it first <em>before</em> checking to see if the Subject possesses this principal, by calling
     * {@link #resolvePrincipal(String)}. If the (re-)resolution does not succeed, the access check for the principal will fail by
     * definition (the Subject should never contain UnresolvedPrincipals).
     * </p>
     * <p>
     * Fires {@code ACCESS_ALLOWED} or {@code ACCESS_DENIED} (with the denial reason); use {@link #isPermitted} for a silent check.
     * </p>
     *
     * @param session the current wiki session
     * @param permission the Permission being checked
     * @return the result of the Permission check
     */
    boolean checkPermission( Session session, Permission permission );

    /**
     * Evaluates whether {@code session} holds {@code permission}, identically to
     * {@link #checkPermission(Session, Permission)} but <em>without</em> firing any
     * {@code WikiSecurityEvent} (so no audit row, no security-log line). Use for
     * speculative checks — search/sitemap/graph filtering, UI capability hints —
     * that are not access attempts.
     *
     * @param session the current wiki session
     * @param permission the Permission being queried
     * @return true if permitted
     */
    boolean isPermitted( Session session, Permission permission );

    /**
     * True when the person of this session is an administrator who may not administer in it
     * ({@link Session#isAdministrationWithheld()}). Silent.
     *
     * @param session the session to ask about
     * @return true when administration is withheld from somebody who would have it
     */
    default boolean isWithheldAdministrator( final Session session ) {
        return session != null && session.isAdministrationWithheld();
    }

    /**
     * True when the account of that login name administers the wiki, or an area of it, whether or not anybody is signed in
     * to it. Silent.
     *
     * @param loginName the account's login name; may be null
     * @return false for an unknown one
     */
    default boolean isAdministrator( final String loginName ) {
        return false;
    }

    /**
     * Whether {@code pageText}, read as a page's stored text, puts the page in a private cluster
     * ({@code wikantik.access.privateClusters}), whoever asks. For a page known only by its text, such as a deleted
     * page whose last text still guards its collaborative draft; a stored page gets the rule inside every page
     * permission. The default (an implementation without the rule) answers false.
     *
     * @param pageText the page's full stored text, frontmatter included; may be null
     * @return true when the text's cluster memberships include a private cluster or a sub-cluster of one
     */
    default boolean isPrivateClusterText( final String pageText ) {
        return false;
    }

    /**
     * The private-cluster rule for a page known only by its text: true when {@code pageText} puts the page in a
     * private cluster and {@code session} may not use it (it holds neither {@code AllPermission} nor a viewer group).
     * A caller judging access "as if" a page had this text denies when this is true, before reading the text's own
     * access rules, which can only narrow access further. The default (an implementation without the rule) answers
     * false.
     *
     * @param session  the session asking; null is hidden from whenever the text is private
     * @param pageText the page's full stored text, frontmatter included; may be null
     * @return true when the text is private and the session is not let in
     */
    default boolean isHiddenByPrivateClusterText( final Session session, final String pageText ) {
        return false;
    }

    /**
     * Whether the private-cluster rule keeps {@code session} from viewing the stored page {@code pageName}. An endpoint
     * asks this to answer for such a page as it does for a missing one, so that guessing names does not tell which
     * private pages exist. Silent, and false for a page that does not exist or that only its own access rules close.
     * The default (an implementation without the rule) answers false.
     *
     * @param session  the session asking; null is never let in to a private page
     * @param pageName the exact page name
     * @return true when the page exists, is private, and the session is not let in
     */
    default boolean isHiddenByPrivateCluster( final Session session, final String pageName ) {
        return false;
    }

    /**
     * Returns the subset of {@code pageNames} the session may {@code view}.
     * Silent — evaluates via {@link #isPermitted} semantics, never fires audit
     * events (bulk visibility filtering is speculative, not enforcement).
     * <p>
     * This default is a naive per-name loop for alternate implementations;
     * {@code DefaultAuthorizationManager} overrides it with a blanket-grant
     * fast path that skips per-page policy evaluation for ACL-less pages.
     */
    default Set< String > filterViewable( final Session session, final Collection< String > pageNames ) {
        final Set< String > out = new HashSet<>();
        for ( final String name : pageNames ) {
            if ( isPermitted( session, new PagePermission( name, "view" ) ) ) {
                out.add( name );
            }
        }
        return out;
    }

    /**
     * <p>Determines if the Subject associated with a supplied Session contains a desired Role or GroupPrincipal. The algorithm
     * simply checks to see if the Subject possesses the Role or GroupPrincipal in its Principal set. Note that any user (anonymous,
     * asserted, authenticated) can possess a built-in role. But a user <em>must</em> be authenticated to possess a role other than one
     * of the built-in ones. We do this to prevent privilege escalation.</p>
     * <p>For all other cases, this method returns <code>false</code>.</p>
     * <p>Note that this method does <em>not</em> consult the external Authorizer or GroupManager; it relies on the Principals that
     * have been injected into the user's Subject at login time, or after group creation/modification/deletion.</p>
     *
     * @param session the current wiki session, which must be non-null. If null, the result of this method always returns <code>false</code>
     * @param principal the Principal (role or group principal) to look for, which must be non-<code>null</code>. If <code>null</code>,
     *                  the result of this method always returns <code>false</code>
     * @return <code>true</code> if the Subject supplied with the WikiContext posesses the Role or GroupPrincipal, <code>false</code> otherwise
     */
    default boolean isUserInRole( final Session session, final Principal principal ) {
        if ( session == null || principal == null || AuthenticationManager.isUserPrincipal( principal ) ) {
            return false;
        }

        // Any type of user can possess a built-in role
        if ( principal instanceof Role role && Role.isBuiltInRole( role ) ) {
            return session.hasPrincipal( principal );
        }

        // Only authenticated users can possess groups or custom roles
        if ( session.isAuthenticated() && AuthenticationManager.isRolePrincipal( principal ) ) {
            return session.hasPrincipal( principal );
        }
        return false;
    }

    /**
     * Returns the current external {@link Authorizer} in use. This method is guaranteed to return a properly-initialized Authorizer, unless
     * it could not be initialized. In that case, this method throws a {@link com.wikantik.auth.WikiSecurityException}.
     *
     * @throws com.wikantik.auth.WikiSecurityException if the Authorizer could not be initialized
     * @return the current Authorizer
     */
    Authorizer getAuthorizer() throws WikiSecurityException;

    /**
     * <p>Determines if the Subject associated with a supplied Session contains a desired user Principal or built-in Role principal,
     * OR is a member a Group or external Role. The rules are as follows:</p>
     * <ol>
     * <li>First, if desired Principal is a Role or GroupPrincipal, delegate to {@link #isUserInRole(Session, Principal)} and
     * return the result.</li>
     * <li>Otherwise, we're looking for a user Principal, so iterate through the Principal set and see if any share the same name as the
     * one we are looking for.</li>
     * </ol>
     * <p><em>Note: if the Principal parameter is a user principal, the session must be authenticated in order for the user to "possess it".
     * Anonymous or asserted sessions will never posseess a named user principal.</em></p>
     *
     * @param session the current wiki session, which must be non-null. If null, the result of this method always returns <code>false</code>
     * @param principal the Principal (role, group, or user principal) to look for, which must be non-null. If null, the result of this
     *                  method always returns <code>false</code>
     * @return <code>true</code> if the Subject supplied with the WikiContext posesses the Role, GroupPrincipal or desired
     *         user Principal, <code>false</code> otherwise
     */
    boolean hasRoleOrPrincipal( Session session, Principal principal );

    /**
     * Checks whether the current user has access to the wiki context, by obtaining the required Permission ({@link Context#requiredPermission()})
     * and delegating the access check to {@link #checkPermission(Session, Permission)}. If the user is allowed, this method returns
     * <code>true</code>; <code>false</code> otherwise. If access is allowed, the wiki context will be added to the request as an attribute
     * with the key name {@link com.wikantik.api.core.Context#ATTR_CONTEXT}. Note that this method will automatically redirect the user to
     * a login or error page, as appropriate, if access fails. This is NOT guaranteed to be default behavior in the future.
     *
     * @param context wiki context to check if it is accesible
     * @param response the http response
     * @return the result of the access check
     * @throws IOException In case something goes wrong
     */
    default boolean hasAccess( final Context context, final HttpServletResponse response ) throws IOException {
        return hasAccess( context, response, true );
    }

    /**
     * Checks whether the current user has access to the wiki context (and
     * optionally redirects if not), by obtaining the required Permission ({@link Context#requiredPermission()})
     * and delegating the access check to {@link #checkPermission(Session, Permission)}.
     * If the user is allowed, this method returns <code>true</code>;
     * <code>false</code> otherwise. Also, the wiki context will be added to the request as attribute
     * with the key name {@link com.wikantik.api.core.Context#ATTR_CONTEXT}.
     *
     * @param context wiki context to check if it is accesible
     * @param response The servlet response object
     * @param redirect If true, makes an automatic redirect to the response
     * @return the result of the access check
     * @throws IOException If something goes wrong
     */
    boolean hasAccess( final Context context, final HttpServletResponse response, final boolean redirect ) throws IOException;

    /**
     * Checks to see if the local security policy allows a particular static Permission.
     * Do not use this method for normal permission checks; use {@link #checkPermission(Session, Permission)} instead.
     *
     * @param principals the Principals to check
     * @param permission the Permission
     * @return the result
     */
    boolean allowedByLocalPolicy( Principal[] principals, Permission permission );

    /**
     * Determines whether a Subject possesses a given "static" Permission as defined in the security policy (the
     * {@code policy_grants} table, or the policy file). Only the wiki's local policy is consulted, for the session's roles
     * and, for an authenticated session, its user principals; a permission that is not a wiki permission is always granted.
     * Ignores page ACLs, the bootstrap administrator and private clusters: use {@link #checkPermission} for a real decision.
     *
     * @param session the Session whose permission status is being queried
     * @param permission the Permission the Subject must possess
     * @return <code>true</code> if the Subject possesses the permission, <code>false</code> otherwise
     */
    boolean checkStaticPermission( Session session, Permission permission );

    /**
     * <p>Given a supplied string representing a Principal's name from an Acl, this method resolves the correct type of Principal (role,
     * group, or user). This method is guaranteed to always return a Principal. The algorithm is straightforward:</p>
     * <ol>
     * <li>If the name matches one of the built-in {@link com.wikantik.auth.authorize.Role} names, return that built-in Role</li>
     * <li>If the name matches one supplied by the current {@link com.wikantik.auth.Authorizer}, return that Role</li>
     * <li>If the name matches a group managed by the current {@link com.wikantik.auth.authorize.GroupManager}, return that Group</li>
     * <li>Otherwise, assume that the name is a user's login name. If the current {@link com.wikantik.auth.user.UserDatabase} has an
     * account with that login name, return that account's login principal. Full and wiki names are editable profile data and are
     * never resolved.</li>
     * <li>Finally, if no account has that login name, manufacture and return a generic {@link com.wikantik.auth.acl.UnresolvedPrincipal}</li>
     * </ol>
     *
     * @param name the name of the Principal to resolve
     * @return the fully-resolved Principal
     */
    Principal resolvePrincipal( final String name );


    // events processing .......................................................

    /**
     * Registers a WikiEventListener with this instance.
     *
     * @param listener the event listener
     */
    void addWikiEventListener( WikiEventListener listener );

    /**
     * Un-registers a WikiEventListener with this instance.
     *
     * @param listener the event listener
     */
    void removeWikiEventListener( final WikiEventListener listener );

    /**
     * Fires a WikiSecurityEvent of the provided type, user, and permission to all registered listeners.
     *
     * @see com.wikantik.event.WikiSecurityEvent
     * @param type        the event type to be fired
     * @param user        the user associated with the event
     * @param permission  the permission the subject must possess
     */
    default void fireEvent( final int type, final Principal user, final Object permission ) {
        if( WikiEventManager.isListening( this ) ) {
            new com.wikantik.core.subsystem.DefaultWikiEventBus().fireEvent( this, new WikiSecurityEvent( this, type, user, permission ) );
        }
    }

    /**
     * Fires a WikiSecurityEvent carrying structured {@code attributes} (e.g. an
     * access-denial reason/status/roles) to all registered listeners.
     */
    default void fireEvent( final int type, final Principal user, final Object permission,
                            final java.util.Map<String, String> attributes ) {
        if( WikiEventManager.isListening( this ) ) {
            new com.wikantik.core.subsystem.DefaultWikiEventBus()
                .fireEvent( this, new WikiSecurityEvent( this, type, user, permission, attributes ) );
        }
    }

}
