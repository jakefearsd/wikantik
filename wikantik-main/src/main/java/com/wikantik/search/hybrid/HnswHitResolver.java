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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.TopDocs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Query side of {@link LuceneHnswChunkVectorIndex}: runs the KNN query and resolves each hit's chunk id and
 * page name from docvalues, in docid order so each leaf's iterators only move forward, then emits the
 * result in score order. Stateless; the caller owns the searcher acquire/release.
 *
 * <p>Invariant: the returned list is the first {@code k} resolvable hits in score order, scored as raw
 * cosine ({@code 2*score - 1}).</p>
 */
final class HnswHitResolver {

    // Kept as the index's logger name: operators grep logs by it.
    private static final Logger LOG = LogManager.getLogger( LuceneHnswChunkVectorIndex.class );

    private HnswHitResolver() {
    }

    static int leafCount( final IndexSearcher searcher ) {
        return searcher.getIndexReader().leaves().size();
    }

    static int numDocs( final IndexSearcher searcher ) {
        return searcher.getIndexReader().numDocs();
    }

    /** Rejects a null/wrong-sized query vector or a non-positive {@code k}. */
    static void requireValidQuery( final float[] queryVec, final int k, final int dim ) {
        if ( queryVec == null ) throw new IllegalArgumentException( "queryVec must not be null" );
        if ( k <= 0 ) throw new IllegalArgumentException( "k must be positive, got " + k );
        if ( queryVec.length != dim ) {
            throw new IllegalStateException( "queryVec length " + queryVec.length
                + " does not match index dimension " + dim );
        }
    }

    /**
     * Runs the KNN query and turns its hits into at most {@code k} scored chunks in score order.
     *
     * <p>Resolves the docvalues in DOCID order, acquiring SortedDocValues once per
     * (leaf, field) instead of once per hit.
     * {@code getSortedDocValues()} is not a cheap accessor: it constructs a fresh TermsDict with its own
     * block buffers. Called twice per hit at the shipped k=300 that is up to 600 constructions per query,
     * and it measured as the single largest allocator in the process (TermsDict.&lt;init&gt; = 11% of ALL
     * allocation samples; topKChunks = 41% overall).</p>
     *
     * <p>The previous per-hit acquisition existed because {@code advanceExact} is forward-only while KNN
     * hits arrive in SCORE order, so one shared iterator would seek backwards. Walking a docid-SORTED
     * batch fixes that properly: a single iterator per leaf only ever moves forward. Results are then
     * emitted in the original score order, so the returned list is byte-identical to what the per-hit
     * version produced; this is purely an allocation fix and cannot move the nDCG parity gate.</p>
     *
     * <p>Batching by remaining-needed keeps the work O(k), not O(fetch): normally one batch of k resolves
     * cleanly and the loop exits. Extra batches only happen in the should-never-happen case of a hit with
     * a missing docvalue.</p>
     */
    static List< ScoredChunk > searchAndResolve( final IndexSearcher searcher, final float[] queryVec,
                                                 final int k, final int efSearch ) throws IOException {
        final int fetch = Math.max( k, efSearch );
        final KnnFloatVectorQuery query = new KnnFloatVectorQuery( LuceneHnswChunkVectorIndex.FIELD_VEC, queryVec, fetch );
        final TopDocs hits = searcher.search( query, fetch );
        final List< LeafReaderContext > leaves = searcher.getIndexReader().leaves();
        final int hitCount = hits.scoreDocs.length;
        final long[] chunkIdHi = new long[ hitCount ];
        final long[] chunkIdLo = new long[ hitCount ];
        final String[] pageNames = new String[ hitCount ];
        final boolean[] resolved = new boolean[ hitCount ];

        int cursor = 0;
        int resolvedCount = 0;
        while ( resolvedCount < k && cursor < hitCount ) {
            final int end = Math.min( hitCount, cursor + ( k - resolvedCount ) );
            // Pack (docid, scoreDocs index) so one primitive sort orders the batch by docid while
            // remembering each hit's score-order position. docids are non-negative, so the packed
            // high bits sort correctly.
            final long[] byDocId = new long[ end - cursor ];
            for ( int i = cursor; i < end; i++ ) {
                byDocId[ i - cursor ] = ( ( long ) hits.scoreDocs[ i ].doc << 32 ) | ( i & 0xffffffffL );
            }
            Arrays.sort( byDocId );
            resolvedCount += resolveBatch( byDocId, leaves, chunkIdHi, chunkIdLo, pageNames, resolved );
            cursor = end;
        }

        // Emit in the original SCORE order, taking the first k that resolved -
        // exactly the selection the per-hit loop made.
        final List< ScoredChunk > out = new ArrayList<>( Math.min( k, hitCount ) );
        for ( int i = 0; i < hitCount && out.size() < k; i++ ) {
            if ( !resolved[ i ] ) continue;
            final double cosine = 2.0 * hits.scoreDocs[ i ].score - 1.0;
            out.add( new ScoredChunk( new UUID( chunkIdHi[ i ], chunkIdLo[ i ] ), pageNames[ i ], cosine ) );
        }
        return out;
    }

