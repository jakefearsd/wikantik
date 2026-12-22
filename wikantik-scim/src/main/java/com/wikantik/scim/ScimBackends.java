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
package com.wikantik.scim;

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.audit.AuditCategory;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditOutcome;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.user.UserDatabase;
import org.apache.logging.log4j.Logger;

import java.time.Instant;

/**
 * Engine-backed manager lookups and audit recording shared by {@link ScimUserResource} and
 * {@link ScimGroupResource}.
 *
 * <p>Invariant: no method throws; a missing or failing backend yields {@code null} (callers answer
 * 503) and an audit failure is logged at WARN and swallowed. The caller's own {@link Logger} and
 * class label are passed in so log output stays attributed to the resource that asked.</p>
 */
final class ScimBackends {

    /** The audit actor, and the actor recorded by user lifecycle changes, for every SCIM write. */
    static final String SCIM_ACTOR = "scim";

    private ScimBackends() {}

    /** The user database, or {@code null} when the engine is absent, not a WikiEngine, or fails. */
    static UserDatabase userDatabase( final Engine engine, final Logger log, final String owner ) {
        if ( engine == null ) return null;
        try {
            if ( engine instanceof WikiEngine we ) {
                return we.getManager( UserManager.class ).getUserDatabase();
            }
            log.warn( "{}: engine is not a WikiEngine; cannot obtain UserDatabase", owner );
            return null;
        } catch ( final Exception e ) {
            log.warn( "{}: could not obtain UserDatabase: {}", owner, e.getMessage(), e );
            return null;
        }
    }

    /** The group manager, or {@code null} when the engine is absent, not a WikiEngine, or fails. */
    static GroupManager groupManager( final Engine engine, final Logger log, final String owner ) {
        if ( engine == null ) return null;
        try {
            if ( engine instanceof WikiEngine we ) {
                return we.getManager( GroupManager.class );
            }
            log.warn( "{}: engine is not a WikiEngine; cannot obtain GroupManager", owner );
            return null;
        } catch ( final Exception e ) {
            log.warn( "{}: could not obtain GroupManager: {}", owner, e.getMessage(), e );
            return null;
        }
    }

    /** The audit service, or {@code null} when unavailable. */
    static AuditService auditService( final Engine engine ) {
        return ( engine instanceof WikiEngine we ) ? we.getAuditService() : null;
    }

    /** Records one SCIM admin audit entry for {@code targetType} ("user" or "group"); never throws. */
    static void auditRecord( final Engine engine, final Logger log, final String eventType,
                             final AuditOutcome outcome, final String targetType, final String name ) {
        final AuditService audit = auditService( engine );
        if ( audit == null ) return;
        try {
            audit.record( AuditEntry.builder()
                    .eventTime( Instant.now() )
                    .category( AuditCategory.ADMIN )
                    .eventType( eventType )
                    .outcome( outcome )
                    .actorPrincipal( SCIM_ACTOR )
                    .actorType( "system" )
                    .targetType( targetType )
                    .targetId( name )
                    .targetLabel( name )
                    .build() );
        } catch ( final Exception e ) {
            log.warn( "SCIM audit record failed for event={} {}={}: {}", eventType, targetType, name,
                    e.getMessage(), e );
        }
    }
}
