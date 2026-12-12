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
package com.wikantik.featured;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.wikantik.jdbc.Jdbc;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;

/** {@link FeaturedCurationStore} over the one-row {@code featured_curation} table. */
public final class JdbcFeaturedCurationStore implements FeaturedCurationStore {

    private static final Gson GSON = new GsonBuilder().create();
    private static final java.lang.reflect.Type ENTRIES = new TypeToken< List< CuratedEntry > >() { }.getType();

    private static final String SELECT =
        "SELECT source, curated::text, engagement::text, updated_by, updated_at FROM featured_curation WHERE id = 'front'";

    private static final String UPSERT = """
        INSERT INTO featured_curation (id, source, curated, engagement, updated_by, updated_at)
        VALUES ('front', ?, ?::jsonb, ?::jsonb, ?, COALESCE(?, now()))
        ON CONFLICT (id) DO UPDATE SET
            source = EXCLUDED.source, curated = EXCLUDED.curated, engagement = EXCLUDED.engagement,
            updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at
        """;

    private final Jdbc jdbc;

    public JdbcFeaturedCurationStore( final Jdbc jdbc ) {
        this.jdbc = jdbc;
    }

    @Override
    public CurationConfig load() {
        try {
            return jdbc.queryOne( SELECT, ps -> { }, rs -> {
                final EngagementSettings engagement = parseEngagement( rs.getString( 3 ) );
                final List< CuratedEntry > curated = GSON.fromJson( rs.getString( 2 ), ENTRIES );
                final OffsetDateTime at = rs.getObject( 5, OffsetDateTime.class );
                return new CurationConfig( rs.getString( 1 ), curated, engagement, rs.getString( 4 ),
                    at == null ? null : at.toInstant() );
            } ).orElseGet( CurationConfig::defaults );
        } catch ( final SQLException e ) {
            throw new IllegalStateException( "Could not load featured curation config: " + e.getMessage(), e );
        }
    }

    @Override
    public void save( final CurationConfig config ) {
        try {
            jdbc.update( UPSERT, ps -> {
                ps.setString( 1, config.source() );
                ps.setString( 2, GSON.toJson( config.curated() ) );
                ps.setString( 3, GSON.toJson( config.engagement() ) );
                ps.setString( 4, config.updatedBy() );
                if ( config.updatedAt() == null ) {
                    ps.setNull( 5, Types.TIMESTAMP_WITH_TIMEZONE );
                } else {
                    ps.setTimestamp( 5, Timestamp.from( config.updatedAt() ) );
                }
            } );
        } catch ( final SQLException e ) {
            throw new IllegalStateException( "Could not save featured curation config: " + e.getMessage(), e );
        }
    }

    private static EngagementSettings parseEngagement( final String json ) {
        final EngagementSettings parsed = json == null ? null : GSON.fromJson( json, EngagementSettings.class );
        return parsed == null ? EngagementSettings.defaults() : parsed;
    }
}
