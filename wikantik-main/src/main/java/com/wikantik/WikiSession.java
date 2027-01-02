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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.auth.AdministrationLimit;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.GroupPrincipal;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.authorize.Role;
import com.wikantik.event.WikiEvent;
import com.wikantik.util.HttpUtil;

import javax.security.auth.Subject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;


/**
 * <p>Default implementation for {@link Session}.</p>
 * <p>In addition to methods for examining individual <code>WikiSession</code> objects, this class also contains the static
 * factories that resolve the session of a request ({@link #getWikiSession}), create a guest session ({@link #guestSession}) and
 * remove a request's session ({@link #removeWikiSession}).</p>
 * <p>Thread safety: the principals live in the {@link Subject}'s own synchronized set and the messages in a concurrent map;
 * the status, the login and user principals, the locale and the anti-CSRF token are plain fields, so concurrent requests on one
 * HTTP session can see them stale. The transient guest returned for anonymous requests is per thread and never shared.</p>
 */
public final class WikiSession implements Session {

    private static final Logger LOG = LogManager.getLogger( WikiSession.class );

    private static final ThreadLocal< Session > guestSession = new ThreadLocal<>();

    private final Subject subject = new Subject();

    private final SessionMessages messages = new SessionMessages();

    /** The Engine that created this session. */
    private Engine engine;

    // Managers stored at construction time to avoid repeated engine.getManager() lookups.
    private final GroupManager groupManager;
    private final UserManager userManager;
    @SuppressWarnings( "PMD.UnusedPrivateField" ) // Held for upcoming event-registration work; wiring lands in the next auth refactor.
    private final AuthenticationManager authenticationManager;

    /** Set only by {@link #agentReaderSession}, before the session is handed out. */
    private boolean agentReader;

    /** Null: this session may use every right its person has. */
    private volatile AdministrationLimit administration;

    private String antiCsrfToken;
    private String status            = ANONYMOUS;

    private Principal userPrincipal  = WikiPrincipal.GUEST;

    private Principal loginPrincipal = WikiPrincipal.GUEST;

    private Locale cachedLocale      = Locale.getDefault();

    /**
     * Returns <code>true</code> if this WikiSession's login Principal belongs to a particular wiki group. Groups list members by
     * login name; the session's full-name and wiki-name principals never establish membership. If the user is not authenticated,
     * this method will always return <code>false</code>.
     *
     * @param group the group to test
     * @return the result
     */
    boolean isInGroup( final Group group ) {
        return SessionProfilePrincipals.isLoginMember( isAuthenticated(), loginPrincipal, group );
    }

    /**
     * Package-private constructor for dependency injection. Accepts the three manager
     * instances used by this session so that no further {@code engine.getManager()} calls
     * are required in instance methods.
     *
     * @param groupManager          the GroupManager to use for group-principal injection
     * @param userManager           the UserManager to use for user-profile injection
     * @param authenticationManager the AuthenticationManager for event registration
     */
    WikiSession( final GroupManager groupManager, final UserManager userManager, final AuthenticationManager authenticationManager ) {
        this.groupManager = groupManager;
        this.userManager = userManager;
        this.authenticationManager = authenticationManager;
    }

