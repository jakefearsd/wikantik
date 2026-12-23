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
import org.apache.logging.log4j.Logger;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.login.AbstractLoginModule;
import com.wikantik.auth.login.HttpRequestCallback;
import com.wikantik.auth.login.WikiEngineCallback;
import org.pac4j.core.profile.UserProfile;
import org.pac4j.core.util.Pac4jConstants;
import org.pac4j.oidc.profile.OidcProfile;

import javax.security.auth.callback.Callback;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.security.auth.login.FailedLoginException;
import javax.security.auth.login.LoginException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Collection;
import java.util.Map;

/**
 * <p>
 * JAAS LoginModule that authenticates a user by reading a pac4j
 * {@link UserProfile} from the HTTP session. This module is used after pac4j's
 * callback filter has processed a successful SSO authentication (OIDC or SAML)
 * and stored the resulting profile in the session.
 * </p>
 * <p>
 * This module must be used with a CallbackHandler that supports the
 * {@link HttpRequestCallback} type (e.g., the existing
 * {@link com.wikantik.auth.login.WebContainerCallbackHandler}).
 * </p>
 * <p>
 * After authentication, a {@link WikiPrincipal} based on the user's SSO login name
 * will be created and associated with the Subject.
 * </p>
 *
 * @since 3.1
 */
public class SSOLoginModule extends AbstractLoginModule {

    private static final Logger LOG = LogManager.getLogger( SSOLoginModule.class );

    /**
     * LoginModule option key for the IdP claim mapped to the account's login name.
     * Set via {@code wikantik.loginModule.options.sso.claimLoginName}.
     */
    public static final String OPTION_CLAIM_LOGIN_NAME = "sso.claimLoginName";

    /**
     * LoginModule option key for the immutable identity claim used to verify
     * account ownership. Defaults to {@code "sub"}; must be a claim that is
     * stable across sessions (never a mutable username/email).
     */
    public static final String OPTION_IDENTITY_CLAIM = "sso.identityClaim";

    /**
     * LoginModule option key for the claim that carries the id a person's existing account is linked by
     * ({@code wikantik.sso.accountLinkClaim}): a broker's copy of the subject the provider behind it uses. Blank means
     * the identity claim itself.
     */
    public static final String OPTION_LINK_CLAIM = "sso.accountLinkClaim";

    /**
     * LoginModule option key for the IdP claim mapped to the account's full name.
     */
    public static final String OPTION_CLAIM_FULL_NAME = "sso.claimFullName";

    /**
     * LoginModule option key for the IdP claim mapped to the account's email.
     */
    public static final String OPTION_CLAIM_EMAIL = "sso.claimEmail";

    /** Default claim name for login name. */
    private static final String DEFAULT_CLAIM_LOGIN = "preferred_username";

    /**
     * Attempts to log in by reading a pac4j UserProfile from the HTTP session.
     *
     * @return {@code true} if a valid pac4j UserProfile was found in the session
     * @throws LoginException if the login cannot be completed
     */
    @Override
    public boolean login() throws LoginException {
        final HttpRequestCallback rcb = new HttpRequestCallback();
        final WikiEngineCallback ecb = new WikiEngineCallback();
        final Callback[] callbacks = { rcb, ecb };

        try {
            handler.handle( callbacks );
            final UserProfile profile = requireSessionProfile( rcb.getRequest() );

            final String loginName = new SsoAccounts( ecb.getEngine() ).signIn( readClaims( profile ), profile );
            LOG.debug( "SSO login succeeded for user: {}", loginName );
            principals.add( new WikiPrincipal( loginName, WikiPrincipal.LOGIN_NAME ) );
            return true;

        } catch( final SsoSignInRefused e ) {
            // The JAAS layer reports a refusal only as "no principals"; SSOCallbackServlet reads the reason here.
            rcb.getRequest().setAttribute( SsoRefusal.REQUEST_ATTRIBUTE, e.refusal() );
            throw e;
        } catch( final IOException e ) {
            LOG.error( "IOException during SSO login: {}", e.getMessage() );
            return false;
        } catch( final UnsupportedCallbackException e ) {
            LOG.error( "UnsupportedCallbackException during SSO login: {}", e.getMessage() );
            return false;
        }
    }

