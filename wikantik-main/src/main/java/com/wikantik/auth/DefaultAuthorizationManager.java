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
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.auth.acl.AclManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.permissions.PermissionChecks;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiSecurityEvent;
import com.wikantik.i18n.InternationalizationManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.preferences.Preferences;
import com.wikantik.util.ClassUtil;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.Permission;
import java.security.Principal;
import java.security.PrivilegedAction;
import java.text.MessageFormat;
import java.util.Collection;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.function.LongSupplier;

import static com.wikantik.auth.acl.DefaultAclManager.LOCKED_PRINCIPAL;


/**
 * <p>Default implementation for {@link AuthorizationManager}</p>
 * {@inheritDoc}
 *
 * <p>See the {@link #checkPermission(Session, Permission)} and {@link #hasRoleOrPrincipal(Session, Principal)} methods for more
 * information on the authorization logic.</p>
 *
 * <p>The manager is a facade over package-private collaborators, each owning one rule and its state:
 * {@link AccessDecider} (the ordered allow/deny decision), {@link StaticSecurityPolicy} (database or file policy),
 * {@link BootstrapAdminOverride}, {@link PrivateClusterAccess} (the single private-cluster gate),
 * {@link PrincipalResolution} (ACL names and user-principal matching) and {@link ManagerLookup} (lazily resolved
 * managers). Collaborators call the overridable steps back on the manager passed to them, never on a captured one.</p>
 * @since 2.3
 * @see AuthenticationManager
 */
public class DefaultAuthorizationManager implements AuthorizationManager {

    private static final Logger LOG = LogManager.getLogger( DefaultAuthorizationManager.class );

    /** Table name for database-backed policy grants — see {@code bin/db/migrations/V003__policy_grants.sql}. */
    static final String POLICY_TABLE = "policy_grants";

    /** Property name for the bootstrap admin override. When set, the named user bypasses all policy checks. */
    public static final String PROP_BOOTSTRAP_ADMIN = "wikantik.admin.bootstrap";

    /** Property name for the bootstrap admin override TTL in seconds. Default: 24 hours. */
    public static final String PROP_BOOTSTRAP_MAX_AGE = "wikantik.admin.bootstrap.maxAgeSeconds";

    /** Default lifetime for the bootstrap admin override — 24 hours. */
    public static final long DEFAULT_BOOTSTRAP_MAX_AGE_SECONDS = 86400L;

    private Authorizer authorizer;

    // Manager dependencies — bound in initialize() (production) or supplied by the test constructor
    private final ManagerLookup managers;

    private final StaticSecurityPolicy staticPolicy = new StaticSecurityPolicy();

    private final BootstrapAdminOverride bootstrap = new BootstrapAdminOverride();

    private final PrivateClusterAccess privateClusters;

    private final AccessDecider decider;

    /**
     * Constructs a new DefaultAuthorizationManager instance.
     * Required for SPI/reflection instantiation.
     */
    public DefaultAuthorizationManager() {
        this( new ManagerLookup() );
    }

    /**
     * Package-private constructor for unit testing — injects manager dependencies directly,
     * bypassing the SPI {@link #initialize(Engine, Properties)} path.
     */
    DefaultAuthorizationManager( final Engine engine,
                                 final PageManager pageManager,
                                 final AclManager aclManager,
                                 final GroupManager groupManager,
                                 final UserManager userManager ) {
        this( new ManagerLookup( engine, pageManager, aclManager, groupManager, userManager ) );
    }

    private DefaultAuthorizationManager( final ManagerLookup managers ) {
        this.managers = managers;
        this.privateClusters = new PrivateClusterAccess( managers );
        this.decider = new AccessDecider( managers, bootstrap, privateClusters );
    }

    /** {@inheritDoc} */
    @Override
    public boolean checkPermission( final Session session, final Permission permission ) {
        final AccessDecider.Decision d = decider.decide( this, session, permission );
        final Principal user = ( session == null ) ? null : session.getLoginPrincipal();
        if ( d.allowed() ) {
            fireEvent( WikiSecurityEvent.ACCESS_ALLOWED, user, permission );
        } else {
            fireEvent( WikiSecurityEvent.ACCESS_DENIED, user, permission,
                    AccessDecider.deniedAttributes( session, d.reason() ) );
        }
        return d.allowed();
    }

    /** {@inheritDoc} */
    @Override
    public boolean isPermitted( final Session session, final Permission permission ) {
        return decider.decide( this, session, permission ).allowed();
    }

