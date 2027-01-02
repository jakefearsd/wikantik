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
package com.wikantik.auth.login;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.util.HttpUtil;
import com.wikantik.util.TextUtil;

import javax.security.auth.callback.Callback;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.security.auth.login.FailedLoginException;
import javax.security.auth.login.LoginException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;


/**
 * Logs in a user based on a cookie stored in the user's computer.  The cookie
 * holds a random token; the token (hashed) and the login it was issued to are
 * a record in the database table <code>login_token</code> ({@link LoginTokenStore}),
 * so a restart or a second container keeps readers signed in.  A record
 * expires a fixed time after issue (use does not extend it) and expired
 * records are scrubbed at most hourly.
 * <p>
 * This module must be used with a CallbackHandler (such as
 * {@link WebContainerCallbackHandler}) that supports the following Callback
 * types:
 * </p>
 *  <ol>
 *  <li>{@link HttpRequestCallback}- supplies the cookie, which should contain
 *      an unique id for fetching the UID.</li>
 *  <li>{@link WikiEngineCallback} - allows access to the Engine itself.
 *  </ol>
 * <p>
 * After authentication, a generic WikiPrincipal based on the username will be
 * created and associated with the Subject.
 * </p>
 * @see javax.security.auth.spi.LoginModule#commit()
 * @see CookieAssertionLoginModule
 * @since 2.5.62
 */
public class CookieAuthenticationLoginModule extends AbstractLoginModule {

    private static final Logger LOG = LogManager.getLogger( CookieAuthenticationLoginModule.class );
    private static final String LOGIN_COOKIE_NAME = "WikantikUID";
    private static final String LEGACY_COOKIE_NAME = "JSPWikiUID";

    /**
     * The request attribute telling which {@link SsoLogin} the record behind a successful cookie login came from; not set
     * when it is unknown.
     */
    public static final String SSO_LOGIN = "login.sso";

    /** The request attribute that is set when the record behind a successful cookie login was made by a password login. */
    public static final String PASSWORD_LOGIN = "login.password";

    /** The directory the pre-database records lived in under the work directory; read once on upgrade.  The value is {@value}. */
    protected static final String COOKIE_DIR = "logincookies";

    /**
     * User property for setting how long the cookie is stored on the user's computer.
     * The value is {@value}.  The default expiry time is 14 days.
     */
    public static final String PROP_LOGIN_EXPIRY_DAYS = "wikantik.cookieAuthentication.expiry";

    /**
     * Built-in value for storing the cookie.
     */
    public static final int DEFAULT_EXPIRY_DAYS = 14;

    /**
     * At most one WARN a minute, per JVM, for a failed record lookup: any caller can send a made-up cookie, so during
     * a database outage the lookup fails at the caller's rate. The stack trace goes to DEBUG.
     */
    static final LogThrottle LOOKUP_FAILURE_WARNS = new LogThrottle( Duration.ofMinutes( 1 ), System::nanoTime );

    /**
     * {@inheritDoc}
     *
     * @see javax.security.auth.spi.LoginModule#login()
     */
    @Override
    public boolean login() throws LoginException {
        // Look for the remember-me cookie on the request.
        final HttpRequestCallback hcb = new HttpRequestCallback();
        final WikiEngineCallback wcb = new WikiEngineCallback();
        final Callback[] callbacks = { hcb, wcb };

        try {
            handler.handle( callbacks );
            final HttpServletRequest request = hcb.getRequest();
            final String uid = getLoginCookie( request );

            if( uid != null ) {
                final Engine engine = wcb.getEngine();
                final LoginTokenStore store = LoginTokens.store( engine );
                if( store == null ) {
                    return false;
                }
                final Optional< String > owner;
                final Optional< SsoLogin > from;
                final boolean byPassword;
                try {
                    // First: a sign-out at the provider may delete the record at any moment, and a login must not
                    // succeed without knowing what could have ended it.
                    from = store.ssoLoginOf( uid );
                    byPassword = !store.isFromSso( uid );
                    owner = store.ownerOf( uid, Instant.now() );
                } catch( final SQLException | RuntimeException e ) {
                    // The token is a bearer credential: never log it.
                    warnLookupFailure( e );
                    throw new FailedLoginException( "Remember-me records are unavailable." );
                }
                if( owner.isPresent() ) {
                    final String username = owner.get();

                    // Reject re-auth if the account has been locked/deactivated
                    // since the cookie was issued (fail closed, same as password login).
                    // A missing profile is NOT rejected here: the remember-me cookie is
                    // server-issued and trusted, and authenticated identities without a
                    // local users row (e.g. SSO/container-provisioned) legitimately reach
                    // this path. Only an existing, locked profile blocks re-auth.
                    try {
                        final UserProfile profile =
                            AuthSubsystemBridge.fromLegacyEngine( engine ).users()
                                .getUserDatabase().findByLoginName( username );
                        if ( profile.isLocked() ) {
                            LOG.warn( "Cookie re-auth rejected: account is locked for user '{}'", username );
                            throw new FailedLoginException( "Account is locked." );
                        }
                    } catch( final NoSuchPrincipalException e ) {
                        // No local profile — preserve the original trusted-cookie behavior
                        // (the lock-bypass fix targets locked profiles, not missing ones).
                        LOG.debug( "Cookie re-auth: no local profile for user '{}'; proceeding on trusted cookie", username );
                    }

                    LOG.debug( "Logged in cookie authenticated name={}", username );

                    // If login succeeds, commit these principals/roles
                    principals.add( new WikiPrincipal( username, WikiPrincipal.LOGIN_NAME ) );
                    from.ifPresent( login -> request.setAttribute( SSO_LOGIN, login ) );
                    if( byPassword ) {
                        request.setAttribute( PASSWORD_LOGIN, Boolean.TRUE );
                    }
                    return true;
                }
            }
        } catch( final IOException e ) {
            final String message = "IO exception; disallowing login.";
            LOG.error( message, e );
            final LoginException le = new LoginException( message );
            le.initCause( e );
            throw le;
        } catch( final UnsupportedCallbackException e ) {
            final String message = "Unable to handle callback; disallowing login.";
            LOG.error( message, e );
            final LoginException le = new LoginException( message );
            le.initCause( e );
            throw le;
        }
        return false;
    }

