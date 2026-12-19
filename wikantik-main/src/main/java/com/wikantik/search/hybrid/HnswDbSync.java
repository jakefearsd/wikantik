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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Reads chunk embeddings from {@code content_chunk_embeddings} for {@link LuceneHnswChunkVectorIndex}. */
final class HnswDbSync {

    private static final Logger LOG = LogManager.getLogger( LuceneHnswChunkVectorIndex.class );

    private static final String LOAD_SQL =
        "SELECT e.chunk_id, c.page_name, e.dim, e.vec "
      + "FROM content_chunk_embeddings e "
      + "JOIN kg_content_chunks c ON c.id = e.chunk_id "
      + "WHERE e.model_code = ?";

    private static final String LOAD_BY_IDS_SQL =
        "SELECT e.chunk_id, c.page_name, e.dim, e.vec "
      + "FROM content_chunk_embeddings e "
      + "JOIN kg_content_chunks c ON c.id = e.chunk_id "
      + "WHERE e.model_code = ? AND e.chunk_id = ANY (?)";

    private static final String IDS_SQL =
        "SELECT chunk_id FROM content_chunk_embeddings WHERE model_code = ?";

    /** Receives each decoded row. */
    @FunctionalInterface
    interface ChunkSink {
        void put( UUID chunkId, String pageName, float[] vec );
    }

    private final Jdbc jdbc;
    private final String modelCode;
    private final int dim;

    HnswDbSync( final Jdbc jdbc, final String modelCode, final int dim ) {
        this.jdbc = jdbc;
        this.modelCode = modelCode;
        this.dim = dim;
    }

    /** Thrown out of {@link #loadAll} when {@code stop} turned true: the load was abandoned, not failed. */
    static final class LoadStoppedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        LoadStoppedException() {
            super( "load stopped", null, false, false );
        }
    }

    /**
     * Streams every embedding of the model into {@code sink}; returns how many rows were usable. Checks {@code stop}
     * before each row and, once it is true, ends the stream with a {@link LoadStoppedException}.
     */
    int loadAll( final ChunkSink sink, final java.util.function.BooleanSupplier stop ) throws SQLException {
        final int[] loaded = { 0 };
        jdbc.forEachRow( LOAD_SQL, ps -> ps.setString( 1, modelCode ), 500, rs -> {
            if ( stop.getAsBoolean() ) throw new LoadStoppedException();
            if ( decode( rs, sink ) != null ) loaded[ 0 ]++;
        } );
        return loaded[ 0 ];
    }

    /** Every chunk that has an embedding of the model. */
    Set< UUID > ids() throws SQLException {
        return new HashSet<>( jdbc.query( IDS_SQL, ps -> ps.setString( 1, modelCode ),
            rs -> rs.getObject( 1, UUID.class ) ) );
    }

    /** Streams the embeddings of {@code ids} into {@code sink}; returns the ids that were present and usable. */
    Set< UUID > loadByIds( final Collection< UUID > ids, final ChunkSink sink ) throws SQLException {
        final UUID[] arr = ids.toArray( new UUID[ 0 ] );
        final Set< UUID > seen = new HashSet<>();
        jdbc.withConnection( conn -> {
            jdbc.forEachRow( conn, LOAD_BY_IDS_SQL,
                ps -> {
                    ps.setString( 1, modelCode );
                    ps.setArray( 2, conn.createArrayOf( "uuid", arr ) );
                },
                0,
                rs -> {
                    final UUID id = decode( rs, sink );
                    if ( id != null ) seen.add( id );
                } );
            return null;
        } );
        return seen;
    }

    /**
     * Decodes one result-set row into the sink. Returns the chunk id, or null if the row was skipped. Only the decode
     * is guarded: a failure inside the sink (a closed index, say) is not corruption and propagates to the caller.
     */
    private UUID decode( final ResultSet rs, final ChunkSink sink ) throws SQLException {
        final UUID id = rs.getObject( 1, UUID.class );
        final String page = rs.getString( 2 );
        final int rowDim = rs.getInt( 3 );
        final byte[] raw = rs.getBytes( 4 );
        if ( rowDim != dim ) {
            LOG.warn( "Lucene HNSW: chunk {} dim={} differs from index dim={}, skipping", id, rowDim, dim );
            return null;
        }
        final float[] v;
        try {
            v = ChunkVectorBytes.decode( id, raw, rowDim );
        } catch ( final IllegalStateException e ) {
            // Corrupt vector bytes (length mismatch) — skip the row rather than let
            // the unchecked exception escape reload()/the constructor and disable the
            // whole backend. Fail-closed: one bad row must not block boot.
            LOG.warn( "Lucene HNSW: skipping chunk {} with corrupt vector bytes: {}", id, e.getMessage() );
            return null;
        }
        if ( v == null ) return null;
        sink.put( id, page, v );
        return id;
    }
}
