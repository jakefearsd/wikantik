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

import com.wikantik.api.livevalues.LiveValues;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-run accumulator for {@link EmbeddingIndexService}: turns chunk rows into embedding texts, embeds
 * them in {@code batchSize}-sized batches via {@link ChunkEmbedder}, and holds the embedded vectors
 * until the caller commits them through {@link EmbeddingRowStore}. One instance per indexing run,
 * never shared across threads.
 *
 * <p>Invariant: no database connection is held while a batch is being embedded; poisoned chunks are
 * excluded from the staged lists, so ids and vectors stay index-aligned.</p>
 */
final class EmbeddingStager {

    private final ChunkEmbedder embedder;
    private final int batchSize;
    private final Function< String, EmbeddingTextBuilder.PageContext > contextResolver;
    private final Supplier< LiveValues > liveValues;

    private final List< UUID > batchIds;
    private final List< String > batchTexts;
    private final Map< String, EmbeddingTextBuilder.PageContext > ctxMemo = new HashMap<>();
    private final List< UUID > pendingIds;
    private final List< float[] > pendingVectors;

    EmbeddingStager( final ChunkEmbedder embedder, final int batchSize,
                     final Function< String, EmbeddingTextBuilder.PageContext > contextResolver,
                     final Supplier< LiveValues > liveValues, final int pendingCapacity ) {
        this.embedder = embedder;
        this.batchSize = batchSize;
        this.contextResolver = contextResolver;
        this.liveValues = liveValues;
        this.batchIds = new ArrayList<>( batchSize );
        this.batchTexts = new ArrayList<>( batchSize );
        this.pendingIds = new ArrayList<>( pendingCapacity );
        this.pendingVectors = new ArrayList<>( pendingCapacity );
    }

    /**
     * Adds one chunk to the open batch and, once the batch reaches {@code batchSize}, embeds and stages it
     * (clearing the batch).
     *
     * @return the number of rows staged by this call (0 unless the batch was just flushed)
     */
    int add( final EmbeddingRowStore.ChunkRow row ) {
        batchIds.add( row.id() );
        final EmbeddingTextBuilder.PageContext ctx = ctxMemo.computeIfAbsent( row.pageName(), contextResolver );
        batchTexts.add( EmbeddingTextBuilder.forDocument( ctx, row.headingPath(), row.text(), liveValues.get() ) );
        if ( batchIds.size() < batchSize ) {
            return 0;
        }
        final int staged = stage();
        batchIds.clear();
        batchTexts.clear();
        return staged;
    }

    /** True when a partial batch is waiting to be embedded. */
    boolean hasOpenBatch() {
        return !batchIds.isEmpty();
    }

    /** Embeds and stages the partial batch left open at the end of a run. */
    int flushOpenBatch() {
        return stage();
    }

    /** Rows embedded and staged but not yet committed. */
    int pendingSize() {
        return pendingIds.size();
    }

    /**
     * Commits the staged rows in one short-lived transaction on its own connection, then clears them.
     * This is the one transaction per commit batch that gives a backfill its periodic-commit durability.
     */
    void commit( final EmbeddingRowStore store, final String modelCode ) throws SQLException {
        store.upsert( modelCode, pendingIds, pendingVectors );
        pendingIds.clear();
        pendingVectors.clear();
    }

    /**
     * Embeds the open batch and stages the successfully-embedded rows (poisoned ones excluded).
     *
     * @return count of rows staged
     */
    private int stage() {
        final List< float[] > vectors = embedder.embedBatchSkippingPoisoned( batchIds, batchTexts );
        int staged = 0;
        for( int i = 0; i < batchIds.size(); i++ ) {
            final float[] v = vectors.get( i );
            if ( v == null ) continue;       // poisoned - upstream already logged the cause
            pendingIds.add( batchIds.get( i ) );
            pendingVectors.add( v );
            staged++;
        }
        return staged;
    }
}
