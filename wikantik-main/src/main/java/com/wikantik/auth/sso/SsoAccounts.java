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
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Finds or creates the account of a person the identity provider has signed in. In order:
 * <ol>
 *   <li>the account this issuer and subject signed in to before ({@link SsoIdentityStore}), whatever its login name;</li>
 *   <li>the account linked to the person by {@link SsoClaims#linkSubject()} ({@code sso.subject});</li>
 *   <li>a new account, when the login name is free.</li>
 * </ol>
 * An account that is not linked to the person is never adopted, however well its login name fits, and a locked account
 * never signs in. A lookup that fails refuses the sign-in.
 */
final class SsoAccounts {

    private static final Logger LOG = LogManager.getLogger( SsoAccounts.class );

    /** Longest accepted login name; the user store's column width. */
    private static final int MAX_LOGIN_NAME_LENGTH = 100;

    private final Engine engine;
    private final UserDatabase users;
    private final SsoIdentityStore identities;

    /** @param engine the wiki engine; null only in unit contexts, where a sign-in rests on the assertion alone */
    SsoAccounts( final Engine engine ) {
        this( engine, engine == null ? null : AuthSubsystemBridge.fromLegacyEngine( engine ).users().getUserDatabase(),
                SsoIdentityStore.on( engine ) );
    }

    SsoAccounts( final Engine engine, final UserDatabase users, final SsoIdentityStore identities ) {
        this.engine = engine;
        this.users = users;
        this.identities = identities;
        if( engine != null && users == null ) {
            LOG.warn( "SSO account checks skipped: no user database is available" );
        }
    }

    /**
     * The login name of the account the person signs in to.
     *
     * @param claims    the person
     * @param assertion the provider's profile, for a new account's display name and email
     */
    String signIn( final SsoClaims claims, final org.pac4j.core.profile.UserProfile assertion ) throws SsoSignInRefused {
        if( users == null ) {
            return requireSafeLoginName( claims );
        }
        try {
            Optional< UserProfile > account = byIdentity( claims );
            if( account.isEmpty() ) {
                account = byLink( claims );
            }
            if( account.isEmpty() ) {
                return create( claims, assertion );
            }
            final UserProfile found = account.get();
            if( found.isLocked() ) {
                LOG.warn( "SSO sign-in refused: the account '{}' is locked", found.getLoginName() );
                throw new SsoSignInRefused( SsoRefusal.LOCKED, "Account is locked." );
            }
            remember( claims, found );
            return found.getLoginName();
        } catch( final SQLException | WikiSecurityException e ) {
            LOG.warn( "SSO sign-in refused: the accounts could not be read: {}", e.getMessage(), e );
            throw new SsoSignInRefused( SsoRefusal.UNAVAILABLE, "The accounts could not be read." );
        }
    }

    /**
     * Step 1. An identity is forgotten when its account has since been linked to someone else, or to nobody, and when
     * the broker now names another original person for it: a broker can link a second person to the first one's entry,
     * for example when an email address got a new owner.
     */
    private Optional< UserProfile > byIdentity( final SsoClaims claims ) throws SQLException, WikiSecurityException {
        if( identities == null || !claims.hasIdentity() ) {
            return Optional.empty();
        }
        final Optional< SsoIdentityStore.Link > link = identities.find( claims.issuer(), claims.subject() );
        if( link.isEmpty() ) {
            return Optional.empty();
        }
        final String stored = link.get().linkSubject();
        // An account made before the broker sent the link claim is linked by the broker's own subject.
        final boolean samePerson = claims.linkSubject() == null || stored.equals( claims.linkSubject() )
                || stored.equals( claims.subject() );
        final Optional< UserProfile > account = samePerson
                ? byLoginName( link.get().loginName() ).filter( p -> stored.equals( linkOf( p ) ) ) : Optional.empty();
        if( account.isEmpty() ) {
            LOG.warn( "SSO: the account '{}' and this person are no longer linked as they were; forgetting the stored identity",
                    link.get().loginName() );
            identities.unlink( claims.issuer(), claims.subject() );
        }
        return account;
    }

    /** Step 2. The asserted login name is tried first: it also settles which of several linked accounts is meant. */
    private Optional< UserProfile > byLink( final SsoClaims claims ) throws SsoSignInRefused, WikiSecurityException {
        final String link = claims.linkSubject();
        if( link == null ) {
            return Optional.empty();
        }
        final Optional< UserProfile > sameName = byLoginName( claims.loginName() ).filter( p -> link.equals( linkOf( p ) ) );
        if( sameName.isPresent() || !claims.brokered() ) {
            return sameName;
        }
        final List< UserProfile > linked = new ArrayList<>();
        for( final UserProfile p : users.findAllProfiles() ) {
            if( link.equals( linkOf( p ) ) ) {
                linked.add( p );
            }
        }
        if( linked.size() > 1 ) {
            LOG.warn( "SSO sign-in refused: {} accounts are linked to the same person: {}", linked.size(),
                    linked.stream().map( UserProfile::getLoginName ).toList() );
            throw new SsoSignInRefused( SsoRefusal.AMBIGUOUS, "Several accounts are linked to this SSO identity." );
        }
        return linked.stream().findFirst();
    }

    /** Step 3. With auto-provisioning off the person signs in without a stored profile, as before. */
    private String create( final SsoClaims claims, final org.pac4j.core.profile.UserProfile assertion )
            throws SsoSignInRefused, WikiSecurityException {
        final String loginName = requireSafeLoginName( claims );
        if( byLoginName( loginName ).isPresent() ) {
            throw refuseTaken( loginName );
        }
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        if( config != null ) {
            final String link = claims.subjectForNewAccount();
            new SSOAutoProvisionService( engine, config ).provisionIfNeeded( loginName, link, assertion );
            final Optional< UserProfile > created = byLoginName( loginName );
            if( created.isPresent() ) {
                // Someone else may have taken the name between the check above and the save.
                if( !link.equals( linkOf( created.get() ) ) ) {
                    throw refuseTaken( loginName );
                }
                remember( claims, created.get() );
            } else if( config.isAutoProvision() ) {
                // A session without an account would still match page rules and old edits under that name.
                LOG.warn( "SSO sign-in refused: no account could be created for '{}'", loginName );
                throw new SsoSignInRefused( SsoRefusal.NOT_CREATED, "No account could be created for this SSO identity." );
            }
        }
        return loginName;
    }

    private static SsoSignInRefused refuseTaken( final String loginName ) {
        LOG.warn( "SSO sign-in refused: the account '{}' is not linked to this SSO identity", loginName );
        return new SsoSignInRefused( SsoRefusal.ACCOUNT_EXISTS,
                "SSO identity '" + loginName + "' collides with an account that is not linked to it." );
    }

    /** Stores the identity for next time. The account is already settled, so a failure costs only that shortcut. */
    private void remember( final SsoClaims claims, final UserProfile account ) {
        final String link = linkOf( account );
        if( identities == null || !claims.hasIdentity() || link == null ) {
            return;
        }
        try {
            if( identities.link( claims.issuer(), claims.subject(), account.getLoginName(), link ) ) {
                LOG.info( "SSO: remembered the identity of '{}' at {}", account.getLoginName(), claims.issuer() );
            }
        } catch( final SQLException e ) {
            LOG.warn( "SSO: could not remember the identity of '{}': {}", account.getLoginName(), e.getMessage(), e );
        }
    }

    /** The user store reports a failed query as "no such principal" too; that must not read as "no account". */
    private Optional< UserProfile > byLoginName( final String loginName ) throws NoSuchPrincipalException {
        if( loginName == null ) {
            return Optional.empty();
        }
        try {
            return Optional.of( users.findByLoginName( loginName ) );
        } catch( final NoSuchPrincipalException e ) {
            if( e.getCause() instanceof SQLException ) {
                throw e;
            }
            LOG.debug( "SSO: no account named '{}': {}", loginName, e.getMessage() );
            return Optional.empty();
        }
    }

    private static String linkOf( final UserProfile account ) {
        final Object link = account.getAttributes().get( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
        return link == null ? null : link.toString();
    }

    private static String requireSafeLoginName( final SsoClaims claims ) throws SsoSignInRefused {
        if( !isSafeLoginName( claims.loginName() ) ) {
            throw new SsoSignInRefused( SsoRefusal.UNUSABLE, "SSO profile login name is missing or unsafe." );
        }
        return claims.loginName();
    }

    /**
     * A login name is safe only if it is non-blank, within the store's length bound, and free of whitespace and control
     * characters, so a hostile claim cannot mint a malformed principal.
     */
    static boolean isSafeLoginName( final String loginName ) {
        if( loginName == null || loginName.isBlank() || loginName.length() > MAX_LOGIN_NAME_LENGTH ) {
            return false;
        }
        return loginName.chars().noneMatch( c -> Character.isWhitespace( c ) || Character.isISOControl( c ) );
    }
}
