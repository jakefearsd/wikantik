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
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.auth.user.UserDatabase;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.pac4j.core.profile.UserProfile;

import javax.security.auth.login.FailedLoginException;

/**
 * The local-account rules {@link SSOLoginModule} applies after it has read an IdP assertion: the adoption
 * (collision) guard, the account-lock check and auto-provisioning. Kept apart from claim parsing so the
 * security invariants about the local user store live in one place.
 */
final class SSOAccountRules {

    private static final Logger LOG = LogManager.getLogger( SSOLoginModule.class );

    private SSOAccountRules() {
    }

    /**
     * Account-lock invariant: a locally-known locked or deactivated account (e.g. SCIM-deactivated) never
     * authenticates, even with a valid IdP assertion. A missing local profile (not-yet-provisioned SSO
     * identity) is not rejected; the module proceeds on the IdP assertion alone. Runs after the adoption
     * check and before any principal is bound.
     */
    static void rejectLockedAccount( final Engine engine, final String loginName ) throws FailedLoginException {
        if( engine == null ) {
            return;
        }
        final UserDatabase userDb = AuthSubsystemBridge.fromLegacyEngine( engine ).users().getUserDatabase();
        if( userDb == null ) {
            return;
        }
        try {
            final com.wikantik.auth.user.UserProfile wikiProfile = userDb.findByLoginName( loginName );
            if( wikiProfile.isLocked() ) {
                LOG.warn( "SSO login rejected: account is locked for user '{}'", loginName );
                throw new FailedLoginException( "Account is locked." );
            }
        } catch( final NoSuchPrincipalException e ) {
            LOG.debug( "SSO lock check: no local profile for '{}'; proceeding on IdP assertion", loginName );
        }
    }

    /**
     * Auto-provisions a local user profile when SSO is configured and one is needed. Runs only after the
     * principal is bound, i.e. after the adoption and lock checks have passed, so a refused login never
     * creates or links a local account.
     */
    static void provisionLocalProfile( final Engine engine, final String loginName, final String subject,
                                        final UserProfile profile ) {
        if( engine == null ) {
            return;
        }
        final SSOConfig ssoConfig = SSOConfigHolder.getConfig( engine );
        if( ssoConfig != null ) {
            new SSOAutoProvisionService( engine, ssoConfig ).provisionIfNeeded( loginName, subject, profile );
        }
    }

    /**
     * A login may bind to {@code loginName} only when no local profile exists
     * yet, or the existing profile is SSO-linked to the same {@code subject}.
     * This stops a hostile IdP from asserting a name that matches a local
     * account and inheriting its identity.
     *
     * <p>Without an engine or a user database there is nothing to collide with, so the link is allowed
     * (the latter is logged); an existing profile with no stored subject never matches.</p>
     */
    static boolean isLinkAllowed( final Engine engine, final String loginName, final String subject ) {
        if( engine == null ) {
            return true; // unit contexts with no engine: nothing to collide with
        }
        final UserDatabase userDb = AuthSubsystemBridge.fromLegacyEngine( engine ).users().getUserDatabase();
        if( userDb == null ) {
            LOG.warn( "SSO collision check skipped: UserDatabase unavailable for login '{}'.", loginName );
            return true;
        }
        try {
            final com.wikantik.auth.user.UserProfile existing = userDb.findByLoginName( loginName );
            final Object linked = existing.getAttributes().get( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
            return subject != null && subject.equals( linked );
        } catch( final NoSuchPrincipalException e ) {
            LOG.debug( "No user profile for login '{}'; no SSO identity collision: {}", loginName, e.getMessage() );
            return true; // no collision — fresh SSO identity
        }
    }
}
