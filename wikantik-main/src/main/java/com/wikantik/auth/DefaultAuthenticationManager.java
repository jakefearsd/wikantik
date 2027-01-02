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

import com.github.benmanes.caffeine.cache.Ticker;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.authorize.WebContainerAuthorizer;
import com.wikantik.auth.login.AnonymousLoginModule;
import com.wikantik.auth.login.CookieAssertionLoginModule;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.auth.login.SsoLogin;
import com.wikantik.auth.login.UserDatabaseLoginModule;
import com.wikantik.auth.login.WebContainerCallbackHandler;
import com.wikantik.auth.login.WebContainerLoginModule;
import com.wikantik.auth.login.WikiCallbackHandler;
import com.wikantik.auth.sso.SSOConfig;
import com.wikantik.auth.sso.SSOConfigHolder;
import com.wikantik.auth.sso.SSOLoginModule;
import com.wikantik.auth.sso.SsoRefusal;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiSecurityEvent;
import com.wikantik.util.ClassUtil;
import com.wikantik.util.TextUtil;

import javax.security.auth.Subject;
import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.login.LoginException;
import javax.security.auth.spi.LoginModule;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;


/**
 * Default implementation for {@link AuthenticationManager}
 *
 * {@inheritDoc}
 * 
 * @since 2.3
 */
public class DefaultAuthenticationManager implements AuthenticationManager {

    /** How long a failed login attempt keeps counting towards the throttle delay: ten minutes. */
    private static final long FAILED_LOGIN_WINDOW_MILLIS = 10 * 60 * 1_000L;

    /** Upper bound of the throttle delay applied to a login: 20 seconds. */
    private static final long MAX_LOGIN_DELAY_MILLIS = 20 * 1_000L;

    private static final Logger LOG = LogManager.getLogger( DefaultAuthenticationManager.class );

    /** Empty Map passed to JAAS {@link #doJAASLogin(Class, CallbackHandler, Map)} method. */
    protected static final Map< String, String > EMPTY_MAP = Map.of();

    /** Class (of type LoginModule) to use for custom authentication. */
    protected Class< ? extends LoginModule > loginModuleClass = UserDatabaseLoginModule.class;

    /** Options passed to {@link LoginModule#initialize(Subject, CallbackHandler, Map, Map)};
     * initialized by {@link #initialize(Engine, Properties)}. */
    protected final Map< String, String > loginModuleOptions = new HashMap<>();

    /** The default {@link LoginModule} class name to use for custom authentication. */
    private static final String DEFAULT_LOGIN_MODULE = "com.wikantik.auth.login.UserDatabaseLoginModule";

    /** Empty principal set. */
    private static final Set<Principal> NO_PRINCIPALS = Set.of();

    /** Whether cookies may assert (not prove) an identity; set from {@code PROP_ALLOW_COOKIE_ASSERTIONS} by {@link #initialize}. */
    private volatile boolean allowsCookieAssertions = true;

    private volatile boolean throttleLogins = true;

    /** Whether cookies may authenticate a user; set from {@code PROP_ALLOW_COOKIE_AUTH} by {@link #initialize}. */
    private volatile boolean allowsCookieAuthentication;

    private Engine engine;

    // Manager dependency — populated lazily via authorizationManager() or via test constructor
    private AuthorizationManager authorizationManager;

    /** If true, logs the IP address of the editor */
    private boolean storeIPAddress = true;

    /** Recent failed password logins per login name; drives the brute-force throttle delay. */
    private final LoginAttemptTracker failedLoginAttempts =
            new LoginAttemptTracker( FAILED_LOGIN_WINDOW_MILLIS, MAX_LOGIN_DELAY_MILLIS, Ticker.systemTicker() );

    /**
     * Default no-arg constructor required for SPI/reflection instantiation.
     */
    public DefaultAuthenticationManager() {
    }

