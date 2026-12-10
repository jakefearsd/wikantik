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
package com.wikantik.pagegraph.spine;

import com.wikantik.api.pagegraph.Audience;
import com.wikantik.api.pagegraph.Confidence;
import com.wikantik.api.pagegraph.Verification;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@RequiresPostgres
class PageVerificationDaoTest {

    private DataSource ds;
    private PageVerificationDao dao;

    @BeforeEach
    void setUp() throws Exception {
        ds = PostgresTestDb.createDataSource();
        // page_verification.canonical_id REFERENCES page_canonical_ids(canonical_id) ON DELETE
        // CASCADE (bin/db/migrations/V014) — truncating page_canonical_ids CASCADEs into
        // page_verification too, but both are listed explicitly for clarity.
        PostgresTestDb.truncate( "page_canonical_ids", "page_verification" );
        try ( Connection c = ds.getConnection(); Statement s = c.createStatement() ) {
            s.executeUpdate( "INSERT INTO page_canonical_ids (canonical_id, current_slug, title, type) " +
                "VALUES ('01AAAAAAAAAAAAAAAAAAAAAAAA', 'A', 'A', 'article')" );
            s.executeUpdate( "INSERT INTO page_canonical_ids (canonical_id, current_slug, title, type) " +
                "VALUES ('01BBBBBBBBBBBBBBBBBBBBBBBB', 'B', 'B', 'article')" );
        }
        this.dao = new PageVerificationDao( ds );
    }

    @Test
    void upsert_inserts_when_missing() {
        final Instant now = Instant.parse( "2026-04-25T12:00:00Z" );
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA",
                new Verification( now, "alice", Confidence.AUTHORITATIVE, Audience.HUMANS_AND_AGENTS ) );

        final var loaded = dao.findByCanonicalId( "01AAAAAAAAAAAAAAAAAAAAAAAA" ).orElseThrow();
        assertEquals( "alice", loaded.verifiedBy() );
        assertEquals( Confidence.AUTHORITATIVE, loaded.confidence() );
        assertEquals( Audience.HUMANS_AND_AGENTS, loaded.audience() );
        assertNotNull( loaded.verifiedAt() );
    }

    @Test
    void upsert_updates_when_present() {
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA",
                new Verification( Instant.parse( "2026-01-01T00:00:00Z" ), "alice",
                        Confidence.PROVISIONAL, Audience.HUMANS_AND_AGENTS ) );
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA",
                new Verification( Instant.parse( "2026-04-25T00:00:00Z" ), "bob",
                        Confidence.AUTHORITATIVE, Audience.AGENTS ) );

        final var loaded = dao.findByCanonicalId( "01AAAAAAAAAAAAAAAAAAAAAAAA" ).orElseThrow();
        assertEquals( "bob", loaded.verifiedBy() );
        assertEquals( Confidence.AUTHORITATIVE, loaded.confidence() );
        assertEquals( Audience.AGENTS, loaded.audience() );
    }

    @Test
    void unverified_record_persists_with_null_timestamp() {
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", Verification.unverified() );
        final var loaded = dao.findByCanonicalId( "01AAAAAAAAAAAAAAAAAAAAAAAA" ).orElseThrow();
        assertNull( loaded.verifiedAt() );
        assertNull( loaded.verifiedBy() );
        assertEquals( Confidence.PROVISIONAL, loaded.confidence() );
    }

    @Test
    void listCanonicalIdsByConfidence_filters_correctly() {
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA",
                new Verification( Instant.now(), "a", Confidence.AUTHORITATIVE, Audience.HUMANS_AND_AGENTS ) );
        dao.upsert( "01BBBBBBBBBBBBBBBBBBBBBBBB",
                new Verification( null, null, Confidence.STALE, Audience.HUMANS_AND_AGENTS ) );

        final List< String > stale = dao.listCanonicalIdsByConfidence( Confidence.STALE );
        assertEquals( 1, stale.size() );
        assertEquals( "01BBBBBBBBBBBBBBBBBBBBBBBB", stale.get( 0 ) );
    }

    @Test
    void deleteByCanonicalId_removes_row() {
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", Verification.unverified() );
        dao.deleteByCanonicalId( "01AAAAAAAAAAAAAAAAAAAAAAAA" );
        assertEquals( Optional.empty(), dao.findByCanonicalId( "01AAAAAAAAAAAAAAAAAAAAAAAA" ) );
    }

    private String rowVersion( final String id ) throws Exception {
        try ( Connection c = ds.getConnection(); Statement s = c.createStatement();
              var rs = s.executeQuery( "SELECT xmin::text || '/' || updated_at::text FROM page_verification " +
                      "WHERE canonical_id = '" + id + "'" ) ) {
            rs.next();
            return rs.getString( 1 );
        }
    }

    @Test
    void upsert_identicalValues_doesNotRewriteTheRow() throws Exception {
        final Verification v = new Verification( Instant.parse( "2026-04-25T12:00:00Z" ), "alice",
                Confidence.AUTHORITATIVE, Audience.HUMANS_AND_AGENTS );
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", v );
        final String before = rowVersion( "01AAAAAAAAAAAAAAAAAAAAAAAA" );
        Thread.sleep( 20 ); // sleep kept: advances the DB clock so a (wrongly) rewritten row would get a new updated_at
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", v );
        assertEquals( before, rowVersion( "01AAAAAAAAAAAAAAAAAAAAAAAA" ),
                "an identical upsert must not write a new tuple or bump updated_at" );
    }

    @Test
    void upsert_changedValues_stillUpdates() throws Exception {
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", new Verification( null, null,
                Confidence.PROVISIONAL, Audience.HUMANS_AND_AGENTS ) );
        final String before = rowVersion( "01AAAAAAAAAAAAAAAAAAAAAAAA" );
        Thread.sleep( 20 ); // sleep kept: advances the DB clock so a (wrongly) rewritten row would get a new updated_at
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", new Verification( Instant.parse( "2026-04-25T12:00:00Z" ),
                "bob", Confidence.AUTHORITATIVE, Audience.AGENTS ) );
        assertNotEquals( before, rowVersion( "01AAAAAAAAAAAAAAAAAAAAAAAA" ) );
        assertEquals( "bob", dao.findByCanonicalId( "01AAAAAAAAAAAAAAAAAAAAAAAA" ).orElseThrow().verifiedBy() );
    }

    @Test
    void findAll_returnsEveryRowKeyedById() {
        dao.upsert( "01AAAAAAAAAAAAAAAAAAAAAAAA", Verification.unverified() );
        dao.upsert( "01BBBBBBBBBBBBBBBBBBBBBBBB", new Verification( null, "carol",
                Confidence.STALE, Audience.AGENTS ) );
        final var all = dao.findAll();
        assertEquals( 2, all.size() );
        assertEquals( "carol", all.get( "01BBBBBBBBBBBBBBBBBBBBBBBB" ).verifiedBy() );
    }
}
