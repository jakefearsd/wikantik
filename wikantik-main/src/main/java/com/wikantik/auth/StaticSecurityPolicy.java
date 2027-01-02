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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.auth.permissions.AdminPermission;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.freshcookies.security.policy.LocalPolicy;

import javax.sql.DataSource;
import java.io.File;
import java.net.URL;
import java.security.CodeSource;
import java.security.Permission;
import java.security.Principal;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.WeakHashMap;

import static com.wikantik.auth.AuthorizationManager.DEFAULT_POLICY;
import static com.wikantik.auth.AuthorizationManager.POLICY;

/**
 * The static security policy behind {@link DefaultAuthorizationManager#allowedByLocalPolicy}: the database-backed
 * {@code policy_grants} table when {@code wikantik.datasource} is configured, else the file-based
 * {@code WEB-INF/wikantik.policy} fallback.
 *
 * <p>Why it exists: loading and consulting the policy is one responsibility with its own state (the database policy,
 * the file policy and the per-principal protection-domain cache) that no other part of the manager touches. The
 * invariant: when a database policy is set it alone decides; otherwise a file policy that is not yet loaded denies
 * everything (startup window) rather than failing. Logs go to the manager's logger.</p>
 */
final class StaticSecurityPolicy {

    private static final Logger LOG = LogManager.getLogger( DefaultAuthorizationManager.class );

    /** The file can name areas one by one, which nothing here can list; it knows a holder of all of them. */
    private static final Permission ANY_AREA = new AdminPermission( "*", AdminPermission.ACCESS_ACTION );

    /** ProtectionDomains per principal for the file policy; consulted by concurrent permission checks, hence synchronized. */
    private final Map< Principal, ProtectionDomain > cachedPds = Collections.synchronizedMap( new WeakHashMap<>() );

    private volatile LocalPolicy localPolicy;

    private DatabasePolicy databasePolicy;

    /** Initializes the database-backed policy when {@code wikantik.datasource} is configured, else the file-based fallback. */
    void initialize( final Engine engine, final Properties properties ) throws WikiException {
        final String datasource = properties.getProperty( AbstractJDBCDatabase.PROP_DATASOURCE );
        if ( datasource != null && !datasource.isBlank() ) {
            initializeDatabasePolicy( datasource );
        } else {
            initializeFilePolicy( engine, properties );
        }
    }

    private void initializeDatabasePolicy( final String datasource ) throws WikiException {
        try {
            final DataSource policyDs = JndiDataSources.lookupOrThrowNaming( datasource );
            databasePolicy = new DatabasePolicy( policyDs, DefaultAuthorizationManager.POLICY_TABLE );
            LOG.info( "Initialized database-backed security policy from JNDI DataSource: {}", datasource );
        } catch ( final Exception e ) {
            // LOG.error justified: without its security policy the wiki cannot authorize anything and does not start
            LOG.error( "Could not initialize database security policy: {}", e.getMessage() );
            throw new WikiException( "Could not initialize database security policy: " + e.getMessage(), e );
        }
    }

    /** File-based policy fallback (used by unit tests without JNDI). */
    void initializeFilePolicy( final Engine engine, final Properties properties ) throws WikiException {
        try {
            final String rawPolicyFileName = properties.getProperty( POLICY );
            final String policyFileName = ( rawPolicyFileName == null || rawPolicyFileName.isBlank() ) ? DEFAULT_POLICY : rawPolicyFileName;
            final URL policyURL = engine.findConfigFile( policyFileName );
            if (policyURL != null) {
                final File policyFile = new File( policyURL.toURI().getPath() );
                LOG.info("We found security policy URL: {} and transformed it to file {}", policyURL, policyFile.getAbsolutePath());
                final LocalPolicy newLocalPolicy = new LocalPolicy( policyFile, engine.getContentEncoding().displayName() );
                newLocalPolicy.refresh();
                localPolicy = newLocalPolicy;
                LOG.info( "Initialized default security policy: {} - anonymous access now permitted", policyFile.getAbsolutePath() );
            } else {
                final String sb = "JSPWiki was unable to initialize the default security policy (WEB-INF/wikantik.policy) file. "
                        + "Please ensure that the wikantik.policy file exists in the default location. "
                        + "This file should exist regardless of the existance of a global policy file. "
                        + "The global policy file is identified by the java.security.policy variable. ";
                final WikiSecurityException wse = new WikiSecurityException( sb );
                LOG.fatal( sb, wse );
                throw wse;
            }
        } catch ( final Exception e) {
            // LOG.error justified: without its security policy the wiki cannot authorize anything and does not start
            LOG.error("Could not initialize local security policy: {}", e.getMessage() );
            throw new WikiException( "Could not initialize local security policy: " + e.getMessage(), e );
        }
    }

