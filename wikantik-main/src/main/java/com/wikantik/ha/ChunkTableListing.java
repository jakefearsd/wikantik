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

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Every row of the shared chunk tables as one signature per chunk: the chunk row's page, position, content hash and
 * modification time, plus its embeddings' models, dimensions and update times. Two listings compared row by row name
 * every chunk that was added, removed or rewritten between them, whatever the commit order of the writes (which a
 * count and a newest timestamp, as in {@link ChunkTableFingerprint}, cannot: a rewrite committed late by a
 * transaction that started early moves neither).
 *
 * <p>Every write to these tables sets the row's timestamp ({@code modified = CURRENT_TIMESTAMP} or {@code NOW()} in
 * {@code ContentChunkRepository}, {@code updated = NOW()} in {@code EmbeddingRowStore}), and two transactions never
 * share a microsecond start in practice, so a rewritten row's signature differs from its earlier one. The signature
 * is a 64-bit hash: an unrelated collision is a one in 2^64 event per changed row.</p>
 *
 * <p>Held compactly (three {@code long}s per chunk, sorted by id): about 1.2 MB for 50,000 chunks. Immutable.</p>
 */
final class ChunkTableListing {

    // Timestamps as epoch microseconds, so the text hashed does not depend on the session's time zone or DateStyle.
    static final String SQL = "SELECT c.id, hashtextextended(concat_ws('|', c.page_name, c.chunk_index, "
            + "c.content_hash, (extract(epoch FROM c.modified) * 1000000)::bigint, e.sig), 0) "
            + "FROM kg_content_chunks c LEFT JOIN (SELECT chunk_id, string_agg(concat_ws('@', model_code, dim, "
            + "(extract(epoch FROM updated) * 1000000)::bigint), ',' ORDER BY model_code) AS sig "
            + "FROM content_chunk_embeddings GROUP BY chunk_id) e ON e.chunk_id = c.id";

    private static final int FETCH_SIZE = 5_000;
    private static final Comparator< Row > BY_ID = Comparator.comparingLong( Row::hi ).thenComparingLong( Row::lo );

    private record Row( long hi, long lo, long signature ) {
        UUID id() {
            return new UUID( hi, lo );
        }
    }

    private final long[] hi;
    private final long[] lo;
    private final long[] signature;

    private ChunkTableListing( final List< Row > rows ) {
        rows.sort( BY_ID );
        final int n = rows.size();
        hi = new long[ n ];
        lo = new long[ n ];
        signature = new long[ n ];
        for ( int i = 0; i < n; i++ ) {
            final Row r = rows.get( i );
            hi[ i ] = r.hi();
            lo[ i ] = r.lo();
            signature[ i ] = r.signature();
        }
    }

    /** Reads both tables in one statement (one snapshot), streamed. */
    static ChunkTableListing read( final Jdbc jdbc ) throws SQLException {
        final List< Row > rows = new ArrayList<>();
        jdbc.forEachRow( SQL, SqlBinder.NONE, FETCH_SIZE, rs -> {
            final UUID id = rs.getObject( 1, UUID.class );
            rows.add( new Row( id.getMostSignificantBits(), id.getLeastSignificantBits(), rs.getLong( 2 ) ) );
        } );
        return new ChunkTableListing( rows );
    }

    /** A listing of these chunk signatures; for tests. */
    static ChunkTableListing of( final Map< UUID, Long > signatures ) {
        final List< Row > rows = new ArrayList<>( signatures.size() );
        signatures.forEach( ( id, sig ) -> rows.add(
                new Row( id.getMostSignificantBits(), id.getLeastSignificantBits(), sig ) ) );
        return new ChunkTableListing( rows );
    }

    /**
     * The chunks whose rows differ between {@code older} and this listing: added, removed or rewritten (either
     * direction gives the same set).
     */
    Set< UUID > changedSince( final ChunkTableListing older ) {
        final Set< UUID > changed = new HashSet<>();
        int i = 0;
        int j = 0;
        while ( i < size() || j < older.size() ) {
            final int cmp = order( i, older, j );
            if ( cmp < 0 ) {
                changed.add( new UUID( hi[ i ], lo[ i ] ) );
                i++;
            } else if ( cmp > 0 ) {
                changed.add( new UUID( older.hi[ j ], older.lo[ j ] ) );
                j++;
            } else {
                if ( signature[ i ] != older.signature[ j ] ) {
                    changed.add( new UUID( hi[ i ], lo[ i ] ) );
                }
                i++;
                j++;
            }
        }
        return changed;
    }

    /** Which of this listing's row {@code i} and {@code other}'s row {@code j} comes first; an exhausted side is last. */
    private int order( final int i, final ChunkTableListing other, final int j ) {
        if ( i == size() ) {
            return 1;
        }
        if ( j == other.size() ) {
            return -1;
        }
        final int byHi = Long.compare( hi[ i ], other.hi[ j ] );
        return byHi != 0 ? byHi : Long.compare( lo[ i ], other.lo[ j ] );
    }

    int size() {
        return hi.length;
    }

    @Override
    public String toString() {
        return "ChunkTableListing[" + size() + " chunks, " + Arrays.hashCode( signature ) + "]";
    }
}
