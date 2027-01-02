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

import com.wikantik.api.core.Session;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;
import java.util.Properties;
import java.util.function.LongSupplier;

import static com.wikantik.auth.DefaultAuthorizationManager.DEFAULT_BOOTSTRAP_MAX_AGE_SECONDS;
import static com.wikantik.auth.DefaultAuthorizationManager.PROP_BOOTSTRAP_ADMIN;
import static com.wikantik.auth.DefaultAuthorizationManager.PROP_BOOTSTRAP_MAX_AGE;

/**
 * The time-boxed bootstrap administrator override ({@code wikantik.admin.bootstrap}) of
 * {@link DefaultAuthorizationManager}.
 *
 * <p>Why it exists: the override is a self-contained rule (one login name, one expiry instant, one clock) that the
 * decision logic and the private-cluster check both consult before anything else. The invariant: it matches only an
 * authenticated session whose login principal carries exactly the configured name, and only before the expiry
 * instant; asserted (remembered-name) principals never qualify. Logs go to the manager's logger, so the
 * {@code CRITICAL} activation line keeps the logger name operators search for.</p>
 */
final class BootstrapAdminOverride {

    private static final Logger LOG = LogManager.getLogger( DefaultAuthorizationManager.class );

    /** The override's login name; null when none is configured. Volatile: read on every permission check, set at start-up. */
    private volatile String admin;

    /** Instant (clock millis) from which the override no longer matches; 0 when none is configured. */
    private volatile long expiresAt;

    private LongSupplier clock = System::currentTimeMillis;

    /** Applies the override from wiki properties, normalizing a blank value to "no override". */
    void configureFrom( final Properties properties ) {
        final String adminProp = properties.getProperty( PROP_BOOTSTRAP_ADMIN );
        if ( adminProp == null || adminProp.isBlank() ) {
            admin = null;  // normalize blank to null
            return;
        }
        long maxAgeSeconds = DEFAULT_BOOTSTRAP_MAX_AGE_SECONDS;
        final String maxAgeStr = properties.getProperty( PROP_BOOTSTRAP_MAX_AGE );
        if ( maxAgeStr != null ) {
            try {
                maxAgeSeconds = Long.parseLong( maxAgeStr.trim() );
            } catch ( final NumberFormatException e ) {
                LOG.warn( "Invalid {} value '{}', using default {}",
                        PROP_BOOTSTRAP_MAX_AGE, maxAgeStr, DEFAULT_BOOTSTRAP_MAX_AGE_SECONDS );
            }
        }
        configure( adminProp, maxAgeSeconds );
    }

    /**
     * Activates the override for {@code name} for the next {@code maxAgeSeconds}. A blank or null {@code name}
     * clears it.
     */
    void configure( final String name, final long maxAgeSeconds ) {
        if ( name == null || name.isBlank() ) {
            this.admin = null;
            this.expiresAt = 0L;
            return;
        }
        this.admin = name;
        this.expiresAt = clock.getAsLong() + maxAgeSeconds * 1000L;
        // LOG.error justified: an active bootstrap override bypasses every grant and must never go unnoticed
        LOG.error( "CRITICAL: BOOTSTRAP ADMIN OVERRIDE IS ACTIVE — user '{}' has AllPermission "
                + "regardless of database grants. Override expires in {} seconds. "
                + "Remove the {} property for production use.",
                name, maxAgeSeconds, PROP_BOOTSTRAP_ADMIN );
    }

    /** Installs the clock the expiry is measured against (deterministic tests). */
    void setClock( final LongSupplier clock ) {
        this.clock = clock;
    }

    /** The configured administrator login name, or null when no override is configured. */
    String admin() {
        return admin;
    }

    /** True when {@code session} is the bootstrap administrator and the override has not expired. */
    boolean matches( final Session session ) {
        if ( admin == null || clock.getAsLong() >= expiresAt ) {
            return false;
        }
        return !session.isAdministrationWithheld() && names( session );
    }

    /** True when {@code session} is signed in as the bootstrap administrator. */
    boolean names( final Session session ) {
        final String overrideAdmin = admin;
        if ( overrideAdmin == null || !session.isAuthenticated() ) {
            return false;
        }
        final Principal login = session.getLoginPrincipal();
        return login != null && overrideAdmin.equals( login.getName() );
    }
}
