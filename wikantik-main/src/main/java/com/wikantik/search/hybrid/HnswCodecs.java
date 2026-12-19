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

import org.apache.lucene.codecs.Codec;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene104.Lucene104Codec;
import org.apache.lucene.codecs.lucene104.Lucene104HnswScalarQuantizedVectorsFormat;
import org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat;
import org.apache.lucene.util.quantization.QuantizedByteVectorValues;

/** The Lucene codec {@link LuceneHnswChunkVectorIndex} builds with: our {@link HnswParams} on the vector field. */
final class HnswCodecs {

    private HnswCodecs() {
    }

    /** Writer config for the disposable HNSW index: our codec, a bulk-load buffer, no commit on close. */
    static org.apache.lucene.index.IndexWriterConfig writerConfig( final HnswParams params, final double ramBufferMb ) {
        return new org.apache.lucene.index.IndexWriterConfig().setCodec( hnswCodec( params ) )
            .setRAMBufferSizeMB( ramBufferMb ).setCommitOnClose( false );
    }

    /** Codec that forces our HNSW build params on the vector field. */
    static Codec hnswCodec( final HnswParams params ) {
        // Resolved once, outside the anonymous subclass: KnnVectorsFormat instances are
        // stateless factories, so building one per field lookup would be pure waste.
        final KnnVectorsFormat format = vectorsFormat( params );
        return new Lucene104Codec() {
            @Override
            public KnnVectorsFormat getKnnVectorsFormatForField( final String field ) {
                return format;
            }
        };
    }

    /**
     * float32 by default; scalar-quantized when {@link HnswParams.Quantization} asks for it.
     *
     * <p>Quantization targets the dominant cost measured in the 2026-09-25 profiling campaign:
     * {@code topKChunks} was 36.77% of all CPU and 58.25% of its leaf samples sat in
     * {@code ByteBuffersDataInput.readFloats} versus 13.70% in the cosine math — the vector
     * READ, not the arithmetic. A 1024-dim float32 vector costs a 4 KB read for every
     * candidate the graph visits; 7-bit encoding makes that ~1 KB.</p>
     *
     * <p>The field stays a {@code KnnFloatVectorField} either way — only the codec changes —
     * and the index is rebuilt from {@code content_chunk_embeddings} on boot, so switching
     * needs no migration.</p>
     */
    static KnnVectorsFormat vectorsFormat( final HnswParams params ) {
        final QuantizedByteVectorValues.ScalarEncoding encoding = switch ( params.quantization() ) {
            case NONE -> null;
            case SEVEN_BIT -> QuantizedByteVectorValues.ScalarEncoding.SEVEN_BIT;
            case UNSIGNED_BYTE -> QuantizedByteVectorValues.ScalarEncoding.UNSIGNED_BYTE;
            case PACKED_NIBBLE -> QuantizedByteVectorValues.ScalarEncoding.PACKED_NIBBLE;
        };
        return encoding == null
            ? new Lucene99HnswVectorsFormat( params.m(), params.efConstruction() )
            : new Lucene104HnswScalarQuantizedVectorsFormat(
                encoding, params.m(), params.efConstruction() );
    }
}
