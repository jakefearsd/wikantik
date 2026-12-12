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

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@RequiresPostgres
class JdbcFeaturedCurationStoreTest {

    private DataSource ds;
    private JdbcFeaturedCurationStore store;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "featured_curation" );
        store = new JdbcFeaturedCurationStore( new Jdbc( ds ) );
    }

    private static CurationConfig sample( final String source, final String by ) {
        return new CurationConfig( source,
            List.of( new CuratedEntry( "01ABC", "T", "S" ), new CuratedEntry( "01DEF", null, null ) ),
            new EngagementSettings( 7, "visitors", 0 ), by, Instant.parse( "2026-12-12T10:00:00Z" ) );
    }

    @Test
    void loadWithNoRowGivesDefaults() {
        assertEquals( CurationConfig.defaults(), store.load() );
    }

    @Test
    void saveThenLoadRoundTripsEveryField() {
        final CurationConfig c = sample( "curated", "janne" );
        store.save( c );
        assertEquals( c, store.load() );
    }

    @Test
    void aSecondSaveReplacesTheFirst() throws Exception {
        store.save( sample( "curated", "janne" ) );
        final CurationConfig second = new CurationConfig( "engagement", List.of(),
            EngagementSettings.defaults(), "kim", Instant.parse( "2026-12-13T10:00:00Z" ) );
        store.save( second );
        assertEquals( second, store.load() );
        try ( Connection conn = ds.getConnection(); Statement st = conn.createStatement();
              ResultSet rs = st.executeQuery( "SELECT count(*) FROM featured_curation" ) ) {
            assertTrue( rs.next() );
            assertEquals( 1, rs.getInt( 1 ) );
        }
    }

    private void insertRaw( final String source, final String curated, final String engagement ) throws Exception {
        try ( Connection conn = ds.getConnection(); Statement st = conn.createStatement() ) {
            st.execute( "INSERT INTO featured_curation (id, source, curated, engagement) VALUES ('front', '"
                + source + "', '" + curated + "'::jsonb, '" + engagement + "'::jsonb)" );
        }
    }

    @Test
    void aRowWithTheColumnDefaultEngagementLoadsWithDefaults() throws Exception {
        insertRaw( "curated", "[]", "{}" );
        final CurationConfig c = store.load();
        assertEquals( EngagementSettings.defaults(), c.engagement() );
        assertEquals( "curated", c.source() );
    }

    @Test
    void corruptCuratedJsonLoadsWithoutThrowing() throws Exception {
        insertRaw( "curated", "[{\"id\":\"\"}]", "{\"days\":7,\"metric\":\"visitors\",\"minVisitors\":0}" );
        final CurationConfig c = store.load();
        assertTrue( c.curated().isEmpty() );
        assertEquals( new EngagementSettings( 7, "visitors", 0 ), c.engagement() );
    }

    @Test
    void notJsonObjectCuratedAndUnknownSourceFallBack() throws Exception {
        insertRaw( "bogus", "{\"x\":1}", "[1]" );
        final CurationConfig c = store.load();
        assertEquals( CurationConfig.defaults().source(), c.source() );
        assertTrue( c.curated().isEmpty() );
        assertEquals( EngagementSettings.defaults(), c.engagement() );
    }
}
