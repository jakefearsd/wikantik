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
package com.wikantik.auth.subsystem;

import com.wikantik.WikiEngine;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.Authorizer;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.acl.AclManager;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.identity.PublicIdentityHolder;
import com.wikantik.core.registry.EngineServiceRegistry;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Objects;

/**
 * Builds {@link AuthSubsystem.Services} from {@link AuthSubsystem.Deps}.
 *
 * <p>The four core auth managers are constructed by
 * {@code WikiEngine.initialize} via {@code initComponent}; this factory
 * only locates them on the engine's legacy registry, so a manager that is
 * not registered comes back {@code null} in the result.</p>
 */
public final class AuthSubsystemFactory {

    private static final Logger LOG = LogManager.getLogger( AuthSubsystemFactory.class );

    private AuthSubsystemFactory() {}

    /**
     * @param deps the upstream services; {@code core} and {@code engine} are required, {@code persistence} may be {@code null}
     * @return the typed bundle; never {@code null}, with a {@code null} member for each manager the engine has not registered
     * @throws NullPointerException if {@code deps}, its {@code core} or its {@code engine} is {@code null}
     */
    public static AuthSubsystem.Services create( final AuthSubsystem.Deps deps ) {
        Objects.requireNonNull( deps, "deps" );
        Objects.requireNonNull( deps.core(), "core" );
        // persistence is optional — engines that boot without a datasource
        // (test fixtures) still need the four auth managers wired up via the
        // legacy registry path, which doesn't touch PersistenceSubsystem.
        final WikiEngine engine = ( WikiEngine ) Objects.requireNonNull( deps.engine(), "engine" );

        final AuthenticationManager authentication = engine.getManager( AuthenticationManager.class );
        final AuthorizationManager  authorization  = engine.getManager( AuthorizationManager.class );
        final UserManager           users          = engine.getManager( UserManager.class );
        final GroupManager          groups         = engine.getManager( GroupManager.class );

        Authorizer webAuthorizer = null;
        if ( authorization != null ) {
            try {
                webAuthorizer = authorization.getAuthorizer();
            } catch ( final WikiSecurityException e ) {
                LOG.warn( "Authorizer not initialized: {}", e.getMessage() );
            }
        }

        final ApiKeyService apiKeys = ApiKeyServiceHolder.get(
            deps.core().properties().asProperties() );

        final AclManager aclManager = engine.getManager( AclManager.class );

        return new AuthSubsystem.Services(
            authentication,
            authorization,
            users,
            groups,
            webAuthorizer,
            apiKeys,
            /* securityVerifier — session-scoped, never part of the bundle */ null,
            aclManager,
            users == null ? null : publicIdentityFor( engine, users )
        );
    }

    /**
     * The engine's one {@link PublicIdentity}, bound to the user manager's database (database-less when the manager has none —
     * bare or mocked engines), and listening to the manager's profile events (the legacy {@code setUserProfile} path; the
     * REST/SCIM/SSO write paths invalidate it through {@code ProfileChangeNotifier}).
     *
     * <p>This runs for <em>every</em> snapshot built for the engine — the one {@code WikiEngine} wires, the rebuilds after a
     * manager hot-swap, and the throwaway ones {@link AuthSubsystemBridge} synthesises when a caller asks mid-initialisation —
     * so the identity lives in a {@link PublicIdentityHolder} that the engine creates up front and every build shares. A
     * bare or mocked engine has no holder; each build then gets its own identity, which is all such an engine needs.</p>
     */
    private static PublicIdentity publicIdentityFor( final WikiEngine engine, final UserManager users ) {
        final EngineServiceRegistry registry = engine.serviceRegistry();
        final PublicIdentityHolder shared = registry == null ? null : registry.get( PublicIdentityHolder.class );
        return ( shared != null ? shared : new PublicIdentityHolder() ).forUsers( users );
    }
}
