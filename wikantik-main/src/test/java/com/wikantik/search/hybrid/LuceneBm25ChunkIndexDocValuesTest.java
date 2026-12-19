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

import com.wikantik.search.hybrid.LuceneBm25ChunkIndex.IndexedChunk;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.SearcherManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Perf O2 (2026-12-18): {@code topKChunks} reads the chunk id and page from docvalues, not from stored
 * documents (an LZ4 block decompression per hit, 23% of CPU at the knee).
 */
class LuceneBm25ChunkIndexDocValuesTest {

    private static List< IndexedChunk > fixture() {
        final List< IndexedChunk > chunks = new ArrayList<>();
        for ( int i = 0; i < 60; i++ ) {
            chunks.add( new IndexedChunk( new UUID( i * 31L - 500, -i * 977L ), "Page" + ( i % 9 ),
                "alpha " + ( i % 4 == 0 ? "rare" : "common" ) + " token" + i + " shared body text " + ( i % 3 ) ) );
        }
        return chunks;
    }

    /** Pin: ids, pages and order for a fixed fixture and queries, recorded against the stored-fields code. */
    @Test
    void topKIdsPagesAndOrderArePinned() {
        final LuceneBm25ChunkIndex idx = new LuceneBm25ChunkIndex( fixture() );
        final List< ScoredChunk > rare = idx.topKChunks( "rare alpha", 100 );
        assertEquals( 60, rare.size() );
        for ( int i = 0; i < rare.size(); i++ ) {
            final ScoredChunk sc = rare.get( i );
            final int n = findIndex( sc );
            assertEquals( "Page" + ( n % 9 ), sc.pageName() );
            if ( i < 15 ) assertEquals( 0, n % 4, "rare chunks must rank first, rank " + i );
            if ( i > 0 ) assertFalse( rare.get( i - 1 ).score() < sc.score() );
        }
        final List< ScoredChunk > one = idx.topKChunks( "token17", 5 );
        assertEquals( 1, one.size() );
        assertEquals( new UUID( 17 * 31L - 500, -17 * 977L ), one.get( 0 ).chunkId() );
        assertEquals( "Page8", one.get( 0 ).pageName() );
    }

    private static int findIndex( final ScoredChunk sc ) {
        for ( int i = 0; i < 60; i++ ) {
            if ( new UUID( i * 31L - 500, -i * 977L ).equals( sc.chunkId() ) ) return i;
        }
        throw new AssertionError( "unknown chunk " + sc.chunkId() );
    }

    /** Mechanism: every leaf carries id/page docvalues and the stored document no longer holds them. */
    @Test
    void idAndPageAreDocValuesAndNotStored() throws Exception {
        final LuceneBm25ChunkIndex idx = new LuceneBm25ChunkIndex( fixture() );
        final Field f = LuceneBm25ChunkIndex.class.getDeclaredField( "searcherManager" );
        f.setAccessible( true );
        final SearcherManager sm = ( SearcherManager ) f.get( idx );
        final IndexSearcher s = sm.acquire();
        try {
            for ( final LeafReaderContext ctx : s.getIndexReader().leaves() ) {
                assertNotNull( ctx.reader().getNumericDocValues( "chunk_id_hi" ), "chunk_id_hi docvalues" );
                assertNotNull( ctx.reader().getNumericDocValues( "chunk_id_lo" ), "chunk_id_lo docvalues" );
                assertNotNull( ctx.reader().getSortedDocValues( "page_name" ), "page_name docvalues" );
            }
            assertNull( s.storedFields().document( 0 ).get( "chunk_id" ), "chunk_id must not be stored" );
            assertNull( s.storedFields().document( 0 ).get( "page_name" ), "page_name must not be stored" );
        } finally {
            sm.release( s );
        }
    }
}
