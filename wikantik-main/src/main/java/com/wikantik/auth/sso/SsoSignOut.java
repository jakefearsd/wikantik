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
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.pac4j.core.util.Pac4jConstants;
import org.pac4j.oidc.profile.OidcProfile;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/**
 * Signing out at the identity provider as well (OpenID Connect RP-Initiated Logout 1.0). Without it a sign-out ends only
 * the wiki's session, and the next "Continue with ..." in that browser signs the same person in with no question.
 *
 * <p>The session keeps the ID token of the last sign-in made in it, a refused one included, so that person can choose
 * another account. The provider asks for it as proof of which session to end; it opens nothing, is given only to the
 * browser whose session held it, and is never logged.
 */
public final class SsoSignOut {

    private static final Logger LOG = LogManager.getLogger( SsoSignOut.class );

    /** The session attribute holding the ID token. */
    static final String ID_TOKEN = "sso.idToken";

    private SsoSignOut() {
    }

    /** Keeps the ID token of the OIDC profile pac4j has just put in the session; does nothing for SAML. */
    static void remember( final HttpServletRequest request ) {
        idToken( request ).ifPresent( token -> request.getSession( false ).setAttribute( ID_TOKEN, token ) );
    }

    /** The ID token of the OIDC profile pac4j has put in the session; empty for SAML and any other sign-in. */
    static Optional< String > idToken( final HttpServletRequest request ) {
        final HttpSession session = request.getSession( false );
        if( session != null && session.getAttribute( Pac4jConstants.USER_PROFILES ) instanceof Map< ?, ? > profiles ) {
            for( final Object profile : profiles.values() ) {
                if( profile instanceof OidcProfile oidc && oidc.getIdTokenString() != null ) {
                    return Optional.of( oidc.getIdTokenString() );
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Where the browser goes to end the provider's session, which then sends it back to the front page; empty when this
     * browser did not sign in through the provider, or the provider is down or offers no such address. A session restored by a
     * remember-me cookie has no ID token, and the provider then asks the person to confirm. Call it before the session
     * and the cookie are ended. It never throws: signing out here must not depend on it.
     */
    public static Optional< String > url( final Engine engine, final HttpServletRequest request ) {
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        if( config == null || !config.isEnabled() ) {
            return Optional.empty();
        }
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
            return config.endSessionEndpoint().map( endpoint -> endpoint + ( endpoint.indexOf( '?' ) < 0 ? "?" : "&" )
                    + "client_id=" + encoded( config.getOidcClientId() )
                    + "&post_logout_redirect_uri=" + encoded( returnTo )
                    + ( idToken == null ? "" : "&id_token_hint=" + encoded( idToken.toString() ) ) );
        } catch( final RuntimeException e ) {
            LOG.warn( "Signing out of the wiki only, not at the identity provider: {}", e.getMessage(), e );
            return Optional.empty();
        }
    }

    private static String encoded( final String value ) {
        return URLEncoder.encode( value, StandardCharsets.UTF_8 );
    }
}
