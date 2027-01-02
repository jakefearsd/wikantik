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

import com.wikantik.api.core.Engine;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.auth.login.SsoLogin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Signing out at the identity provider as well (OpenID Connect RP-Initiated Logout 1.0). Without it a sign-out ends only
 * the wiki's session, and the next "Continue with ..." in that browser signs the same person in with no question.
 *
 * <p>The session keeps the ID token of the last sign-in made in it, a refused one included, so that person can choose
 * another account; the remember-me record keeps it for the sessions restored later. The provider asks for it as proof of
 * which session to end, also when it has expired. It opens nothing here, is given only to the browser it was made for, and
 * is never logged.
 */
public final class SsoSignOut {

    private static final Logger LOG = LogManager.getLogger( SsoSignOut.class );

    /** The session attribute holding the ID token. */
    static final String ID_TOKEN = "sso.idToken";

    /** As {@link #ID_TOKEN}, for the staff provider: a browser can have a session at both. */
    private static final String STAFF_ID_TOKEN = "sso.staffIdToken";

    private SsoSignOut() {
    }

    /** Keeps the ID token of the OpenID Connect sign-in this request has just completed; does nothing for SAML. */
    static void remember( final HttpServletRequest request ) {
        idToken( request ).ifPresent( token -> request.getSession( false )
                .setAttribute( StaffRealm.isAsked( request ) ? STAFF_ID_TOKEN : ID_TOKEN, token ) );
    }

    /**
     * Gives a session restored from a remember-me record the ID token of the sign-in that made it. Kept in the session,
     * because the cookie has a fixed life and a session in use can outlive it. A token that is there already stays: it is
     * from a sign-in refused since, whose session at the provider is the one this browser now has.
     */
    static void restore( final HttpServletRequest request, final SsoLogin login ) {
        final HttpSession session = request.getSession( false );
        if( session == null || login.idToken() == null ) {
            return;
        }
        try {
            if( session.getAttribute( ID_TOKEN ) == null ) {
                session.setAttribute( ID_TOKEN, login.idToken() );
            }
        } catch( final IllegalStateException e ) {
            LOG.debug( "The browser session ended while it was restored: {}", e.getMessage() );
        }
    }

    /** The ID token of the OpenID Connect sign-in in the session; empty for SAML and any other sign-in. */
    static Optional< String > idToken( final HttpServletRequest request ) {
        return SsoAssertion.in( request.getSession( false ) ).map( SsoAssertion::idToken );
    }

    /**
     * The ID token to keep with this sign-in's remember-me record; null when the provider has no sign-out address (Google),
     * for which it would be personal data stored for nothing. It never throws: without it the sign-in is as good.
     */
    static String idTokenToKeep( final SSOConfig config, final HttpServletRequest request ) {
        try {
            return config.endSessionEndpoint().isPresent() ? idToken( request ).orElse( null ) : null;
        } catch( final RuntimeException e ) {
            LOG.warn( "Not keeping the ID token of a sign-in, so the provider will ask when that person signs out later: {}",
                    e.getMessage(), e );
            return null;
        }
    }

    /**
     * Where the browser goes to end the provider's session, or first the staff provider's and then that one, which then sends it back to the front page; empty when this
     * browser did not sign in through the provider, or the provider is down or offers no such address. Without an ID token, as
     * with a remember-me record from before it was kept, the provider asks the person to confirm. Call it before the session
     * and the cookie are ended. It never throws: signing out here must not depend on it.
     */
    public static Optional< String > url( final Engine engine, final HttpServletRequest request ) {
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        if( config == null || !config.isEnabled() ) {
            return Optional.empty();
        }
        final Optional< String > readers = readersUrl( engine, config, request );
        return staffUrl( config, request, readers.orElse( null ) ).or( () -> readers );
    }

    /** The staff provider first: the way back from it can lead on to the other one, whose own leads to the front page. */
    private static Optional< String > staffUrl( final SSOConfig config, final HttpServletRequest request, final String next ) {
        final HttpSession session = request.getSession( false );
        if( session == null || config.staff().isEmpty() || !( session.getAttribute( STAFF_ID_TOKEN ) instanceof String idToken ) ) {
            return Optional.empty();
        }
        try {
            return config.staff().get().signOutUrl( idToken, next );
        } catch( final RuntimeException e ) {
            LOG.warn( "Not signing out at the staff provider: {}", e.getMessage(), e );
            return Optional.empty();
        }
    }

    private static Optional< String > readersUrl( final Engine engine, final SSOConfig config, final HttpServletRequest request ) {
        try {
            final HttpSession session = request.getSession( false );
            final Object idToken = session == null ? null : session.getAttribute( ID_TOKEN );
            if( idToken == null && !CookieAuthenticationLoginModule.isRememberedFromSso( engine, request ) ) {
                return Optional.empty();
            }
            final String returnTo = config.getPostLogoutUrl();
            if( returnTo == null || !returnTo.startsWith( "http" ) ) {
                LOG.info( "Signing out of the wiki only: wikantik.baseURL is not an absolute address" );
                return Optional.empty();
            }
            if( !config.isOidcProviderReachable() ) {
                LOG.info( "Signing out of the wiki only: the identity provider does not answer" );
                return Optional.empty();
            }
            return config.endSessionEndpoint().map( endpoint -> address( endpoint, config.getOidcClientId(), returnTo,
                    idToken == null ? null : idToken.toString() ) );
        } catch( final RuntimeException e ) {
            LOG.warn( "Signing out of the wiki only, not at the identity provider: {}", e.getMessage(), e );
            return Optional.empty();
        }
    }

    static String address( final String endpoint, final String clientId, final String returnTo, final String idToken ) {
        return endpoint + ( endpoint.indexOf( '?' ) < 0 ? "?" : "&" )
                + "client_id=" + encoded( clientId )
                + "&post_logout_redirect_uri=" + encoded( returnTo )
                + ( idToken == null ? "" : "&id_token_hint=" + encoded( idToken ) );
    }

    private static String encoded( final String value ) {
        return URLEncoder.encode( value, StandardCharsets.UTF_8 );
    }
}