    /** {@inheritDoc} */
    @Override
    public boolean isAsserted() {
        return subject.getPrincipals().contains( Role.ASSERTED );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isAuthenticated() {
        // If Role.AUTHENTICATED is in principals set, always return true; otherwise promote a user who really is authenticated.
        return subject.getPrincipals().contains( Role.AUTHENTICATED )
                || SessionProfilePrincipals.promoteToAuthenticated( subject, this );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isAnonymous() {
        final Set< Principal > principals = subject.getPrincipals();
        return principals.contains( Role.ANONYMOUS ) ||
               principals.contains( WikiPrincipal.GUEST ) ||
               HttpUtil.isIPV4Address( getUserPrincipal().getName() );
    }

    /** {@inheritDoc} */
    @Override
    public Principal getLoginPrincipal() {
        return loginPrincipal;
    }

    /** {@inheritDoc} */
    @Override
    public Principal getUserPrincipal() {
        return userPrincipal;
    }

    /** {@inheritDoc} */
    @Override
    public String antiCsrfToken() {
        return antiCsrfToken;
    }

    /** {@inheritDoc} */
    @Override
    public Locale getLocale() {
        return cachedLocale;
    }

    /** {@inheritDoc} */
    @Override
    public void addMessage( final String message ) {
        messages.add( SessionMessages.ALL, message );
    }

    /** {@inheritDoc} */
    @Override
    public void addMessage( final String topic, final String message ) {
        messages.add( topic, message );
    }

    /** {@inheritDoc} */
    @Override
    public void clearMessages() {
        messages.clear();
    }

    /** {@inheritDoc} */
    @Override
    public void clearMessages( final String topic ) {
        messages.clear( topic );
    }

    /** {@inheritDoc} */
    @Override
    public String[] getMessages() {
        return messages.get( SessionMessages.ALL );
    }

    /** {@inheritDoc} */
    @Override
    public String[] getMessages( final String topic ) {
        return messages.get( topic );
    }

    /** {@inheritDoc} */
    @Override
    public Principal[] getPrincipals() {

        return subject.getPrincipals().stream().filter(AuthenticationManager::isUserPrincipal).toArray(Principal[]::new);
    }

    /** {@inheritDoc} */
    @Override
    public Principal[] getRoles() {
        final Set< Principal > roles = new HashSet<>();

        // Add all the Roles possessed by the Subject directly
        roles.addAll( subject.getPrincipals( Role.class ) );

        // Add all the GroupPrincipals possessed by the Subject directly
        roles.addAll( subject.getPrincipals( GroupPrincipal.class ) );

        if( isAdministrationWithheld() ) {
            roles.removeIf( AdministrationLimit::isAdministrators );
        }

        // Return a defensive copy
        final Principal[] roleArray = roles.toArray( new Principal[0] );
        Arrays.sort( roleArray, WikiPrincipal.COMPARATOR );
        return roleArray;
    }

    /** {@inheritDoc} */
    @Override
    public boolean hasPrincipal( final Principal principal ) {
        return subject.getPrincipals().contains( principal )
                && !( AdministrationLimit.isAdministrators( principal ) && isAdministrationWithheld() );
    }

    /**
     * Listens for WikiEvents generated by source objects such as the GroupManager, UserManager or AuthenticationManager. This method adds
     * Principals to the private Subject managed by the WikiSession.
     *
     * <p>Invariant relied on by {@link com.wikantik.auth.SessionEventDispatcher}, which routes rather than broadcasts:
     * an event whose target is a session (or, for profile events, whose source is) changes only that session. Only an
     * event naming no session, such as a group change, may change any session.</p>
     *
     * @see com.wikantik.event.WikiEventListener#actionPerformed(WikiEvent)
     */
    @Override
    public void actionPerformed( final WikiEvent event ) {
        SessionEventHandler.handle( this, event );
    }

    /**
     * Moves this session into a login state: sets the status, adopts the login principal as both login and user principal,
     * and replaces all principals with the login principal plus {@link Role#ALL} and the given status role.
     */
    void establishLogin( final String newStatus, final Principal login, final Role statusRole ) {
        status = newStatus;
        loginPrincipal = login;
        userPrincipal = loginPrincipal;
        final Set< Principal > principals = subject.getPrincipals();
        principals.clear();
        principals.add( loginPrincipal );
        principals.add( Role.ALL );
        principals.add( statusRole );
    }

    /**
     * Replaces the login principal after a profile rename: all principals are cleared and rebuilt as the new login principal
     * plus {@link Role#ALL} and {@link Role#AUTHENTICATED}. Status and user principal are left for the profile re-injection.
     */
    void replaceLoginPrincipal( final Principal login ) {
        loginPrincipal = login;
        final Set< Principal > principals = subject.getPrincipals();
        principals.clear();
        principals.add( loginPrincipal );
        principals.add( Role.ALL );
        principals.add( Role.AUTHENTICATED );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isAdministrationWithheld() {
        final AdministrationLimit limit = administration;
        return limit != null && limit.isOver();
    }

    /** Sets until when this session may administer; null: as long as it lasts. */
    public void limitAdministration( final AdministrationLimit limit ) {
        administration = limit;
    }

    /** {@inheritDoc} */
    @Override
    public void invalidate() {
        subject.getPrincipals().clear();
        subject.getPrincipals().add( WikiPrincipal.GUEST );
        subject.getPrincipals().add( Role.ANONYMOUS );
        subject.getPrincipals().add( Role.ALL );
        userPrincipal = WikiPrincipal.GUEST;
        loginPrincipal = WikiPrincipal.GUEST;
    }

    /**
     * Injects GroupPrincipal objects into the user's Principal set based on the groups the user belongs to. For Groups, the algorithm
     * first calls the {@link GroupManager#getRoles()} to obtain the array of GroupPrincipals the authorizer knows about. Then, the
     * method {@link GroupManager#isUserInRole(Session, Principal)} is called for each Principal. If the user is a member of the
     * group, an equivalent GroupPrincipal is injected into the user's principal set. Existing GroupPrincipals are flushed and replaced.
     * This method should generally be called after a user's {@link com.wikantik.auth.user.UserProfile} is saved. If the wiki session
     * is null, or there is no matching user profile, the method returns silently.
     */
    void injectGroupPrincipals() {
        SessionProfilePrincipals.injectGroups( subject,
                () -> groupManager != null ? groupManager : AuthSubsystemBridge.fromLegacyEngine( engine ).groups(), this );
    }

    /**
     * Adds Principal objects to the Subject that correspond to the logged-in user's profile attributes for the wiki name, full name
     * and login name. These Principals will be WikiPrincipals, and they will replace all other WikiPrincipals in the Subject. <em>Note:
     * this method is never called during anonymous or asserted sessions.</em>
     */
    void injectUserProfilePrincipals() {
        // Search for the user profile
        final String searchId = loginPrincipal.getName();
        if ( searchId == null ) {
            // Oh dear, this wasn't an authenticated user after all
            LOG.info("Refresh principals failed because WikiSession had no user Principal; maybe not logged in?");
            return;
        }

        // Look up the user and go get the new Principals
        final UserManager um = userManager != null ? userManager : AuthSubsystemBridge.fromLegacyEngine( engine ).users();
        userPrincipal = SessionProfilePrincipals.inject( subject, searchId, userPrincipal, um.getUserDatabase() );
    }

    /**
     * Re-reads this authenticated session's full-name and wiki-name principals after the user's profile was saved
     * <em>outside</em> this session (self-service REST edit, admin edit, SCIM): the stale name principals are dropped, the user
     * principal is reset to the login principal and the profile is re-injected, so {@link #getUserPrincipal()} reports the new
     * display name at once. The login principal, roles and group principals are untouched. No-op unless authenticated.
     */
    public void refreshUserProfile() {
        if ( !isAuthenticated() || loginPrincipal == null ) {
            return;
        }
        subject.getPrincipals().removeIf( SessionProfilePrincipals::isProfileName );
        userPrincipal = loginPrincipal;
        injectUserProfilePrincipals();
    }

    /** {@inheritDoc} */
    @Override
    public String getStatus() {
        return status;
    }

    /** {@inheritDoc} */
    @Override
    public Subject getSubject() {
        return subject;
    }

    /**
     * Removes the wiki session associated with the user's HTTP request from the cache of wiki sessions, typically as part of a
     * logout process.
     *
     * @param engine the wiki engine
     * @param request the user's HTTP request
     */
    public static void removeWikiSession( final Engine engine, final HttpServletRequest request ) {
        if ( engine == null || request == null ) {
            throw new IllegalArgumentException( "Request or engine cannot be null." );
        }
        RequestScopedSessions.close( request );
        // Only a session that exists: looking one up must not create it.
        java.util.Optional.ofNullable( request.getSession( false ) ).ifPresent( SessionMonitor.getInstance( engine )::remove );
        guestSession.remove();
    }

    /**
     * Clears the thread-local guest session for the current thread. Called
     * during webapp shutdown from the servlet context listener to prevent
     * Tomcat from reporting a ThreadLocal leak for the container thread.
     */
    public static void removeCurrentGuestSession() {
        guestSession.remove();
    }

    /**
     * <p>Static factory method that returns the Session object associated with the current HTTP request. This method looks up
     * the associated HttpSession in an internal WeakHashMap and attempts to retrieve the WikiSession. If not found, one is created.
     * This method is guaranteed to always return a Session, although the authentication status is unpredictable until the user
     * attempts to log in. If the servlet request parameter is <code>null</code>, a synthetic {@link #guestSession(Engine)} is
     * returned.</p>
     * <p>When a session is created, this method attaches a WikiEventListener to the GroupManager, UserManager and AuthenticationManager,
     * so that changes to users, groups, logins, etc. are detected automatically.</p>
     *
     * @param engine the engine
     * @param request the servlet request object
     * @return the existing (or newly created) session
     */
    public static Session getWikiSession( final Engine engine, final HttpServletRequest request ) {
        if ( request == null ) {
            LOG.debug( "Looking up WikiSession for NULL HttpRequest: returning guestSession()" );
            return staticGuestSession( engine );
        }

        // A stateless Basic-auth request carries its own request-scoped session (BasicAuthFilter): it wins for the
        // whole request, so no HttpSession is created for it.
        final Session scoped = RequestScopedSessions.find( engine, request );
        if ( scoped != null ) {
            return scoped;
        }

        // Fast path: fully-anonymous requests (crawlers, API readers, unauthenticated page views)
        // carry no existing session, no principal, and none of the identity-bearing cookies.
        // Creating a 60-minute HttpSession + SessionMonitor entry for every such request is the
        // confirmed root cause of the ~560K-session accumulation seen under sustained load.
        // Return the per-thread transient guest instead — no HttpSession is created and nothing
        // is registered in SessionMonitor.
        if ( !SessionRequestClassifier.needsPersistentSession( request ) ) {
            final WikiSession guest = ( WikiSession )staticGuestSession( engine );
            guest.cachedLocale = request.getLocale();
            return guest;
        }

        // Look for a WikiSession associated with the user's Http Session and create one if it isn't there yet.
        final HttpSession session = request.getSession();
        final SessionMonitor monitor = SessionMonitor.getInstance( engine );
        final WikiSession wikiSession = ( WikiSession )monitor.find( session );

        // Attach reference to wiki engine
        wikiSession.engine = engine;
        wikiSession.cachedLocale = request.getLocale();
        return wikiSession;
    }

    /**
     * Static factory method that creates a new "guest" session containing a single user Principal
     * {@link com.wikantik.auth.WikiPrincipal#GUEST}, plus the role principals {@link Role#ALL} and {@link Role#ANONYMOUS}. This
     * method also adds the session as a listener for GroupManager, AuthenticationManager and UserManager events.
     *
     * @param engine the wiki engine
     * @return the guest wiki session
     */
    public static Session guestSession( final Engine engine ) {
        // Resolve managers once here and store them on the session for later use.
        final GroupManager groupMgr = AuthSubsystemBridge.fromLegacyEngine( engine ).groups();
        final AuthenticationManager authMgr = AuthSubsystemBridge.fromLegacyEngine( engine ).authentication();
        final UserManager userMgr = AuthSubsystemBridge.fromLegacyEngine( engine ).users();

        final WikiSession session = new WikiSession( groupMgr, userMgr, authMgr );
        session.engine = engine;
        session.invalidate();
        session.antiCsrfToken = UUID.randomUUID().toString();

        // Register the session with the per-engine SessionEventDispatcher. The
        // dispatcher is registered as a listener on the three managers EXACTLY
        // ONCE per engine; this `register` call is a single weak-set add, so the
        // managers' listener lists do not grow with anonymous HTTP traffic. The
        // dispatcher routes an event that names a session (login/principal target,
        // profile source) to that session alone and broadcasts only group events;
        // see actionPerformed for the invariant.
        com.wikantik.auth.SessionEventDispatcher
            .forEngine( engine, groupMgr, authMgr, userMgr )
            .register( session );

        return session;
    }

    /**
     * A guest session for reading on behalf of a coding agent. It is a guest in every respect but one: the
     * private-cluster rule does not hide pages from it when the permission asked for is {@code view}
     * ({@code com.wikantik.auth.PrivateClusterAccess}). A page's own access rules still apply to it as to any guest.
     *
     * <p>Hand it out only for a caller whose API key covers {@code ApiKeyService.Scope.MCP_AGENT}, and never bind it to
     * a request or an HTTP session.</p>
     *
     * @param engine the wiki engine
     * @return a new agent-reader session
     */
    public static Session agentReaderSession( final Engine engine ) {
        final WikiSession session = ( WikiSession ) guestSession( engine );
        session.agentReader = true;
        return session;
    }

    /** @return whether this session came from {@link #agentReaderSession} */
    public boolean isAgentReader() {
        return agentReader;
    }

    /**
     *  Returns a static guest session, which is available for this thread only.  This guest session is used internally whenever
     *  there is no HttpServletRequest involved, but the request is done e.g. when embedding JSPWiki code.
     *
     *  @param engine Engine for this session
     *  @return A static WikiSession which is shared by all in this same Thread.
     */
    // The guest session is cached per thread and replaced when the caller's engine differs.
    private static Session staticGuestSession( final Engine engine ) {
        Session session = guestSession.get();
        // The cached guest must belong to the CALLER's engine: a thread that has
        // served engine A must not hand A's guest (with A's manager references,
        // possibly from a stopped engine) to engine B. Cross-engine leakage made
        // permission filters silently drop rows and session lookups fail on the
        // wrong engine in multi-engine hosts and forked test JVMs.
        if( !( session instanceof WikiSession ws ) || ws.engine != engine ) {
            session = guestSession( engine );
            guestSession.set( session );
        }

        return session;
    }

}
