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
package com.wikantik.search.embedding;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import com.wikantik.search.hybrid.PgVectorChunkVectorIndex;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * SQL side of {@link EmbeddingIndexService}: the chunk-selection statements, row mapping, the
 * dual-write upsert into {@code content_chunk_embeddings}, delete-by-model and the status query.
 * Every method opens and returns its own connection; none is held across an embedding call.
 */
final class EmbeddingRowStore {

    /** Initial keyset cursor: sorts before every real {@code (page_name, chunk_index)}. */
    static final String CURSOR_START_PAGE = "";
    static final int CURSOR_START_INDEX = -1;

    static final String SELECT_ALL_SQL =
        "SELECT id, text, heading_path, page_name, chunk_index FROM kg_content_chunks "
      + "WHERE (page_name, chunk_index) > (?, ?) ORDER BY page_name, chunk_index LIMIT ?";

    private static final String SELECT_BY_IDS_SQL =
        "SELECT id, text, heading_path, page_name, chunk_index FROM kg_content_chunks WHERE id = ANY( ? ) "
      + "ORDER BY page_name, chunk_index";

    /**
     * Stale-chunk selection: chunks with no embedding row for the given model yet,
     * OR whose {@code content_chunk_embeddings.updated} timestamp predates the chunk's
     * own {@code kg_content_chunks.modified} timestamp. Keyset-paged like {@link #SELECT_ALL_SQL}.
     */
    static final String SELECT_STALE_SQL =
        "SELECT c.id, c.text, c.heading_path, c.page_name, c.chunk_index "
      + "FROM kg_content_chunks c "
      + "LEFT JOIN content_chunk_embeddings e ON e.chunk_id = c.id AND e.model_code = ? "
      + "WHERE ( e.chunk_id IS NULL OR e.updated < c.modified ) AND (c.page_name, c.chunk_index) > (?, ?) "
      + "ORDER BY c.page_name, c.chunk_index LIMIT ?";

    /**
     * Upsert so both full rebuilds and incremental page-save calls converge.
     * Touches {@code updated} so operators can see when a row was last refreshed.
     * Dual-write: the legacy {@code vec BYTEA} column and the {@code embedding vector(1024)}
     * column (V032) are both populated, keeping both backends correct and rollback safe.
     */
    private static final String UPSERT_SQL =
        "INSERT INTO content_chunk_embeddings (chunk_id, model_code, dim, vec, embedding) "
      + "VALUES (?, ?, ?, ?, ?::vector) "
      + "ON CONFLICT (chunk_id, model_code) DO UPDATE SET "
      + "  vec = EXCLUDED.vec, dim = EXCLUDED.dim, "
      + "  embedding = EXCLUDED.embedding, updated = NOW()";

    private static final String DELETE_BY_MODEL_SQL =
        "DELETE FROM content_chunk_embeddings WHERE model_code = ?";

    /** One selected chunk, held only until its page of rows has been embedded. */
    record ChunkRow( UUID id, String pageName, int chunkIndex, String text, List< String > headingPath ) {}

    private final Jdbc jdbc;

    EmbeddingRowStore( final Jdbc jdbc ) {
        this.jdbc = jdbc;
    }

    /**
     * One short keyset-paged read strictly after {@code (page, index)}; the connection is released before
     * the caller embeds anything. {@code modelBound} statements take the model code as the first parameter.
     */
    List< ChunkRow > readChunkPage( final String modelCode, final String selectSql, final boolean modelBound,
                                    final String page, final int index, final int pageSize ) throws SQLException {
        return jdbc.query( selectSql, ps -> {
            int i = 1;
            if ( modelBound ) ps.setString( i++, modelCode );
            ps.setString( i++, page );
            ps.setInt( i++, index );
            ps.setInt( i, pageSize );
        }, EmbeddingRowStore::mapChunkRow );
    }

    List< ChunkRow > readChunksByIds( final UUID[] idArray ) throws SQLException {
        return jdbc.query( SELECT_BY_IDS_SQL,
            ps -> ps.setArray( 1, ps.getConnection().createArrayOf( "uuid", idArray ) ),
            EmbeddingRowStore::mapChunkRow );
    }

    /** Upserts the vectors in one short transaction on its own connection. */
    void upsert( final String modelCode, final List< UUID > ids, final List< float[] > vectors )
            throws SQLException {
        final List< SqlBinder > binders = buildUpsertBinders( modelCode, ids, vectors );
        jdbc.inTransaction( conn -> jdbc.batch( conn, UPSERT_SQL, binders ) );
    }

    int deleteByModel( final String modelCode ) throws SQLException {
        return jdbc.update( DELETE_BY_MODEL_SQL, ps -> ps.setString( 1, modelCode ) );
    }

    EmbeddingIndexService.Status status( final String modelCode ) throws SQLException {
        final String sql = "SELECT COUNT(*), MAX(dim), MAX(updated) "
                         + "FROM content_chunk_embeddings WHERE model_code = ?";
        return jdbc.queryOne( sql, ps -> ps.setString( 1, modelCode ), rs -> {
            final int rows = rs.getInt( 1 );
            final int dim = rs.getInt( 2 );
            final Timestamp ts = rs.getTimestamp( 3 );
            return new EmbeddingIndexService.Status( modelCode, dim, rows, ts == null ? null : ts.toInstant() );
        } ).orElseGet( () -> new EmbeddingIndexService.Status( modelCode, 0, 0, null ) );
    }

    private static ChunkRow mapChunkRow( final ResultSet rs ) throws SQLException {
        return new ChunkRow( rs.getObject( 1, UUID.class ), rs.getString( 4 ), rs.getInt( 5 ),
            rs.getString( 2 ), readHeadingPath( rs, 3 ) );
    }

    private static List< SqlBinder > buildUpsertBinders( final String modelCode,
                                                          final List< UUID > ids, final List< float[] > vectors ) {
        final List< SqlBinder > binders = new ArrayList<>( ids.size() );
        for( int i = 0; i < ids.size(); i++ ) {
            final UUID id = ids.get( i );
            final float[] v = vectors.get( i );
            binders.add( ps -> {
                ps.setObject( 1, id );
                ps.setString( 2, modelCode );
                ps.setInt( 3, v.length );
                ps.setBytes( 4, encodeVector( v ) );
                ps.setString( 5, PgVectorChunkVectorIndex.formatVector( v ) );
            } );
        }
        return binders;
    }

    /**
     * Reads a PostgreSQL {@code text[]} column as an immutable {@link List}.
     * Treats null columns as empty so root-level chunks (no heading context)
     * fall through to body-only embedding via {@link EmbeddingTextBuilder}.
     */
    private static List< String > readHeadingPath( final ResultSet rs, final int col ) throws SQLException {
        final Array arr = rs.getArray( col );
        if ( arr == null ) return List.of();
        final String[] raw = (String[]) arr.getArray();
        return raw == null ? List.of() : List.of( raw );
    }

    /**
     * Little-endian float32 byte stream — matches {@code VectorCodec.encode}
     * in the experiment package and pgvector's wire format so rows can
     * migrate across without re-embedding.
     */
    private static byte[] encodeVector( final float[] vec ) {
        final ByteBuffer buf = ByteBuffer.allocate( vec.length * Float.BYTES )
            .order( ByteOrder.LITTLE_ENDIAN );
        for( final float f : vec ) buf.putFloat( f );
        return buf.array();
    }
}