    /** The WARN without its stack trace, at most once a minute with a count of the ones held back; the trace at DEBUG. */
    private static void warnLookupFailure( final Exception e ) {
        final long held = LOOKUP_FAILURE_WARNS.permit();
        if( held != LogThrottle.HELD ) {
            LOG.warn( "Could not look up a remember-me record; rejecting the cookie login ({} more such failures since "
                    + "the last of these warnings, which come at most once a minute): {}", held, e.getMessage() );
        }
        LOG.debug( "Remember-me record lookup failed", e );
    }

    /**
     * Extracts the login cookie UID from the servlet request.
     *
     * @param request The HttpServletRequest
     * @return The UID value from the cookie, or null, if no such cookie exists.
     */
    private static String getLoginCookie( final HttpServletRequest request ) {
        final String value = HttpUtil.retrieveCookieValue( request, LOGIN_COOKIE_NAME );
        if( value != null ) {
            return value;
        }
        return HttpUtil.retrieveCookieValue( request, LEGACY_COOKIE_NAME );
    }

    /**
     * Sets a login cookie based on properties set by the user.  This method also
     * stores the token-to-login record in the database.
     *
     * @param engine   The Engine
     * @param response The HttpServletResponse
     * @param username The username for whom to create the cookie.
     */
    public static void setLoginCookie( final Engine engine, final HttpServletResponse response, final String username ) {
        // Default to a Secure cookie (prod-safe); callers with a request should
        // use the overload so local plain-HTTP dev gets a non-Secure cookie.
        setLoginCookie( engine, response, username, true );
    }

    /**
     * Sets a login cookie, with the {@code Secure} attribute matching the request
     * scheme so the remember-me cookie also works over plain HTTP in local dev.
     *
     * @param engine   The Engine
     * @param response The HttpServletResponse
     * @param username The username for whom to create the cookie.
     * @param secure   whether to mark the cookie {@code Secure} (true behind HTTPS).
     */
    public static void setLoginCookie( final Engine engine, final HttpServletResponse response,
            final String username, final boolean secure ) {
        final int days = TextUtil.getIntegerProperty( CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties(), PROP_LOGIN_EXPIRY_DAYS, DEFAULT_EXPIRY_DAYS );
        issue( engine, response, username, secure, LoginTokenStore.Origin.PASSWORD, Duration.ofDays( days ) );
    }

    /**
     * Issues a remember-me token for {@code username}: stores the record (expiring {@code life} from now) and adds the
     * cookie with a matching {@code Max-Age}.
     *
     * @return false, with no cookie added, when no store is wired or the record could not be written
     */
    public static boolean issue( final Engine engine, final HttpServletResponse response, final String username,
            final boolean secure, final LoginTokenStore.Origin origin, final Duration life ) {
        return issue( engine, response, username, secure, life,
                ( store, token, expires ) -> store.issue( token, username, origin, expires ) ).isPresent();
    }

    /**
     * Issues a remember-me token for a single sign-on login, so that a sign-out at the provider ends it.
     *
     * @return the token, or empty, with no cookie added, when no store is wired or the record could not be written
     */
    public static Optional< String > issueForSso( final Engine engine, final HttpServletResponse response,
            final String username, final boolean secure, final Duration life, final SsoLogin login ) {
        return issue( engine, response, username, secure, life,
                ( store, token, expires ) -> store.issue( token, username, login, expires ) );
    }

    /** Writes one record. */
    @FunctionalInterface
    private interface RecordWriter {
        void write( LoginTokenStore store, String token, Instant expires ) throws SQLException;
    }

