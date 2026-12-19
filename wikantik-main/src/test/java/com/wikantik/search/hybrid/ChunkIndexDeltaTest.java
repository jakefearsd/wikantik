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
package com.wikantik.search.hybrid;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code applyDelta}, the promotion's alternative to a full reload: the named chunks are brought current and every
 * chunk the database no longer holds is dropped, including one a reload read and that was deleted afterwards without
 * appearing in either listing; nothing else is re-read.
 */
@RequiresPostgres
class ChunkIndexDeltaTest {

    private static final String MODEL = "delta-model";
    private static final int DIM = 3;

    private DataSource ds;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "content_chunk_embeddings", "kg_content_chunks" );
    }

    @Test
    void theDenseIndexAppliesTheChangedChunksAndDropsVanishedOnesWithoutAReload() throws SQLException {
        final UUID kept = chunk( "Kept", "kept text", 1f, 0f, 0f );
        final UUID changed = chunk( "Changed", "changed text", 0f, 1f, 0f );
        final UUID ghost = chunk( "Ghost", "ghost text", 0f, 0f, 1f );
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( ds, MODEL, DIM, new HnswParams( 16, 64, 100 ) );
        assertEquals( 3, idx.size() );

        sql( "DELETE FROM kg_content_chunks WHERE id = '" + ghost + "'" );   // in no listing: only the sweep sees it
        sql( "UPDATE content_chunk_embeddings SET vec = '\\x" + hex( 0f, 0f, 1f ) + "'::bytea, updated = now() "
                + "WHERE chunk_id = '" + changed + "'" );
        final UUID unnamed = chunk( "Unnamed", "unnamed text", 1f, 1f, 0f );   // not named: a reload would add it

        assertTrue( idx.applyDelta( Set.of( changed ) ) );

        assertEquals( 2, idx.size(), "the vanished chunk is gone and the unnamed one was not read" );
        assertEquals( changed, idx.topKChunks( new float[]{ 0f, 0f, 1f }, 1 ).get( 0 ).chunkId() );
        assertTrue( idx.topKChunks( new float[]{ 1f, 0f, 0f }, 3 ).stream().noneMatch( h -> h.chunkId().equals( unnamed ) ) );
        assertTrue( idx.topKChunks( new float[]{ 1f, 0f, 0f }, 3 ).stream().anyMatch( h -> h.chunkId().equals( kept ) ) );
    }

    @Test
    void theDenseIndexDropsAVectorWhoseEmbeddingAloneWasDeleted() throws SQLException {
        final UUID a = chunk( "A", "a text", 1f, 0f, 0f );
        chunk( "B", "b text", 0f, 1f, 0f );
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( ds, MODEL, DIM, new HnswParams( 16, 64, 100 ) );

        sql( "DELETE FROM content_chunk_embeddings WHERE chunk_id = '" + a + "'" );

        assertTrue( idx.applyDelta( Set.of() ) );
        assertEquals( 1, idx.size() );
    }

    @Test
    void theBm25IndexAppliesTheChangedChunksAndDropsVanishedOnesWithoutAReload() throws SQLException {
        chunk( "Kept", "steady lighthouse keeper", 1f, 0f, 0f );
        final UUID changed = chunk( "Changed", "original wording", 0f, 1f, 0f );
        final UUID ghost = chunk( "Ghost", "phantom vanished words", 0f, 0f, 1f );
        final LuceneBm25ChunkIndex idx = LuceneBm25ChunkIndex.fromDataSource( ds, LuceneBm25ChunkIndex.analyzerFor( "standard" ) );
        assertEquals( 3, idx.size() );

        sql( "DELETE FROM kg_content_chunks WHERE id = '" + ghost + "'" );
        sql( "UPDATE kg_content_chunks SET text = 'rewritten harbour wording', modified = now() WHERE id = '" + changed + "'" );
        chunk( "Unnamed", "unnamed meadow text", 1f, 1f, 0f );

        assertTrue( idx.applyDelta( List.of( changed ) ) );

        assertEquals( 2, idx.size(), "the vanished chunk is gone and the unnamed one was not read" );
        assertTrue( idx.topKChunks( "phantom", 5 ).isEmpty() );
        assertEquals( changed, idx.topKChunks( "harbour", 5 ).get( 0 ).chunkId() );
        assertTrue( idx.topKChunks( "original", 5 ).isEmpty() );
        assertTrue( idx.topKChunks( "meadow", 5 ).isEmpty() );
        assertEquals( 1, idx.topKChunks( "lighthouse", 5 ).size() );
    }

    @Test
    void nothingChangedAndNothingVanishedLeavesBothIndexesAsTheyWere() throws SQLException {
        chunk( "Kept", "steady lighthouse keeper", 1f, 0f, 0f );
        final LuceneHnswChunkVectorIndex dense = new LuceneHnswChunkVectorIndex( ds, MODEL, DIM, new HnswParams( 16, 64, 100 ) );
        final LuceneBm25ChunkIndex bm25 = LuceneBm25ChunkIndex.fromDataSource( ds, LuceneBm25ChunkIndex.analyzerFor( "standard" ) );

        assertTrue( dense.applyDelta( Set.of() ) );
        assertTrue( bm25.applyDelta( Set.of() ) );

        assertEquals( 1, dense.size() );
        assertEquals( 1, bm25.size() );
    }

    private UUID chunk( final String page, final String text, final float... vec ) throws SQLException {
        final UUID id = Jdbc.unguarded( ds ).queryOne( "INSERT INTO kg_content_chunks (page_name, chunk_index, text, "
                + "char_count, token_count_estimate, content_hash) VALUES (?, 0, ?, ?, 1, ?) RETURNING id", ps -> {
                    ps.setString( 1, page );
                    ps.setString( 2, text );
                    ps.setInt( 3, text.length() );
                    ps.setString( 4, UUID.randomUUID().toString() );
                }, rs -> rs.getObject( 1, UUID.class ) ).orElseThrow();
        sql( "INSERT INTO content_chunk_embeddings (chunk_id, model_code, dim, vec) VALUES ('" + id + "', '" + MODEL
                + "', " + DIM + ", '\\x" + hex( vec ) + "'::bytea)" );
        return id;
    }

    private void sql( final String statement ) throws SQLException {
        Jdbc.unguarded( ds ).update( statement, ps -> { } );
    }

    private static String hex( final float... v ) {
        final ByteBuffer bb = ByteBuffer.allocate( v.length * Float.BYTES ).order( ByteOrder.LITTLE_ENDIAN );
        for ( final float f : v ) bb.putFloat( f );
        final StringBuilder sb = new StringBuilder();
        for ( final byte b : bb.array() ) sb.append( String.format( "%02x", b ) );
        return sb.toString();
    }
}