    /** {@inheritDoc}
     * <p>Fast path: one blanket {@code <wiki>:*} view check per call; pages with no ACL are then viewable without any
     * per-page policy evaluation; see {@link AccessDecider#filterViewable} for the correctness argument. */
    @Override
    public Set< String > filterViewable( final Session session, final Collection< String > pageNames ) {
        return decider.filterViewable( this, session, pageNames );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isPrivateClusterText( final String pageText ) {
        return privateClusters.isPrivateText( pageText );
    }

    /** {@inheritDoc}
     * <p>Administrators ({@code AllPermission}, or the bootstrap administrator) are let in, as the decision lets
     * them in before the rule is consulted; so are members of the viewer groups. */
    @Override
    public boolean isHiddenByPrivateClusterText( final Session session, final String pageText ) {
        return decider.isHiddenByPrivateClusterText( this, session, pageText );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isHiddenByPrivateCluster( final Session session, final String pageName ) {
        return decider.isHiddenByPrivateCluster( this, session, pageName );
    }

    /** {@inheritDoc} */
    @Override
    public Authorizer getAuthorizer() throws WikiSecurityException {
        if ( authorizer != null ) {
            return authorizer;
        }
        throw new WikiSecurityException( "Authorizer did not initialize properly. Check the logs." );
    }

    /** {@inheritDoc} */
    @Override
    public boolean hasRoleOrPrincipal( final Session session, final Principal principal ) {
        // If either parameter is null, always deny; and no session ever holds the principal of a locked page's ACL
        if( session == null || principal == null || principal == LOCKED_PRINCIPAL ) {
            return false;
        }

        // If principal is role, delegate to isUserInRole
        if( AuthenticationManager.isRolePrincipal( principal ) ) {
            return isUserInRole( session, principal );
        }

        // We must be looking for a user principal, assuming that the user has been properly logged in.
        if( session.isAuthenticated() && AuthenticationManager.isUserPrincipal( principal ) ) {
            return PrincipalResolution.matchesUserPrincipal( session, principal );
        }
        return false;
    }

    /** {@inheritDoc} */
    @Override
    public boolean hasAccess( final Context context, final HttpServletResponse response, final boolean redirect ) throws IOException {
        final boolean allowed = checkPermission( context.getWikiSession(), context.requiredPermission() );

        // Stash the wiki context
        if ( context.getHttpRequest() != null && context.getHttpRequest().getAttribute( Context.ATTR_CONTEXT ) == null ) {
            context.getHttpRequest().setAttribute( Context.ATTR_CONTEXT, context );
        }

        // If access not allowed, redirect
        if( !allowed && redirect ) {
            final ResourceBundle rb = Preferences.getBundle( context, InternationalizationManager.CORE_BUNDLE );
            final Principal currentUser  = context.getWikiSession().getUserPrincipal();
            final String pageurl = context.getPage().getName();
            if( context.getWikiSession().isAuthenticated() ) {
                LOG.info( "User {} has no access - forbidden (permission={})", currentUser.getName(), context.requiredPermission() );
                context.getWikiSession().addMessage( MessageFormat.format( rb.getString( "security.error.noaccess.logged" ), context.getName()) );
            } else {
                LOG.info( "User {} has no access - redirecting (permission={})", currentUser.getName(), context.requiredPermission() );
                context.getWikiSession().addMessage( MessageFormat.format( rb.getString( "security.error.noaccess" ), context.getName() ) );
            }
            response.sendRedirect( managers.engine().getURL( ContextEnum.WIKI_LOGIN.getRequestContext(), pageurl, null ) );
        }
        return allowed;
    }

    /**
     * {@inheritDoc}
     *
     * Expects to find property 'wikantik.authorizer' with a valid Authorizer implementation name to take care of role lookup operations.
     */
    @Override
    public void initialize( final Engine engine, final Properties properties ) throws WikiException {
        managers.bind( engine );
        // Note: the managers are resolved lazily by ManagerLookup
        // because AuthorizationManager is initialized before UserManager, GroupManager,
        // and AclManager in the WikiEngine boot sequence.
        LOG.info( "Initializing AuthorizationManager - anonymous access will be blocked until initialization completes" );

        //  JAAS authorization continues
        authorizer = getAuthorizerImplementation( properties );
        authorizer.initialize( engine, properties );

        staticPolicy.initialize( engine, properties );
        bootstrap.configureFrom( properties );
        privateClusters.configure( properties );
        decider.configure( properties );
    }

    /**
     * Activates the bootstrap admin override for {@code admin} for the next
     * {@code maxAgeSeconds}. A blank or null {@code admin} clears the override.
     * Package-private so tests can configure it without going through
     * {@link #initialize(Engine, Properties)}.
     */
    void configureBootstrap( final String admin, final long maxAgeSeconds ) {
        bootstrap.configure( admin, maxAgeSeconds );
    }

    /**
     * Installs a custom clock source for deterministic tests of the bootstrap
     * override expiry. Package-private by design.
     */
    void setClock( final LongSupplier clock ) {
        bootstrap.setClock( clock );
    }

    /** Installs the private-cluster gate directly (tests using the injecting constructor). Package-private by design. */
    void setPrivateClusterGate( final PrivateClusterGate gate ) {
        privateClusters.setGate( gate );
    }

    /** The bootstrap admin override (tests). Package-private by design. */
    BootstrapAdminOverride bootstrapOverride() {
        return bootstrap;
    }

    /** The static security policy (tests). Package-private by design. */
    StaticSecurityPolicy staticPolicy() {
        return staticPolicy;
    }

    /**
     * Attempts to locate and initialize an Authorizer to use with this manager. Throws a WikiException if no entry is found, or if one
     * fails to initialize.
     *
     * @param props wikantik.properties, containing a 'wikantik.authorization.provider' class name.
     * @return an Authorizer used to get page authorization information.
     * @throws WikiException if there are problems finding the authorizer implementation.
     */
    private Authorizer getAuthorizerImplementation( final Properties props ) throws WikiException {
        final String authClassName = props.getProperty( PROP_AUTHORIZER, DEFAULT_AUTHORIZER );
        return locateImplementation( authClassName );
    }

    private Authorizer locateImplementation( final String clazz ) throws WikiException {
        if ( clazz != null ) {
            try {
                return ClassUtil.buildInstance( "com.wikantik.auth.authorize", clazz );
            } catch( final ReflectiveOperationException e ) {
                LOG.fatal( "Authorizer {} cannot be instantiated", clazz, e );
                throw new WikiException( "Authorizer " + clazz + " cannot be instantiated", e );
            }
        }

        throw new NoRequiredPropertyException( "Unable to find a " + PROP_AUTHORIZER + " entry in the properties.", PROP_AUTHORIZER );
    }

    /** {@inheritDoc} */
    @Override
    public boolean allowedByLocalPolicy( final Principal[] principals, final Permission permission ) {
        return staticPolicy.allows( principals, permission, this.getClass().getClassLoader() );
    }

    /** {@inheritDoc} */
    @Override
    public boolean isWithheldAdministrator( final Session session ) {
        if( session == null || !session.isAdministrationWithheld() ) {
            return false;
        }
        final Permission everything = new AllPermission( managers.engine().getApplicationName() );
        final Principal[] roles = session.getSubject().getPrincipals().stream()
                .filter( AuthenticationManager::isRolePrincipal ).toArray( Principal[]::new );
        return bootstrap.names( session ) || allowedByLocalPolicy( roles, everything )
                || session.isAuthenticated() && allowedByLocalPolicy( staticPolicy.userGrantPrincipals( session ), everything );
    }

    /** What the policy allows a session from which administration is withheld: all that does not come from full rights. */
    private boolean allowedToReader( final Session session, final Permission permission ) {
        final ClassLoader loader = getClass().getClassLoader();
        return !AdministrationLimit.isAdministration( permission )
                && ( staticPolicy.allows( session.getRoles(), permission, loader, false )
                    || session.isAuthenticated() && staticPolicy.allows( staticPolicy.userGrantPrincipals( session ), permission, loader, false ) );
    }

    /** {@inheritDoc} */
    @Override
    public boolean checkStaticPermission( final Session session, final Permission permission ) {
        // Non-JSPWiki permissions (like PropertyPermission used as DUMMY_PERMISSION in WikiContext)
        // are always allowed. JSPWiki's local policy only handles wiki-specific permissions.
        return !PermissionChecks.isJSPWikiPermission( permission ) || Session.doPrivileged( session, ( PrivilegedAction< Boolean > )() -> {
            // Check the local policy - check each Role/Group and User Principal
            // Note: JVM-wide security policy via AccessController is deprecated and removed.
            // JSPWiki now relies solely on its local policy for authorization.
            // User-principal grants apply only to authenticated sessions; an asserted (remembered-name)
            // session is limited to its roles.
            if( session.isAdministrationWithheld() ) {
                return allowedToReader( session, permission );
            }
            if ( allowedByLocalPolicy( session.getRoles(), permission )
                    || ( session.isAuthenticated() && allowedByLocalPolicy( staticPolicy.userGrantPrincipals( session ), permission ) ) ) {
                return Boolean.TRUE;
            }
            return Boolean.FALSE;
        } );
    }

    /**
     * {@inheritDoc}
     * <p>A user is found by login name only. Full and wiki names are editable profile data, so they
     * never name an account: an ACL that used one would grant whoever holds the name at the time it is
     * read. A name that is neither a role, a group nor a login stays unresolved; it then matches only
     * a session whose login is exactly that name (a container user with no profile row), see
     * {@link PrincipalResolution}.</p>
     */
    @Override
    public Principal resolvePrincipal( final String name ) {
        return PrincipalResolution.resolve( name, authorizer, managers );
    }

    /** Returns the DatabasePolicy instance, or null if using file-based policy. */
    public DatabasePolicy getDatabasePolicy() {
        return staticPolicy.databasePolicy();
    }

    // events processing .......................................................

    /** {@inheritDoc} */
    @Override
    public synchronized void addWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.addWikiEventListener( this, listener );
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void removeWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.removeWikiEventListener( this, listener );
    }

}