    private static Optional< String > issue( final Engine engine, final HttpServletResponse response, final String username,
            final boolean secure, final Duration life, final RecordWriter writer ) {
        final LoginTokenStore store = LoginTokens.store( engine );
        if( store == null ) {
            LOG.debug( "No remember-me store is wired; not issuing a cookie for user {}", username );
            return Optional.empty();
        }
        final String token = UUID.randomUUID().toString();
        final Instant now = Instant.now();
        try {
            writer.write( store, token, now.plus( life ) );
        } catch( final SQLException | RuntimeException e ) {
            LOG.warn( "Could not store a remember-me record for user {}; no cookie issued: {}", username, e.getMessage(), e );
            return Optional.empty();
        }
        store.scrubExpiredHourly( now );
        final Cookie userId = buildLoginCookie( token, secure );
        userId.setMaxAge( ( int ) Math.min( Integer.MAX_VALUE, life.toSeconds() ) );
        response.addCookie( userId );
        LOG.debug( "Created login cookie for user {} for {}", username, life );
        return Optional.of( token );
    }

    /**
     * Takes back a token just issued: deletes its record and tells the browser to drop the cookie. A failure to delete is
     * logged; the browser never keeps the token.
     */
    public static void withdraw( final Engine engine, final HttpServletResponse response, final String token, final boolean secure ) {
        final Cookie gone = buildLoginCookie( "", secure );
        gone.setMaxAge( 0 );
        response.addCookie( gone );
        final LoginTokenStore store = LoginTokens.store( engine );
        if( store == null ) {
            return;
        }
        try {
            store.delete( token );
        } catch( final SQLException | RuntimeException e ) {
            // The token is a bearer credential: never log it.
            LOG.warn( "Could not delete a remember-me record that was taken back; it lapses at its expiry: {}", e.getMessage(), e );
        }
    }

    /**
     * True when the request carries a remember-me cookie made by a single sign-on login. A failed lookup is logged and
     * answers false.
     */
    public static boolean isRememberedFromSso( final Engine engine, final HttpServletRequest request ) {
        final String uid = getLoginCookie( request );
        final LoginTokenStore store = LoginTokens.store( engine );
        if( uid == null || store == null ) {
            return false;
        }
        try {
            return store.isFromSso( uid );
        } catch( final SQLException | RuntimeException e ) {
            // The token is a bearer credential: never log it.
            LOG.warn( "Could not read how a remember-me record was made: {}", e.getMessage(), e );
            return false;
        }
    }

    /**
     * Clears away the login cookie, and deletes its database record as well.
     *
     * @param engine   Engine
     * @param request  Servlet request
     * @param response Servlet response
     */
    public static void clearLoginCookie( final Engine engine, final HttpServletRequest request, final HttpServletResponse response ) {
        // Match the live cookie's attributes (Secure follows the request scheme,
        // Path=/) so the browser actually overwrites/expires it.
        final boolean secure = request != null && request.isSecure();
        final Cookie userId = buildLoginCookie( "", secure );
        userId.setMaxAge( 0 );
        response.addCookie( userId );

        // Also clear legacy cookie during transition
        final Cookie legacyCookie = new Cookie( LEGACY_COOKIE_NAME, "" );
        legacyCookie.setHttpOnly( true );
        legacyCookie.setSecure( secure );
        legacyCookie.setPath( "/" );
        legacyCookie.setMaxAge( 0 );
        response.addCookie( legacyCookie );
        final String uid = getLoginCookie( request );
        final LoginTokenStore store = LoginTokens.store( engine );
        if( uid != null && store != null ) {
            try {
                store.delete( uid );
            } catch( final SQLException | RuntimeException e ) {
                // The token is a bearer credential: never log it.
                LOG.warn( "Could not delete the remember-me record on logout; it lapses at its expiry: {}", e.getMessage(), e );
            }
        }
    }

    /**
     * Builds the remember-me cookie carrying {@code value}: HttpOnly, path {@code /}, SameSite=Lax, and {@code Secure}
     * as given. The caller sets the max age.
     */
    private static Cookie buildLoginCookie( final String value, final boolean secure ) {
        final Cookie loginCookie = new Cookie( LOGIN_COOKIE_NAME, value );
        loginCookie.setHttpOnly( true );
        // Secure follows the request scheme: true behind HTTPS (prod, via the
        // RemoteIpValve-corrected scheme), false on plain-HTTP local dev — a
        // hard-coded Secure=true silently drops the cookie over http://localhost.
        loginCookie.setSecure( secure );
        loginCookie.setPath( "/" );
        // Lax (not Strict): the remember-me cookie must ride along on top-level
        // navigations — a page refresh after the server session is gone, or an
        // SSO callback — so the request can silently re-authenticate. Strict
        // withholds it there, the exact failure mode that produced random
        // logouts for the JSESSIONID session cookie.
        loginCookie.setAttribute( "SameSite", "Lax" );
        return loginCookie;
    }

}
