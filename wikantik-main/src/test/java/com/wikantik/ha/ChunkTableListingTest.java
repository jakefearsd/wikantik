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
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The per-row listing of the shared chunk tables that a promotion compares with the listing its last successful reload
 * consumed: every chunk added, removed or rewritten in between is named, including a rewrite whose transaction started
 * before the newest committed one, which the cheap fingerprint (row counts, newest timestamps) cannot see.
 */
@RequiresPostgres
class ChunkTableListingTest {

    private DataSource ds;
    private ChunkTableFingerprint tables;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "content_chunk_embeddings", "kg_content_chunks" );
        tables = new ChunkTableFingerprint( ds );
    }

    @Test
    void nothingChangedNamesNothing() throws SQLException {
        insertChunk( "ListingPage", 0 );
        embed( "test-model" );

        final ChunkTableListing before = tables.listing().orElseThrow();
        final ChunkTableListing after = tables.listing().orElseThrow();

        assertEquals( 1, before.size() );
        assertEquals( Set.of(), after.changedSince( before ) );
    }

    @Test
    void anInsertAndADeleteAreNamed() throws SQLException {
        final UUID kept = insertChunk( "ListingPage", 0 );
        final UUID gone = insertChunk( "ListingPage", 1 );
        final ChunkTableListing before = tables.listing().orElseThrow();

        final UUID added = insertChunk( "ListingPage", 2 );
        update( "DELETE FROM kg_content_chunks WHERE id = '" + gone + "'" );

        assertEquals( Set.of( added, gone ), tables.listing().orElseThrow().changedSince( before ) );
        assertTrue( !tables.listing().orElseThrow().changedSince( before ).contains( kept ) );
    }

    @Test
    void aRewrittenChunkIsNamedEvenWhenItsTimestampIsNotTheNewest() throws SQLException {
        final UUID older = insertChunk( "ListingPage", 0 );
        insertChunk( "ListingPage", 1 );
        update( "UPDATE kg_content_chunks SET modified = now() - interval '1 hour' WHERE id = '" + older + "'" );
        final String cheapBefore = tables.read().orElseThrow();
        final ChunkTableListing before = tables.listing().orElseThrow();

        // A rewrite committed late by a transaction that started early: same row count, and its timestamp is still
        // older than the newest one, so the cheap fingerprint does not move.
        update( "UPDATE kg_content_chunks SET content_hash = 'rewritten', "
                + "modified = now() - interval '30 minutes' WHERE id = '" + older + "'" );

        assertEquals( cheapBefore, tables.read().orElseThrow(), "the cheap fingerprint misses this rewrite" );
        assertEquals( Set.of( older ), tables.listing().orElseThrow().changedSince( before ) );
    }

    @Test
    void aRenamedPageNamesItsChunks() throws SQLException {
        final UUID chunk = insertChunk( "OldName", 0 );
        final ChunkTableListing before = tables.listing().orElseThrow();

        update( "UPDATE kg_content_chunks SET page_name = 'NewName' WHERE id = '" + chunk + "'" );

        assertEquals( Set.of( chunk ), tables.listing().orElseThrow().changedSince( before ) );
    }

    @Test
    void anEmbeddingWrittenRewrittenOrDeletedNamesItsChunk() throws SQLException {
        final UUID chunk = insertChunk( "ListingPage", 0 );
        final ChunkTableListing bare = tables.listing().orElseThrow();

        embed( "test-model" );
        final ChunkTableListing embedded = tables.listing().orElseThrow();
        assertEquals( Set.of( chunk ), embedded.changedSince( bare ), "a new embedding" );

        update( "UPDATE content_chunk_embeddings SET updated = updated + interval '1 second'" );
        final ChunkTableListing reembedded = tables.listing().orElseThrow();
        assertEquals( Set.of( chunk ), reembedded.changedSince( embedded ), "a re-embedding" );

        embed( "other-model" );
        final ChunkTableListing twoModels = tables.listing().orElseThrow();
        assertEquals( Set.of( chunk ), twoModels.changedSince( reembedded ), "another model's embedding" );

        update( "DELETE FROM content_chunk_embeddings WHERE model_code = 'test-model'" );
        assertEquals( Set.of( chunk ), tables.listing().orElseThrow().changedSince( twoModels ), "a deleted one" );
    }

    @Test
    void listingsBuiltFromSignaturesCompareRowByRow() {
        final UUID a = UUID.randomUUID();
        final UUID b = UUID.randomUUID();
        final UUID c = UUID.randomUUID();
        final ChunkTableListing older = ChunkTableListing.of( Map.of( a, 1L, b, 2L ) );
        final ChunkTableListing newer = ChunkTableListing.of( Map.of( a, 1L, b, 3L, c, 4L ) );

        assertEquals( Set.of( b, c ), newer.changedSince( older ) );
        assertEquals( Set.of( b, c ), older.changedSince( newer ) );
        assertEquals( Set.of(), newer.changedSince( newer ) );
        assertEquals( 3, newer.size() );
    }

    @Test
    void aFailedReadIsEmpty() throws SQLException {
        final DataSource broken = mock( DataSource.class );
        when( broken.getConnection() ).thenThrow( new SQLException( "database is down" ) );

        assertTrue( new ChunkTableFingerprint( broken ).listing().isEmpty() );
    }

    private UUID insertChunk( final String page, final int index ) throws SQLException {
        return Jdbc.unguarded( ds ).queryOne( "INSERT INTO kg_content_chunks (page_name, chunk_index, text, char_count, "
                + "token_count_estimate, content_hash) VALUES (?, ?, 'some chunk text', 15, 4, 'hash') RETURNING id",
                ps -> {
                    ps.setString( 1, page );
                    ps.setInt( 2, index );
                }, rs -> rs.getObject( 1, UUID.class ) ).orElseThrow();
    }

    private void embed( final String model ) throws SQLException {
        Jdbc.unguarded( ds ).update( "INSERT INTO content_chunk_embeddings (chunk_id, model_code, dim, vec) "
                + "SELECT id, ?, 1, '\\x00000000'::bytea FROM kg_content_chunks", ps -> ps.setString( 1, model ) );
    }

    private void update( final String sql ) throws SQLException {
        Jdbc.unguarded( ds ).update( sql, ps -> { } );
    }
}
