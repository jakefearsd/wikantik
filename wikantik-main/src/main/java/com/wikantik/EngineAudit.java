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
package com.wikantik;

import com.wikantik.audit.AuditReadPolicy;
import com.wikantik.audit.AuditService;
import com.wikantik.audit.AuditWiringHelper;
import com.wikantik.auth.AbstractJDBCDatabase;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;

/**
 * Null-safe reads of the engine's wired audit holder and the audit DataSource lookup.
 *
 * <p>Extracted from {@link WikiEngine}, which keeps the holder itself in its {@code auditWired} field (tests in other
 * modules install a stub there by reflection). Invariant: a null holder means "no datasource, no auditing", and
 * every method here answers that case without throwing. Logs under the {@code WikiEngine} logger.</p>
 */
final class EngineAudit {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    private EngineAudit() {
    }

    /** The audit DataSource, or {@code null} (logged) when JNDI does not resolve one. */
    static javax.sql.DataSource dataSource( final Properties props ) {
        try {
            final String datasource = AbstractJDBCDatabase.datasourceName( props );
            return EngineBootstrap.resolveConfiguredDataSource( datasource );
        } catch ( final javax.naming.NamingException e ) {
            LOG.warn( "Audit subsystem: no JNDI DataSource resolved ({}); audit log disabled.",
                    e.getMessage() );
            return null;
        }
    }

    /** The async audit service; {@code null} when no datasource is configured. */
    static AuditService service( final AuditWiringHelper.Wired wired ) {
        return wired == null ? null : wired.service();
    }

    /** The read-audit policy; {@code null} when no datasource is configured. */
    static AuditReadPolicy readPolicy( final AuditWiringHelper.Wired wired ) {
        return wired == null ? null : wired.readPolicy();
    }

    /** Stops the audit writer once its queue is written (bounded at 10 s); a second call finds nothing left to do. */
    static void drain( final AuditWiringHelper.Wired wired ) {
        if ( wired != null && wired.writer() != null ) {
            wired.writer().shutdownAndDrain( java.time.Duration.ofSeconds( 10 ) );
        }
    }
}
