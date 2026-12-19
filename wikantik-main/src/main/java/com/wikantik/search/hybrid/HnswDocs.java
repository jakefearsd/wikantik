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
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.util.BytesRef;

import java.util.UUID;

/** The Lucene document {@link LuceneHnswChunkVectorIndex} stores per chunk. */
final class HnswDocs {

    private HnswDocs() {
    }

    static Document newDocument( final UUID chunkId, final String pageName, final float[] vec ) {
        final String safePage = pageName == null ? "" : pageName;
        final Document doc = new Document();
        doc.add( new KnnFloatVectorField( LuceneHnswChunkVectorIndex.FIELD_VEC, vec, VectorSimilarityFunction.COSINE ) );
        // Indexed (NOT stored) so updateDocument/deleteDocuments by the chunk_id
        // term still works for upsert/delete.
        doc.add( new StringField( LuceneHnswChunkVectorIndex.FIELD_CHUNK_ID, chunkId.toString(), Field.Store.NO ) );
        // DocValues for cheap per-hit retrieval — columnar, no stored-field LZ4 block decompression on the query
        // path. The id goes in as two longs (see FIELD_CHUNK_ID_HI); page_name stays sorted, where the low
        // cardinality makes a shared term dictionary the right structure.
        doc.add( new NumericDocValuesField( LuceneHnswChunkVectorIndex.FIELD_CHUNK_ID_HI, chunkId.getMostSignificantBits() ) );
        doc.add( new NumericDocValuesField( LuceneHnswChunkVectorIndex.FIELD_CHUNK_ID_LO, chunkId.getLeastSignificantBits() ) );
        doc.add( new SortedDocValuesField( LuceneHnswChunkVectorIndex.FIELD_PAGE, new BytesRef( safePage ) ) );
        return doc;
    }
}