    /**
     * True when the policy grants {@code permission} to any of {@code principals}.
     *
     * @param classLoader the class loader a file-policy protection domain is built with (the manager's own)
     */
    boolean allows( final Principal[] principals, final Permission permission, final ClassLoader classLoader ) {
        // Database-backed policy path
        if ( databasePolicy != null ) {
            for ( final Principal principal : principals ) {
                if ( databasePolicy.implies( principal, permission ) ) {
                    return true;
                }
            }
            return false;
        }

        // File-based policy path
        final LocalPolicy currentPolicy = localPolicy;
        if ( currentPolicy == null ) {
            LOG.warn( "Local security policy not yet initialized - denying access for permission: {}", permission );
            return false;
        }

        for ( final Principal principal : principals ) {
            // Get ProtectionDomain for this Principal from cache, or create new one
            ProtectionDomain pd = cachedPds.get( principal );
            if ( pd == null ) {
                final CodeSource cs = new CodeSource( null, (Certificate[])null );
                pd = new ProtectionDomain( cs, null, classLoader, new Principal[]{ principal } );
                cachedPds.put( principal, pd );
            }

            // Consult the local policy and get the answer
            if ( currentPolicy.implies( pd, permission ) ) {
                return true;
            }
        }
        return false;
    }

    /** What the policy allows a session from which administration is withheld: all that does not come from full rights. */
    boolean allowsReader( final Session session, final Permission permission, final ClassLoader loader ) {
        return !AdministrationLimit.isAdministration( permission )
                && ( allowsShortOfAll( session.getRoles(), permission, loader )
                    || session.isAuthenticated() && allowsShortOfAll( userGrantPrincipals( session ), permission, loader ) );
    }

    /**
     * As {@link #allows}, but a grant of everything does not count. In the policy file it never does: {@link LocalPolicy}
     * compares a permission only with grants of its own kind.
     */
    private boolean allowsShortOfAll( final Principal[] principals, final Permission permission, final ClassLoader loader ) {
        return databasePolicy != null ? Arrays.stream( principals ).anyMatch( p -> databasePolicy.impliesShortOfAll( p, permission ) )
                : allows( principals, permission, loader );
    }

    /** True when the policy lets the person of this session administer, also while the session itself may not. */
    boolean administers( final Session session, final Permission everything, final ClassLoader loader ) {
        final Principal[] roles = session.getSubject().getPrincipals().stream()
                .filter( AuthenticationManager::isRolePrincipal ).toArray( Principal[]::new );
        return administer( roles, everything, loader )
                || session.isAuthenticated() && administer( userGrantPrincipals( session ), everything, loader );
    }

    /** True when the policy grants any of {@code principals} everything, or an area of the administration. */
    boolean administer( final Principal[] principals, final Permission everything, final ClassLoader loader ) {
        return databasePolicy != null ? Arrays.stream( principals ).anyMatch( databasePolicy::grantsAdministration )
                : allows( principals, everything, loader ) || allows( principals, ANY_AREA, loader );
    }

    /**
     * The principals a user-targeted policy grant may match. Database grants name a user by login, so
     * only the session's login principal is offered; the user's full and wiki names are editable
     * profile data and never identify a grantee. The file-based fallback keeps its Java-policy
     * semantics (grants are typed by principal class there).
     */
    Principal[] userGrantPrincipals( final Session session ) {
        if ( databasePolicy == null ) {
            return session.getPrincipals();
        }
        final Principal login = session.getLoginPrincipal();
        return login == null ? new Principal[ 0 ] : new Principal[] { login };
    }

    /** The database-backed policy, or null when the file-based policy is in use. */
    DatabasePolicy databasePolicy() {
        return databasePolicy;
    }

    /** Replaces the database-backed policy (tests that need one without a JNDI DataSource). */
    void setDatabasePolicy( final DatabasePolicy policy ) {
        this.databasePolicy = policy;
    }

    /** The loaded file-based policy, or null before it loads. */
    LocalPolicy localPolicy() {
        return localPolicy;
    }

    /** Replaces the file-based policy (tests that simulate the startup window before it loads). */
    void setLocalPolicy( final LocalPolicy policy ) {
        this.localPolicy = policy;
    }
}