    /**
     * Resolves one docid-SORTED batch of hits, writing each hit's chunk id and page name into
     * the per-query buffers at its original score-order index, and returns how many it resolved.
     *
     * <p>Because the batch is ordered by docid, a single docvalues iterator per leaf only ever
     * moves forward, which is the whole point of the batching: {@code advanceExact} is
     * forward-only, so the previous per-hit acquisition had to construct a fresh iterator for
     * every hit. Extracted from {@link LuceneHnswChunkVectorIndex#topKChunks} to keep that method under the
     * cognitive-complexity ratchet; the logic is unchanged.</p>
     *
     * @return the number of hits in this batch whose docvalues resolved
     */
    private static int resolveBatch( final long[] byDocId, final List< LeafReaderContext > leaves,
                              final long[] chunkIdHi, final long[] chunkIdLo,
                              final String[] pageNames, final boolean[] resolved ) throws IOException {
        int leafIndex = -1;
        LeafReaderContext ctx = null;
        NumericDocValues hiDv = null;
        NumericDocValues loDv = null;
        SortedDocValues pgDv = null;
        int count = 0;
        for ( final long packed : byDocId ) {
            final int doc = ( int ) ( packed >>> 32 );
            final int hitIndex = ( int ) ( packed & 0xffffffffL );
            final int li = ReaderUtil.subIndex( doc, leaves );
            if ( li != leafIndex ) {
                leafIndex = li;
                ctx = leaves.get( li );
                hiDv = ctx.reader().getNumericDocValues( LuceneHnswChunkVectorIndex.FIELD_CHUNK_ID_HI );
                loDv = ctx.reader().getNumericDocValues( LuceneHnswChunkVectorIndex.FIELD_CHUNK_ID_LO );
                pgDv = ctx.reader().getSortedDocValues( LuceneHnswChunkVectorIndex.FIELD_PAGE );
            }
            final int localDoc = doc - ctx.docBase;
            if ( hiDv == null || loDv == null
                    || !hiDv.advanceExact( localDoc ) || !loDv.advanceExact( localDoc ) ) {
                LOG.warn( "Lucene HNSW: no chunk_id docvalue for doc {}, skipping", doc );
                continue;
            }
            chunkIdHi[ hitIndex ] = hiDv.longValue();
            chunkIdLo[ hitIndex ] = loDv.longValue();
            pageNames[ hitIndex ] = ( pgDv != null && pgDv.advanceExact( localDoc ) )
                ? pgDv.lookupOrd( pgDv.ordValue() ).utf8ToString()
                : "";
            resolved[ hitIndex ] = true;
            count++;
        }
        return count;
    }
}
