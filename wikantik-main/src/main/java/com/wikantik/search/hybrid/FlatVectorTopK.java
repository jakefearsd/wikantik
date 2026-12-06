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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Brute-force top-k scan over a flat float32 vector buffer, used by {@link InMemoryChunkVectorIndex}.
 * Pure functions over the arrays it is given: no state, no I/O.
 *
 * <p>Invariant: results are best-first by dot-product score; on equal scores the heap keeps the
 * earlier row (a later row must be strictly greater to displace the minimum), so ordering is
 * deterministic and identical to the pre-extraction implementation.</p>
 */
final class FlatVectorTopK {

    private FlatVectorTopK() {
    }

    /** Top {@code k} rows of the {@code N*dim} buffer by dot product against {@code queryVec}, best first. */
    static List< ScoredChunk > topK( final UUID[] chunkIds, final String[] pageNames, final float[] flat,
                                     final int dim, final float[] queryVec, final int k ) {
        final int n = chunkIds.length;
        final int effectiveK = Math.min( k, n );

        // Manual k-sized binary min-heap with parallel score/idx arrays. We compute
        // the dot product once per row inline and only retain the top-k entries —
        // no per-query double[N] allocation, no boxing.
        final double[] heapScore = new double[ effectiveK ];
        final int[] heapIdx = new int[ effectiveK ];
        int heapSize = 0;

        for( int i = 0; i < n; i++ ) {
            final double score = dotAt( flat, i * dim, queryVec, dim );
            if ( heapSize < effectiveK ) {
                heapScore[ heapSize ] = score;
                heapIdx[ heapSize ] = i;
                heapSize++;
                siftUp( heapScore, heapIdx, heapSize - 1 );
            } else if ( score > heapScore[ 0 ] ) {
                heapScore[ 0 ] = score;
                heapIdx[ 0 ] = i;
                siftDown( heapScore, heapIdx, heapSize );
            }
        }

        // Pop smallest-first into a buffer, then reverse so callers see best-first.
        final ScoredChunk[] buf = new ScoredChunk[ heapSize ];
        for( int popped = 0; heapSize > 0; popped++ ) {
            final int rowIdx = heapIdx[ 0 ];
            buf[ popped ] = new ScoredChunk( chunkIds[ rowIdx ], pageNames[ rowIdx ], heapScore[ 0 ] );
            heapSize--;
            if ( heapSize > 0 ) {
                heapScore[ 0 ] = heapScore[ heapSize ];
                heapIdx[ 0 ] = heapIdx[ heapSize ];
                siftDown( heapScore, heapIdx, heapSize );
            }
        }
        final List< ScoredChunk > out = new ArrayList<>( buf.length );
        for( int j = buf.length - 1; j >= 0; j-- ) {
            out.add( buf[ j ] );
        }
        return out;
    }

    private static void siftUp( final double[] score, final int[] idx, final int from ) {
        int i = from;
        while( i > 0 ) {
            final int parent = ( i - 1 ) >>> 1;
            if ( score[ i ] < score[ parent ] ) {
                swap( score, idx, i, parent );
                i = parent;
            } else {
                break;
            }
        }
    }

    private static void siftDown( final double[] score, final int[] idx, final int size ) {
        int i = 0;
        while( true ) {
            final int left = ( i << 1 ) + 1;
            final int right = left + 1;
            int smallest = i;
            if ( left < size && score[ left ] < score[ smallest ] ) smallest = left;
            if ( right < size && score[ right ] < score[ smallest ] ) smallest = right;
            if ( smallest == i ) break;
            swap( score, idx, i, smallest );
            i = smallest;
        }
    }

    private static void swap( final double[] score, final int[] idx, final int a, final int b ) {
        final double sTmp = score[ a ]; score[ a ] = score[ b ]; score[ b ] = sTmp;
        final int iTmp = idx[ a ]; idx[ a ] = idx[ b ]; idx[ b ] = iTmp;
    }

    /**
     * Vector species used for the dot product. {@code SPECIES_PREFERRED} picks the
     * widest float vector the JVM can map to native SIMD on this host (AVX-512 → 16,
     * AVX2 → 8, NEON → 4). Captured once as a static so the JIT can constant-fold it.
     */
    private static final jdk.incubator.vector.VectorSpecies< Float > SPECIES =
        jdk.incubator.vector.FloatVector.SPECIES_PREFERRED;

    /**
     * Dot product of {@code dim} consecutive floats in the flat storage starting at
     * {@code offset}, against {@code queryVec}. Uses {@link jdk.incubator.vector.FloatVector}
     * fused multiply-add (FMA) lanes so the inner loop maps to native SIMD; the JIT
     * collapses each iteration to a single FMA instruction on modern x86 / NEON. The
     * tail loop handles any leftover when {@code dim} is not a multiple of the
     * species length — for the 1024-dim embeddings we ship, the tail is zero
     * iterations on every common architecture.
     *
     * <p>The accumulator is a {@code FloatVector} rather than a {@code double},
     * which is the only behavioural difference from the previous scalar path:
     * precision drops from double to float. Cosine-similarity ranking against
     * other floats (and pgvector itself, which is float-native) does not care
     * about the lost sub-{@code 1e-7} bits; ordering is stable.</p>
     */
    static double dotAt( final float[] flat, final int offset, final float[] queryVec, final int dim ) {
        final int upperBound = SPECIES.loopBound( dim );
        jdk.incubator.vector.FloatVector accum = jdk.incubator.vector.FloatVector.zero( SPECIES );
        int j = 0;
        for( ; j < upperBound; j += SPECIES.length() ) {
            final jdk.incubator.vector.FloatVector a =
                jdk.incubator.vector.FloatVector.fromArray( SPECIES, flat, offset + j );
            final jdk.incubator.vector.FloatVector b =
                jdk.incubator.vector.FloatVector.fromArray( SPECIES, queryVec, j );
            accum = a.fma( b, accum );
        }
        float sum = accum.reduceLanes( jdk.incubator.vector.VectorOperators.ADD );
        // Tail (almost never runs for the 1024-dim embeddings we ship — kept so
        // dim values that aren't a multiple of SPECIES.length() are still correct).
        for( ; j < dim; j++ ) {
            sum += flat[ offset + j ] * queryVec[ j ];
        }
        return sum;
    }
}
