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
package com.wikantik.admin;

import com.wikantik.search.embedding.EmbeddingIndexService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The optional embedding hook of {@link ContentIndexRebuildService}: the indexer and model code (both volatile,
 * each read once per use) plus the snapshot of its status. Both must be set for the hook to be wired.
 */
final class EmbeddingHookState {

    private static final Logger LOG = LogManager.getLogger( ContentIndexRebuildService.class );

    private volatile EmbeddingIndexService service;
    private volatile String modelCode;

    /** Wires the hook; a null service or a null/blank model code clears it. */
    void set( final EmbeddingIndexService service, final String modelCode ) {
        if ( service == null || modelCode == null || modelCode.isBlank() ) {
            this.service = null;
            this.modelCode = null;
            return;
        }
        this.service = service;
        this.modelCode = modelCode;
    }

    EmbeddingIndexService service() { return service; }

    String modelCode() { return modelCode; }

    /**
     * Builds the embeddings section of the snapshot by querying
     * {@link EmbeddingIndexService#status(String)} when the hook is wired.
     * Snapshot reads are diagnostic — a transient failure degrades the
     * snapshot to empty rather than propagating up the servlet stack.
     */
    IndexStatusSnapshot.Embeddings snapshot() {
        final EmbeddingIndexService svc = service;
        final String model = modelCode;
        if ( svc == null || model == null ) {
            return IndexStatusSnapshot.Embeddings.empty();
        }
        try {
            final EmbeddingIndexService.Status s = svc.status( model );
            return new IndexStatusSnapshot.Embeddings(
                s.modelCode(), s.dim(), s.rowCount(), s.lastUpdated() );
        } catch( final RuntimeException e ) {
            LOG.warn( "Embedding status lookup failed for model={}: {}",
                model, e.getMessage(), e );
            return new IndexStatusSnapshot.Embeddings( model, 0, 0, null );
        }
    }
}
