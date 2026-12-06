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

import org.apache.lucene.document.Document;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.SearcherManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HnswHitResolverTest {

    private static < T > T getField( final Object target, final String name ) throws Exception {
        final Field f = LuceneHnswChunkVectorIndex.class.getDeclaredField( name );
        f.setAccessible( true );
        @SuppressWarnings( "unchecked" ) final T v = ( T ) f.get( target );
        return v;
    }

    /** Adds a vector-only doc: it is a KNN hit but carries no chunk-id docvalues. */
    private static void addVectorOnlyDoc( final LuceneHnswChunkVectorIndex idx, final float[] vec ) throws Exception {
        final IndexWriter writer = getField( idx, "writer" );
        final Document doc = new Document();
        doc.add( new KnnFloatVectorField( LuceneHnswChunkVectorIndex.FIELD_VEC, vec, VectorSimilarityFunction.COSINE ) );
        writer.addDocument( doc );
    }

    private static List< ScoredChunk > search( final LuceneHnswChunkVectorIndex idx, final float[] q, final int k )
            throws Exception {
        final SearcherManager sm = getField( idx, "searcherManager" );
        final IndexSearcher searcher = sm.acquire();
        try {
            return HnswHitResolver.searchAndResolve( searcher, q, k, k );
        } finally {
            sm.release( searcher );
        }
    }

    @Test
    void hitWithoutChunkIdDocvalueIsSkippedInMixedSegment() throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, new HnswParams( 16, 64, 100 ) );
        final UUID good = UUID.randomUUID();
        addVectorOnlyDoc( idx, new float[] { 1f, 0f, 0f } );               // nearest to the query, unresolvable
        idx.addOrReplace( good, "GoodPage", new float[] { 0.9f, 0.1f, 0f } );
        idx.commitAndRefresh();

        final List< ScoredChunk > out = search( idx, new float[] { 1f, 0f, 0f }, 5 );
        assertEquals( 1, out.size() );
        assertEquals( good, out.get( 0 ).chunkId() );
        assertEquals( "GoodPage", out.get( 0 ).pageName() );
    }

    @Test
    void leafWithNoDocvaluesAtAllIsSkipped() throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, new HnswParams( 16, 64, 100 ) );
        addVectorOnlyDoc( idx, new float[] { 1f, 0f, 0f } );
        idx.commitAndRefresh();                                            // segment 1: no chunk-id fields at all
        final UUID good = UUID.randomUUID();
        idx.addOrReplace( good, "GoodPage", new float[] { 0f, 1f, 0f } );
        idx.commitAndRefresh();                                            // segment 2: resolvable

        final List< ScoredChunk > out = search( idx, new float[] { 1f, 0f, 0f }, 5 );
        assertEquals( 1, out.size() );
        assertEquals( good, out.get( 0 ).chunkId() );
    }

    @Test
    void allHitsUnresolvableYieldsEmptyList() throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, new HnswParams( 16, 64, 100 ) );
        addVectorOnlyDoc( idx, new float[] { 1f, 0f, 0f } );
        idx.commitAndRefresh();
        assertEquals( List.of(), search( idx, new float[] { 1f, 0f, 0f }, 5 ) );
    }
}