    /**
     * Package-private constructor for unit testing — injects manager dependencies directly,
     * bypassing the SPI {@link #initialize(Engine, Properties)} path.
     */
    DefaultAuthenticationManager( final Engine engine, final AuthorizationManager authorizationManager ) {
        this.engine = engine;
        this.authorizationManager = authorizationManager;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void initialize( final Engine engine, final Properties props ) throws WikiException {
        this.engine = engine;
        storeIPAddress = TextUtil.getBooleanProperty( props, PROP_STOREIPADDRESS, storeIPAddress );

        // Should we allow cookies for assertions? (default: yes)
        allowsCookieAssertions = TextUtil.getBooleanProperty( props, PROP_ALLOW_COOKIE_ASSERTIONS,true );

        // Should we allow cookies for authentication? (default: no)
        allowsCookieAuthentication = TextUtil.getBooleanProperty( props, PROP_ALLOW_COOKIE_AUTH, false );

        // Should we throttle logins? (default: yes)
        throttleLogins = TextUtil.getBooleanProperty( props, PROP_LOGIN_THROTTLING, true );

        // Look up the LoginModule class
        final String loginModuleClassName = TextUtil.getStringProperty( props, PROP_LOGIN_MODULE, DEFAULT_LOGIN_MODULE );
        try {
            loginModuleClass = ClassUtil.findClass( "", loginModuleClassName );
        } catch( final ClassNotFoundException e ) {
            LOG.error( e.getMessage(), e );
            throw new WikiException( "Could not instantiate LoginModule class.", e );
        }

        // Initialize the LoginModule options
        initLoginModuleOptions( props );

        // Initialize SSO configuration if enabled
        initSSOConfig( engine, props );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isContainerAuthenticated() {
        try {
            final Authorizer authorizer = authorizationManager().getAuthorizer();
            if ( authorizer instanceof WebContainerAuthorizer wca ) {
                 return wca.isContainerAuthorized();
            }
        } catch ( final WikiException e ) {
            // Not fatal — the caller treats "false" as "not container-authenticated" — but a
            // missing/broken Authorizer is a configuration problem worth seeing in the log.
            LOG.warn( "Could not resolve the Authorizer while checking container authentication; "
                    + "treating the request as not container-authenticated: {}", e.getMessage(), e );
        }
        return false;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean login( final HttpServletRequest request ) throws WikiSecurityException {
        final HttpSession httpSession = request.getSession();
        final Session session = SessionMonitor.getInstance( engine ).find( httpSession );
        CallbackHandler handler = null;
        final Map< String, String > options = EMPTY_MAP;

        // If user not authenticated, check if SSO, container, or cookie authenticated them
        if ( !session.isAuthenticated() ) {
            // Create a callback handler
            handler = new WebContainerCallbackHandler( engine, request );
            attemptContainerOrSsoLogin( session, request, handler, options );
        }

        // If user still not authenticated, check if assertion cookie was supplied
        if ( !session.isAuthenticated() && allowsCookieAssertions() ) {
            // Execute the cookie assertion login module
            final Set< Principal > principals = doJAASLogin( CookieAssertionLoginModule.class, handler, options );
            if (!principals.isEmpty()) {
                fireEvent( WikiSecurityEvent.LOGIN_ASSERTED, getLoginPrincipal( principals ), session);
            }
        }

        // If user still anonymous, use the remote address
        if( session.isAnonymous() ) {
            final Set< Principal > principals = doJAASLogin( AnonymousLoginModule.class, handler, options );
            if(!principals.isEmpty()) {
                fireEvent( WikiSecurityEvent.LOGIN_ANONYMOUS, getLoginPrincipal( principals ), session );
                return true;
            }
        }

        // Authenticated or asserted above: the session holds an identity, so the login succeeded.
        // Only if the session is still anonymous and the Anonymous login module failed, login failed!
        return !session.isAnonymous();
    }

    /**
     *  Tries SSO, then container, then cookie-authentication login modules in turn, and — if
     *  any succeeds — tells the {@link Session} about the resulting principals and injects the
     *  authorizer's roles. Split out of {@link #login(HttpServletRequest)} to keep that
     *  method's complexity in check.
     */
    private void attemptContainerOrSsoLogin( final Session session, final HttpServletRequest request, final CallbackHandler handler,
                                              final Map< String, String > options ) throws WikiSecurityException {
        // Try SSO login first if SSO is enabled
        final SSOConfig ssoConfig = SSOConfigHolder.getConfig( engine );
        Set< Principal > principals = NO_PRINCIPALS;
        AdministrationLimit administration = null;
        if( ssoConfig != null && ssoConfig.isEnabled() ) {
            principals = ssoLogin( ssoConfig, request, handler );
            if( principals.isEmpty() && request.getAttribute( SsoRefusal.REQUEST_ATTRIBUTE ) != null ) {
                return; // refused: an older remember-me cookie must not sign another account in instead
            }
            if( !principals.isEmpty() ) {
                administration = ssoConfig.administrationLimit( request, false ).orElse( null );
            }
        }

        // Execute the container login module, then (if that fails) the cookie auth module
        if( principals.isEmpty() ) {
            principals = doJAASLogin( WebContainerLoginModule.class, handler, options );
        }
        if (principals.isEmpty() && allowsCookieAuthentication() ) {
            principals = rememberMeLogin( ssoConfig, request, handler, options );
            if( !principals.isEmpty() && ssoConfig != null ) {
                administration = ssoConfig.administrationLimit( request, true ).orElse( null );
            }
        }

        // If the container logged the user in successfully, tell the Session (and add all the Principals)
        if (!principals.isEmpty()) {
            limitAdministration( session, administration ); // first, so that there is no moment with more rights
            establish( session, principals, LoginOrigin.container( request ) );
        }
    }

    private static void limitAdministration( final Session session, final AdministrationLimit limit ) {
        if( session instanceof WikiSession limited ) {
            limited.limitAdministration( limit );
        }
    }

    /** A single sign-on login, tied to its session at the identity provider; refused when that one has ended already. */
    private Set< Principal > ssoLogin( final SSOConfig ssoConfig, final HttpServletRequest request, final CallbackHandler handler )
            throws WikiSecurityException {
        final Set< Principal > principals = doJAASLogin( SSOLoginModule.class, handler, loginModuleOptions );
        if( principals.isEmpty() || ssoConfig.bindSignIn( request, getLoginPrincipal( principals ).getName() ) ) {
            return principals;
        }
        LOG.info( "Refused a single sign-on login: the person has signed out at the identity provider since" );
        request.setAttribute( SsoRefusal.REQUEST_ATTRIBUTE, SsoRefusal.ENDED );
        return NO_PRINCIPALS;
    }

    /** A remember-me login, tied to the session at the identity provider that its record came from, if any. */
    private Set< Principal > rememberMeLogin( final SSOConfig ssoConfig, final HttpServletRequest request,
            final CallbackHandler handler, final Map< String, String > options ) throws WikiSecurityException {
        final Set< Principal > principals = doJAASLogin( CookieAuthenticationLoginModule.class, handler, options );
        if( !principals.isEmpty() && ssoConfig != null && ssoConfig.isEnabled()
                && request.getAttribute( CookieAuthenticationLoginModule.SSO_LOGIN ) instanceof SsoLogin login
                && !ssoConfig.sessions().bindRestored( request, login, getLoginPrincipal( principals ).getName() ) ) {
            LOG.info( "Refused a remember-me login: the person has signed out at the identity provider" );
            return NO_PRINCIPALS;
        }
        return principals;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean login( final Session session, final HttpServletRequest request, final String username, final String password ) throws WikiSecurityException {
        if ( session == null ) {
            LOG.error( "No wiki session provided, cannot log in." );
            return false;
        }

        // Protect against brute-force password guessing if configured to do so.
        // Only FAILED attempts count towards the delay (counting successes would grow it to the
        // 20-second cap after ~14 legitimate logins). The bucket is cleared on a successful
        // authentication below.
        if ( throttleLogins ) {
            delayLogin( username );
        }

        final CallbackHandler handler = new WikiCallbackHandler( engine, null, username, password );

        // Execute the user's specified login module
        final Set< Principal > principals = doJAASLogin( loginModuleClass, handler, loginModuleOptions );
        if(!principals.isEmpty()) {
            // Clear the throttle bucket so subsequent legitimate logins are not delayed.
            clearLoginAttempts( username );
            establish( session, principals, LoginOrigin.credentials( request ) );
            limitAdministration( session, null ); // last: until here it may be another person's session

            return true;
        }
        // Notify listeners (e.g. WikiMetrics) that authentication failed. This mirrors the
        // (type, principal, session) shape used by the success events above; the attempted
        // login name is carried as the principal so listeners have context.
        fireEvent( WikiSecurityEvent.LOGIN_FAILED, new WikiPrincipal( username, WikiPrincipal.LOGIN_NAME ), session );
        // Track the failure so the next try is throttled; a single successful login resets the counter.
        registerFailedLogin( username );
        return false;
    }

    /**
     * What differs between the two login paths in {@link #establish}: which request (if any) the container is
     * asked about roles, and which request (if any) has its HTTP session id rotated. Two adjacent nullable
     * {@link HttpServletRequest} parameters were easy to swap, so the paths are named factories instead.
     *
     * @param roleRequest the request whose container roles are consulted when injecting roles, or {@code null}
     * @param rotatedRequest the request whose HTTP session id is rotated (session-fixation defence), or {@code null}
     */
    private record LoginOrigin( HttpServletRequest roleRequest, HttpServletRequest rotatedRequest ) {

        /** Container/SSO/cookie login: consult the container for roles, never rotate the session id. */
        static LoginOrigin container( final HttpServletRequest request ) {
            return new LoginOrigin( request, null );
        }

        /** Username/password login: rotate the session id, consult the authorizer only for roles. */
        static LoginOrigin credentials( final HttpServletRequest request ) {
            return new LoginOrigin( null, request );
        }
    }

    /**
     * The login success tail shared by every successful login: fires {@code LOGIN_AUTHENTICATED}, then one
     * {@code PRINCIPAL_ADD} per principal, optionally rotates the HTTP session id, then injects the
     * roles of the configured authorizer (see {@link RoleInjector}).
     *
     * @param session the session being logged in
     * @param principals the principals the login module produced; must not be empty
     * @param origin which login path this is (what to rotate, whom to ask about container roles)
     * @throws WikiSecurityException if the authorizer cannot be resolved
     */
    private void establish( final Session session, final Set< Principal > principals,
                            final LoginOrigin origin ) throws WikiSecurityException {
        LoginAuthenticatedEvent.fire( this, getLoginPrincipal( principals ), session, origin.rotatedRequest() );
        for( final Principal principal : principals ) {
            fireEvent( WikiSecurityEvent.PRINCIPAL_ADD, principal, session );
        }
        rotateSessionId( origin.rotatedRequest() );
        RoleInjector.inject( authorizationManager().getAuthorizer(), session, origin.roleRequest(),
                role -> fireEvent( WikiSecurityEvent.PRINCIPAL_ADD, role, session ) );
        LOG.debug( "Established login for {} ({} principal(s), session id {}).", getLoginPrincipal( principals ).getName(),
                   principals.size(), origin.rotatedRequest() != null ? "rotated" : "kept" );
    }

    /**
     * Session-fixation defense invoked after a successful authentication: rotates the HTTP session
     * ID via {@link HttpServletRequest#changeSessionId()} (which preserves the {@link HttpSession}
     * and its attributes, including the WikiSession) and remaps the {@link SessionMonitor} entry —
     * keyed by session ID — from the old ID to the new one. Without the remap the authenticated
     * session would be orphaned under the stale ID and the next lookup would mint a fresh guest.
     *
     * <p>No-ops when there is no request or no active session (e.g. unit-test/mock callers), or
     * when the container cannot rotate the ID.
     */
    private void rotateSessionId( final HttpServletRequest request ) {
        if ( request == null ) {
            return;
        }
        final HttpSession httpSession = request.getSession( false );
        if ( httpSession == null ) {
            return;
        }
        final String oldId = httpSession.getId();
        final String newId;
        try {
            newId = request.changeSessionId();
        } catch ( final IllegalStateException e ) {
            // No active session to rotate (already invalidated / no session) — nothing to defend.
            LOG.debug( "Session ID rotation skipped on login: {}", e.getMessage() );
            return;
        }
        SessionMonitor.getInstance( engine ).updateSessionId( oldId, newId );
    }

    /**
     *  Sleeps the calling thread when {@code username} has recent failed logins, to slow down password guessing.
     *  <p>
     *  The delay is 2^failedAttempts milliseconds (1.024 seconds after 10 failures), capped at {@link #MAX_LOGIN_DELAY_MILLIS}.
     *
     *  @param username The username that is being logged in
     */
    private void delayLogin( final String username ) {
        try {
            // No delay on the first attempt: only failed attempts (recorded by registerFailedLogin)
            // accumulate, so a login after a success-cleared bucket takes 0 ms.
            final long delay = failedLoginAttempts.delayMillis( username );
            if ( delay > 0 ) {
                LOG.debug( "Sleeping for {} ms to allow login.", delay );
                Thread.sleep( delay );
            }
        } catch( final InterruptedException e ) {
            // FALLTHROUGH is fine
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Registers a failed login attempt for throttling. Called when {@code doJAASLogin}
     * does not produce any principals.
     */
    private void registerFailedLogin( final String username ) {
        failedLoginAttempts.recordFailure( username );
    }

    /**
     * Clears all recorded failed login attempts for {@code username}. Called
     * after a successful authentication so the throttle does not penalise legitimate
     * users whose password is correct on the first try after several failures.
     */
    private void clearLoginAttempts( final String username ) {
        failedLoginAttempts.clear( username );
    }

    /** Visible for testing — returns the current attempt count for {@code username}. */
    int loginAttemptCount( final String username ) {
        return failedLoginAttempts.count( username );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void logout( final HttpServletRequest request ) {
        if( request == null ) {
            LOG.error( "No HTTP reqest provided; cannot log out." );
            return;
        }

        final HttpSession session = request.getSession( false );
        final String sid = ( session == null ) ? "(null)" : session.getId();
        LOG.debug( "Invalidating Session for session ID= {}", sid );
        // Retrieve the associated Session and clear the Principal set
        final Session wikiSession = Wiki.session().find( engine, request );
        final Principal originalPrincipal = wikiSession.getLoginPrincipal();
        wikiSession.invalidate();

        // Remove the wikiSession from the WikiSession cache
        Wiki.session().remove( engine, request );

        // We need to flush the HTTP session too
        if( session != null ) {
            session.invalidate();
        }

        // Log the event
        fireEvent( WikiSecurityEvent.LOGOUT, originalPrincipal, null );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean allowsCookieAssertions() {
        return allowsCookieAssertions;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean allowsCookieAuthentication() {
        return allowsCookieAuthentication;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set< Principal > doJAASLogin( final Class< ? extends LoginModule > clazz,
                                         final CallbackHandler handler,
                                         final Map< String, String > options ) throws WikiSecurityException {
        // Instantiate the login module
        final LoginModule loginModule;
        try {
            loginModule = ClassUtil.buildInstance( clazz );
        } catch( final ReflectiveOperationException e ) {
            throw new WikiSecurityException( e.getMessage(), e );
        }

        // Initialize the LoginModule
        final Subject subject = new Subject();
        loginModule.initialize( subject, handler, EMPTY_MAP, options );

        // Try to log in:
        boolean loginSucceeded = false;
        boolean commitSucceeded = false;
        try {
            loginSucceeded = loginModule.login();
            if( loginSucceeded ) {
                commitSucceeded = loginModule.commit();
            }
        } catch( final LoginException e ) {
            // Login or commit failed => NO_PRINCIPALS below, which the caller reports as an
            // auth failure. Logged at DEBUG, not WARN: a rejected credential is the normal,
            // high-frequency path here, and warning on every wrong password would flood the
            // log (and hand an anonymous caller a cheap way to grow it). Turning on debug for
            // this class is what distinguishes "bad password" from "login module misconfigured".
            LOG.debug( "JAAS login module {} refused the login: {}", clazz.getName(), e.getMessage(), e );
        }

        // If we successfully logged in & committed, return all the principals
        if( loginSucceeded && commitSucceeded ) {
            return subject.getPrincipals();
        }
        return NO_PRINCIPALS;
    }

    // events processing .......................................................

    /**
     * {@inheritDoc}
     */
    @Override
    public synchronized void addWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.addWikiEventListener( this, listener );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public synchronized void removeWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.removeWikiEventListener( this, listener );
    }

    // --- Lazy accessor for AuthorizationManager ---
    // AuthorizationManager is initialized in the same boot pass, so it is
    // always available by the time any of the login-related methods are called.
    // The test constructor populates the field eagerly so the engine is never consulted.

    private AuthorizationManager authorizationManager() {
        if ( authorizationManager == null ) {
            authorizationManager = com.wikantik.auth.subsystem.AuthSubsystemBridge.fromLegacyEngine( engine ).authorization();
        }
        return authorizationManager;
    }

    /**
     * Initializes the options Map supplied to the configured LoginModule every time it is invoked. The properties and values extracted from
     * <code>wikantik.properties</code> are of the form <code>wikantik.loginModule.options.<var>param</var> = <var>value</var>, where
     * <var>param</var> is the key name, and <var>value</var> is the value.
     *
     * @param props the properties used to initialize JSPWiki
     * @throws IllegalArgumentException if any of the keys are duplicated
     */
    private void initLoginModuleOptions( final Properties props ) {
        for( final Object key : props.keySet() ) {
            final String propName = key.toString();
            if( propName.startsWith( PREFIX_LOGIN_MODULE_OPTIONS ) ) {
                // Extract the option name and value
                final String optionKey = propName.substring( PREFIX_LOGIN_MODULE_OPTIONS.length() ).trim();
                if( !optionKey.isEmpty() ) {
                    final String optionValue = props.getProperty( propName );

                    // Make sure the key is unique before stashing the key/value pair
                    if ( loginModuleOptions.containsKey( optionKey ) ) {
                        throw new IllegalArgumentException( "JAAS LoginModule key " + propName + " cannot be specified twice!" );
                    }
                    loginModuleOptions.put( optionKey, optionValue );
                }
            }
        }
    }

    /**
     * Initializes the SSO configuration from properties, if SSO is enabled.
     *
     * @param engine the wiki engine
     * @param props the properties used to initialize JSPWiki
     */
    private void initSSOConfig( final Engine engine, final Properties props ) {
        final boolean ssoEnabled = TextUtil.getBooleanProperty( props, SSOConfig.PROP_SSO_ENABLED, false );
        if( ssoEnabled ) {
            // Read wikantik.baseURL from properties (full URL needed for SSO callbacks).
            // engine.getBaseURL() only returns the context path, not the full URL.
            String baseUrl = TextUtil.getStringProperty( props, "wikantik.baseURL", "" );
            if( baseUrl.isEmpty() ) {
                baseUrl = engine.getBaseURL();
                LOG.warn( "wikantik.baseURL not set. SSO callback URLs will be relative, which may cause OIDC redirect_uri mismatches. "
                        + "Set wikantik.baseURL in wikantik-custom.properties for proper SSO operation." );
            }
            // Remove trailing slash to avoid double slashes in callback URL
            if( baseUrl.endsWith( "/" ) ) {
                baseUrl = baseUrl.substring( 0, baseUrl.length() - 1 );
            }
            final String callbackUrl = baseUrl + SSOConfig.CALLBACK_PATH;
            final SSOConfig ssoConfig = new SSOConfig( props, callbackUrl );
            SSOConfigHolder.setConfig( engine, ssoConfig );
            // Bridge the wikantik.sso.identityClaim property into the JAAS option
            // the SSOLoginModule reads, so operators configure the identity claim in
            // one place. An explicit wikantik.loginModule.options.sso.identityClaim
            // (already loaded by initLoginModuleOptions) takes precedence.
            loginModuleOptions.putIfAbsent(
                com.wikantik.auth.sso.SSOLoginModule.OPTION_IDENTITY_CLAIM, ssoConfig.getIdentityClaim() );
            loginModuleOptions.putIfAbsent(
                com.wikantik.auth.sso.SSOLoginModule.OPTION_LINK_CLAIM, ssoConfig.getAccountLinkClaim() );
            // Bridge the claim-mapping properties (wikantik.sso.claimMapping.*) into the
            // JAAS options the SSOLoginModule actually reads. Without these, the module
            // falls back to its hard-coded defaults (e.g. preferred_username for the login
            // name) and the configured mappings are silently inert — which is how a Google
            // login, whose IdP sends no preferred_username, ended up keyed on the numeric
            // `sub`. Explicit wikantik.loginModule.options.* still take precedence.
            loginModuleOptions.putIfAbsent(
                com.wikantik.auth.sso.SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, ssoConfig.getClaimLoginName() );
            loginModuleOptions.putIfAbsent(
                com.wikantik.auth.sso.SSOLoginModule.OPTION_CLAIM_FULL_NAME, ssoConfig.getClaimFullName() );
            loginModuleOptions.putIfAbsent(
                com.wikantik.auth.sso.SSOLoginModule.OPTION_CLAIM_EMAIL, ssoConfig.getClaimEmail() );
            LOG.info( "SSO configuration initialized with callback URL: {}", callbackUrl );

            // Fail-loud reachability probe: the wiki fetches the OIDC discovery document
            // lazily on the first /sso/login, so a loss of outbound egress to the IdP
            // otherwise surfaces only as a generic "could not start single sign-on" for
            // end users. Run the same fetch once at boot (async — never blocks startup)
            // so an unreachable provider is obvious in the log. Only meaningful for OIDC.
            final String ssoType = props.getProperty( SSOConfig.PROP_SSO_TYPE, "oidc" );
            if( !"saml".equalsIgnoreCase( ssoType ) ) {
                final String discoveryUri = props.getProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI );
                new com.wikantik.auth.sso.OidcDiscoverySelfCheck().checkAsync( discoveryUri );
            }
            ssoConfig.staffDiscoveryUri().ifPresent( new com.wikantik.auth.sso.OidcDiscoverySelfCheck()::checkAsync );
        }
    }

}
