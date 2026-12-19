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
 * A cheap fingerprint of the shared chunk tables ({@code kg_content_chunks}, {@code content_chunk_embeddings}): row
 * counts and newest change times. When it moves, the active container has written chunks or embeddings and a
 * standby's in-process chunk indexes are stale.
 */
public final class ChunkTableFingerprint {

    private static final Logger LOG = LogManager.getLogger( ChunkTableFingerprint.class );

    private static final String SQL = "SELECT (SELECT count(*) FROM kg_content_chunks), "
            + "(SELECT max(modified) FROM kg_content_chunks), (SELECT count(*) FROM content_chunk_embeddings), "
            + "(SELECT max(updated) FROM content_chunk_embeddings)";

    private final Jdbc jdbc;

    public ChunkTableFingerprint( final DataSource ds ) {
        this.jdbc = new Jdbc( ds );
    }

    /** The current fingerprint; empty (with a WARN) when the tables cannot be read. */
    public Optional< String > read() {
        try {
            return jdbc.queryOne( SQL, SqlBinder.NONE, rs -> rs.getLong( 1 ) + "|" + rs.getString( 2 ) + "|"
                    + rs.getLong( 3 ) + "|" + rs.getString( 4 ) );
        } catch ( final SQLException | RuntimeException e ) {
            LOG.warn( "Could not read the chunk tables' fingerprint; the chunk indexes are not checked this time: {}",
                    e.getMessage(), e );
            return Optional.empty();
        }
    }

    /**
     * Every chunk row's signature (see {@link ChunkTableListing}); empty (with a WARN) when the tables cannot be read.
     * Costs a scan of both tables, so it is read only around a reload and at promotion, not on every pass.
     */
    Optional< ChunkTableListing > listing() {
        try {
            return Optional.of( ChunkTableListing.read( jdbc ) );
        } catch ( final SQLException | RuntimeException e ) {
            LOG.warn( "Could not list the chunk tables; the chunk indexes are reloaded in full instead: {}",
                    e.getMessage(), e );
            return Optional.empty();
        }
    }
}