    /**
     * Step 1 of {@link #login()}: the assertion must come from the caller's own HTTP session, never from
     * request parameters. Fails closed (never returns {@code null}) when there is no request, no existing
     * session (a session is never created here, so a stranger cannot mint one) or no pac4j profile in it.
     */
    private UserProfile requireSessionProfile( final HttpServletRequest request ) throws FailedLoginException {
        if( request == null ) {
            throw new FailedLoginException( "No HTTP request available." );
        }

        final HttpSession session = request.getSession( false );
        if( session == null ) {
            throw new FailedLoginException( "No HTTP session available." );
        }

        // Look for pac4j user profiles in the session
        final UserProfile profile = extractProfile( session );
        if( profile == null ) {
            throw new FailedLoginException( "No SSO user profile found in session." );
        }
        return profile;
    }

    /**
     * Reads the person from the assertion. Without the identity claim the login name stands in for the subject, and
     * then there is no lasting identity to remember: an account linked to a real subject still never matches it.
     */
    private SsoClaims readClaims( final UserProfile profile ) {
        final String loginName = resolveLoginName( profile );
        final String asserted = firstScalar( profile.getAttribute( getOption( OPTION_IDENTITY_CLAIM, "sub" ) ) );
        final String subject = asserted != null ? asserted : loginName;
        final String issuer = asserted != null && profile instanceof OidcProfile
                ? firstScalar( profile.getAttribute( "iss" ) ) : null;
        final String linkClaim = getOption( OPTION_LINK_CLAIM, "" ).trim();
        // The broker is the OIDC provider; a SAML assertion never carries its link claim.
        final boolean brokered = !linkClaim.isEmpty() && profile instanceof OidcProfile;
        final String linkSubject = brokered ? firstScalar( profile.getAttribute( linkClaim ) ) : subject;
        return new SsoClaims( issuer, subject, linkSubject, brokered, loginName );
    }

    /**
     * Extracts the first pac4j UserProfile from the HTTP session.
     *
     * @param session the HTTP session
     * @return the user profile, or {@code null} if none found
     */
    @SuppressWarnings( "unchecked" )
    UserProfile extractProfile( final HttpSession session ) {
        // pac4j stores profiles as a LinkedHashMap<String, UserProfile> under Pac4jConstants.USER_PROFILES
        final Object profilesObj = session.getAttribute( Pac4jConstants.USER_PROFILES );
        if( profilesObj instanceof Map ) {
            final Map< String, UserProfile > profiles = ( Map< String, UserProfile > ) profilesObj;
            if( !profiles.isEmpty() ) {
                return profiles.values().iterator().next();
            }
        }
        return null;
    }

    /**
     * Resolves the login name from the pac4j UserProfile using
     * configured claim mappings.
     *
     * @param profile the pac4j user profile
     * @return the login name, or {@code null} if not resolvable
     */
    String resolveLoginName( final UserProfile profile ) {
        final String claimName = getOption( OPTION_CLAIM_LOGIN_NAME, DEFAULT_CLAIM_LOGIN );

        final String claimValue = firstScalar( profile.getAttribute( claimName ) );
        if( claimValue != null ) {
            // Intentionally return even if blank — the login-name check will reject it, skipping the username/id fallback.
            return claimValue;
        }

        final String username = profile.getUsername();
        if( username != null && !username.isBlank() ) {
            return username;
        }

        return profile.getId();
    }

    /**
     * Normalises a pac4j attribute to a single scalar string. SAML (and some
     * OIDC) attributes arrive as a {@link Collection}; taking {@code toString()}
     * of the collection yields "[value]" and corrupts the identity. Returns the
     * first element's string form, or the value's string form when scalar.
     */
    static String firstScalar( final Object value ) {
        if( value == null ) {
            return null;
        }
        if( value instanceof Collection< ? > c ) {
            return c.isEmpty() ? null : String.valueOf( c.iterator().next() );
        }
        return value.toString();
    }

    /**
     * Reads an option from the LoginModule options map.
     */
    private String getOption( final String key, final String defaultValue ) {
        if( options != null && options.containsKey( key ) ) {
            return options.get( key ).toString();
        }
        return defaultValue;
    }
}
