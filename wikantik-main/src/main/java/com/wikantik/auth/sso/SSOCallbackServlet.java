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
package com.wikantik.auth.sso;

import org.apache.logging.log4j.LogManager;
import com.wikantik.auth.SessionTag;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.auth.login.LoginTokenStore;
import com.wikantik.auth.login.ProviderSession;
import com.wikantik.auth.login.SsoLogin;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.util.TextUtil;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Properties;

/**
 * Servlet that handles the SSO callback from Identity Providers (OIDC or SAML).
 * <p>
 * This servlet is mapped to {@code /sso/callback}, and for staff to {@code /sso/staff/callback}, and processes the authentication
 * response from the IdP. After {@link SsoCallbackLogic} validates the response and stores the
 * assertion in the HTTP session, this servlet redirects the user to the wiki's front page (or the
 * page they originally requested).
 * </p>
 *
 * @since 3.1
 */
public class SSOCallbackServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LogManager.getLogger( SSOCallbackServlet.class );

    /** Hours a single sign-on remember-me cookie lives; 0 turns it off. The value is {@value}. */
    static final String PROP_SSO_EXPIRY_HOURS = "wikantik.cookieAuthentication.ssoExpiryHours";

    /** Built-in value for {@link #PROP_SSO_EXPIRY_HOURS}. */
    static final int DEFAULT_SSO_EXPIRY_HOURS = 12;

    private transient Engine engine;

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config.getServletContext(), null );
    }

    @Override
    protected void service( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final SSOConfig ssoConfig = SSOConfigHolder.getConfig( engine );
        if( ssoConfig == null || !ssoConfig.isEnabled() ) {
            response.sendError( HttpServletResponse.SC_NOT_FOUND, "SSO is not enabled." );
            return;
        }

        if( ssoConfig.clients() == null ) {
            response.sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SSO configuration error." );
            return;
        }

        if( StaffRealm.isAsked( request ) && ssoConfig.staff().isEmpty() ) {
            response.sendError( HttpServletResponse.SC_NOT_FOUND, "There is no sign-in of its own for staff." );
            return;
        }

        LOG.debug( "Processing SSO callback for request: {}", request.getRequestURI() );

        try {
            final SsoCallbackLogic callbackLogic = newCallbackLogic();
            // It writes the landing redirect into the response inside perform(); hold it back so the remember-me
            // cookie can be added to the response first (a cookie added after a redirect is sent is lost).
            final HeldRedirectResponse held = new HeldRedirectResponse( response );
            // Read BEFORE perform(), which swaps the HTTP session: the pre-authentication one is invalidated and a
            // fresh JSESSIONID issued, preventing session-fixation attacks.
            final String defaultUrl = landingUrl( request );
            if( !callbackLogic.perform( ssoConfig, defaultUrl, request, held ) ) {
                held.release(); // cancelled: whoever was signed in stays so, with the cookies and the ID tokens they had
                return;
            }

            // Captured BEFORE login() because login() rotates the session ID again (see the
            // diagnostic below) and that rotation is only observable in relation to whether
            // the redirect above had already committed the response.
            final boolean committedBeforeLogin = response.isCommitted();

            // The assertion is in the HTTP session now; translate it into
            // WikiSession principals now. WikiServletFilter is only mapped to
            // /attach/*, so without this explicit call the SSOLoginModule never
            // runs and the React UI keeps seeing an anonymous session.
            completeLogin( request );
            SsoSignOut.remember( request );
            if( request.getAttribute( SsoRefusal.REQUEST_ATTRIBUTE ) instanceof SsoRefusal refusal ) {
                sendRefusal( request, response, refusal );
                return;
            }

            if( StaffRealm.isAsked( request ) && SsoSessions.of( request ).isEmpty() ) {
                // It lasts as long as the browser session, and an older cookie must not bring somebody else back after it.
                // The cookie of the same person's reader session stays: it brings back a reader.
                CookieAuthenticationLoginModule.clearLoginCookie( engine, request, response );
            }
            if( signedOutSince( ssoConfig, request )
                    || !StaffRealm.isAsked( request ) && !issueRememberMeCookie( request, response, ssoConfig ) ) {
                LOG.info( "Refused a single sign-on login: the person has signed out at the identity provider since" );
                endSession( request );
                sendRefusal( request, response, SsoRefusal.ENDED );
                return;
            }
            logIfStillAnonymous( request, committedBeforeLogin );
            held.release();
        } catch( final Exception e ) {
            // Most callback failures are bad/stale input (missing state, expired
            // session, user hit /sso/callback directly, replayed code) rather
            // than a server fault — log at WARN so genuine misconfigurations
            // still stand out when an operator turns ERROR-level alerts on.
            LOG.warn( "SSO callback processing failed", e );
            response.sendRedirect( request.getContextPath() + "/login?error=sso_callback_failed" + StaffRealm.errorSuffix( request ) );
        }
    }

    /**
     * Tells the reader why the wiki declined a sign-in the provider accepted. The landing redirect is dropped, and so is
     * the assertion: left in the session, it would be refused again on every request.
     */
    private static void sendRefusal( final HttpServletRequest request, final HttpServletResponse response,
                                     final SsoRefusal refusal ) throws IOException {
        SsoAssertion.forget( request.getSession( false ) );
        response.sendRedirect( request.getContextPath() + "/login?error=" + refusal.code() + StaffRealm.errorSuffix( request ) );
    }

    /** Seam for tests: translates the assertion in the HTTP session into WikiSession principals. */
    void completeLogin( final HttpServletRequest request ) throws com.wikantik.auth.WikiSecurityException {
        AuthSubsystemBridge.fromLegacyEngine( engine ).authentication().login( request );
    }

    /** Seam for tests: the login name of the now-authenticated WikiSession, or null while it is still anonymous. */
    String signedInLoginName( final HttpServletRequest request ) {
        final var session = Wiki.session().find( engine, request );
        if( session == null || !session.isAuthenticated() ) {
            return null;
        }
        return session.getLoginPrincipal().getName();
    }

    /**
     * Gives a signed-in user a fixed-life remember-me cookie ({@code origin = sso}), so a restart or an idle session
     * does not sign them out. Off when cookie authentication is off or {@code ssoExpiryHours} is 0; a failure to issue
     * it is logged by {@code issue} and never blocks the sign-in.
     *
     * @return false when the person signed out at the provider while the record was written. That sign-out could not
     *         delete it, so it is taken back here and the sign-in must be refused
     */
    private boolean issueRememberMeCookie( final HttpServletRequest request, final HttpServletResponse response,
                                           final SSOConfig ssoConfig ) {
        final Properties props = engine.getWikiProperties();
        if( !TextUtil.getBooleanProperty( props, AuthenticationManager.PROP_ALLOW_COOKIE_AUTH, false ) ) {
            return true;
        }
        final int hours = TextUtil.getIntegerProperty( props, PROP_SSO_EXPIRY_HOURS, DEFAULT_SSO_EXPIRY_HOURS );
        if( hours <= 0 ) {
            return true;
        }
        // Read before the login name. The other way round, a sign-out in between would leave a record that names no session.
        final Optional< ProviderSession > from = SsoSessions.of( request );
        final String login = signedInLoginName( request );
        if( login == null ) {
            return !signedOutSince( ssoConfig, request );
        }
        final Duration life = Duration.ofHours( hours );
        if( from.isEmpty() ) {
            CookieAuthenticationLoginModule.issue( engine, response, login, request.isSecure(), LoginTokenStore.Origin.SSO, life );
            return true;
        }
        final Optional< String > token =
                CookieAuthenticationLoginModule.issueForSso( engine, response, login, request.isSecure(), life,
                        new SsoLogin( from.get(), SsoSignOut.idTokenToKeep( ssoConfig, request ) ) );
        if( !ssoConfig.sessions().hasEnded( from.get() ) ) {
            return true;
        }
        token.ifPresent( issued -> CookieAuthenticationLoginModule.withdraw( engine, response, issued, request.isSecure() ) );
        return false;
    }

    private static boolean signedOutSince( final SSOConfig ssoConfig, final HttpServletRequest request ) {
        final SsoSessions sessions = ssoConfig.sessions();
        return sessions != null && sessions.signInEnded( request );
    }

    /** Ends the browser session, unless the sign-out has done so already. */
    private static void endSession( final HttpServletRequest request ) {
        final HttpSession session = request.getSession( false );
        if( session != null ) {
            try {
                session.invalidate();
            } catch( final IllegalStateException e ) {
                LOG.debug( "The session was over already: {}", e.getMessage() );
            }
        }
    }

    /** Seam for tests. */
    SsoCallbackLogic newCallbackLogic() {
        return new SsoCallbackLogic();
    }

    /**
     * Where the user lands once signed in: the page they started signing in from (remembered by
     * {@link SSORedirectServlet}, re-checked here since it round-tripped through the session), else the front
     * page. The front page fallback is a no-store SPA route rather than the context root "/": the root shell
     * is browser-cacheable and could serve a stale bundle, tripping the SPA's version-mismatch banner.
     */
    private static String landingUrl( final HttpServletRequest request ) {
        final String contextPath = request.getContextPath();
        final HttpSession session = request.getSession( false );
        if( session != null ) {
            final Object remembered = session.getAttribute( SsoReturnPath.SESSION_ATTRIBUTE );
            session.removeAttribute( SsoReturnPath.SESSION_ATTRIBUTE );
            if( remembered instanceof String path ) {
                final var safe = SsoReturnPath.sanitize( path, contextPath );
                if( safe.isPresent() ) {
                    return safe.get();
                }
            }
        }
        return contextPath + "/wiki/Main";
    }

    /**
     * Diagnostic for the one failure this servlet cannot otherwise be traced from: the callback completes without
     * throwing, yet the WikiSession is still anonymous, so the user lands on the front page signed out and the log
     * says nothing (issue #49, one unreproduced {@code SSOLoginIT} failure).
     *
     * <p>The suspected cause is a lost {@code Set-Cookie}. The session ID is rotated twice on this path: by {@link SsoCallbackLogic}
     * and again by {@code login()}, and a response that is already committed silently
     * discards the second cookie, leaving the browser with a stale ID that resolves to a fresh guest. The landing
     * redirect is therefore held ({@link HeldRedirectResponse}) until after {@code login()}; the committed flag is
     * still logged because a response that a page was written to commits early. The session's tag lets the
     * line be matched against others about the same session.</p>
     */
    private void logIfStillAnonymous( final HttpServletRequest request, final boolean committedBeforeLogin ) {
        try {
            final var session = Wiki.session().find( engine, request );
            if ( session == null || session.isAuthenticated() ) {
                return;
            }
            LOG.warn( "SSO callback completed but the WikiSession is still anonymous "
                    + "(session={}, responseCommittedBeforeLogin={}). See issue #49: if the "
                    + "committed flag is true, the post-login session-ID rotation could not emit "
                    + "its Set-Cookie and the browser is holding a stale JSESSIONID.",
                SessionTag.of( request.getSession( false ) ),
                committedBeforeLogin );
        } catch ( final RuntimeException e ) {
            // A diagnostic must never be able to break the login it is observing.
            LOG.warn( "SSO callback post-login diagnostic failed: {}", e.getMessage(), e );
        }
    }
}
