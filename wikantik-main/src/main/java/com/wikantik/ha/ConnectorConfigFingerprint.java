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
package com.wikantik.ha;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Optional;

/**
 * A cheap fingerprint of the shared connector settings ({@code connector_configs} and {@code connector_credentials}):
 * a hash of every row. When it moves, the active container changed a connector and a standby rebuilds its registry;
 * otherwise it leaves the registry (and the HTTP clients its connectors hold) alone.
 */
public final class ConnectorConfigFingerprint {

    private static final Logger LOG = LogManager.getLogger( ConnectorConfigFingerprint.class );

    private static final String SQL = "SELECT (SELECT md5(coalesce(string_agg(c::text, '|' ORDER BY c.connector_id), "
            + "'')) FROM connector_configs c), (SELECT md5(coalesce(string_agg(k.connector_id || '/' || "
            + "k.credential_name || '/' || md5(k.ciphertext), '|' ORDER BY k.connector_id, k.credential_name), '')) "
            + "FROM connector_credentials k)";

    private final Jdbc jdbc;

    public ConnectorConfigFingerprint( final DataSource ds ) {
        this.jdbc = new Jdbc( ds );
    }

    /** The current fingerprint; empty (with a WARN) when the tables cannot be read. */
    public Optional< String > read() {
        try {
            return jdbc.queryOne( SQL, SqlBinder.NONE, rs -> rs.getString( 1 ) + "|" + rs.getString( 2 ) );
        } catch ( final SQLException | RuntimeException e ) {
            LOG.warn( "Could not read the connector settings' fingerprint; connectors are not checked this time: {}",
                    e.getMessage(), e );
            return Optional.empty();
        }
    }
}
