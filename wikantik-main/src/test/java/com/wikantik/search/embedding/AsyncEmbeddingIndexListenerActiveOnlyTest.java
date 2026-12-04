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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Audit row S1: a save's embedding reindex is dropped at submit while the container is not active. */
class AsyncEmbeddingIndexListenerActiveOnlyTest {

    private static final String MODEL = "m";

    @Test
    void doesNothingWhileNotActive() throws Exception {
        final EmbeddingIndexService indexer = mock( EmbeddingIndexService.class );
        final ExecutorService ex = Executors.newSingleThreadExecutor();
        try( final AsyncEmbeddingIndexListener listener = new AsyncEmbeddingIndexListener( indexer, MODEL, ex ) ) {
            listener.setMayRun( () -> false );
            listener.accept( List.of( UUID.randomUUID() ) );
            ex.shutdown();
            ex.awaitTermination( 5, TimeUnit.SECONDS );
            verify( indexer, never() ).indexChunks( any(), any() );
        }
    }

    @Test
    void runsWhenActive() throws Exception {
        final EmbeddingIndexService indexer = mock( EmbeddingIndexService.class );
        final ExecutorService ex = Executors.newSingleThreadExecutor();
        final AtomicBoolean active = new AtomicBoolean( false );
        try( final AsyncEmbeddingIndexListener listener = new AsyncEmbeddingIndexListener( indexer, MODEL, ex ) ) {
            listener.setMayRun( active::get );
            final List< UUID > ids = List.of( UUID.randomUUID() );
            listener.accept( ids );
            active.set( true );
            listener.accept( ids );
            ex.shutdown();
            ex.awaitTermination( 5, TimeUnit.SECONDS );
            verify( indexer, times( 1 ) ).indexChunks( ids, MODEL );
        }
    }
}
