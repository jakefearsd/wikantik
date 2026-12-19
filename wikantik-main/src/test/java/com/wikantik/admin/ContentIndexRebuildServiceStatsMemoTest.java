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

import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.knowledge.chunking.ContentChunkRepository;
import com.wikantik.knowledge.chunking.ContentChunker;
import com.wikantik.search.embedding.EmbeddingIndexService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The index-status database aggregates are memoised: computed once while nothing changes, again after a local chunk
 * write, a state transition or an explicit invalidation, and never memoised while a rebuild is running.
 */
class ContentIndexRebuildServiceStatsMemoTest {

    private ContentChunkRepository chunkRepo;
    private EmbeddingIndexService embeddings;
    private ContentIndexRebuildService service;

    @BeforeEach
    void setUp() throws Exception {
        final PageManager pages = mock( PageManager.class );
        chunkRepo = mock( ContentChunkRepository.class );
        embeddings = mock( EmbeddingIndexService.class );
        when( pages.getAllPages() ).thenReturn( List.of() );
        when( chunkRepo.stats() ).thenReturn( new ContentChunkRepository.AggregateStats( 3, 0, 30, 100, 10, 200 ) );
        when( embeddings.status( "m" ) ).thenReturn( new EmbeddingIndexService.Status( "m", 4, 30, null ) );
        service = new ContentIndexRebuildService( pages, mock( SystemPageRegistry.class ), mock( LuceneReindexQueue.class ),
            chunkRepo, mock( ContentChunker.class ), () -> true, 5L );
        service.setEmbeddingHook( embeddings, "m" );
    }

    @Test
    void aggregatesAreComputedOnceWhileNothingChanges() {
        for ( int i = 0; i < 5; i++ ) {
            assertEquals( 30, service.snapshot().chunks().totalChunks() );
            assertEquals( 30, service.snapshot().embeddings().rowCount() );
        }
        verify( chunkRepo, times( 1 ) ).stats();
        verify( embeddings, times( 1 ) ).status( "m" );
    }

    @Test
    void aLocalChunkWriteMakesTheNextSnapshotFresh() {
        service.snapshot();
        when( chunkRepo.stats() ).thenReturn( new ContentChunkRepository.AggregateStats( 4, 0, 44, 100, 10, 200 ) );
        when( chunkRepo.mutationEpoch() ).thenReturn( 1L );   // a save on this JVM bumped the repository's epoch

        assertEquals( 44, service.snapshot().chunks().totalChunks() );
        verify( chunkRepo, times( 2 ) ).stats();
        service.snapshot();
        verify( chunkRepo, times( 2 ) ).stats();
    }

    @Test
    void anExplicitInvalidationShowsFreshNumbersImmediately() {
        service.snapshot();
        when( chunkRepo.stats() ).thenReturn( new ContentChunkRepository.AggregateStats( 4, 0, 99, 100, 10, 200 ) );

        service.invalidateStats();

        assertEquals( 99, service.snapshot().chunks().totalChunks() );
    }

    @Test
    void triggeringARebuildInvalidatesAndARunningRebuildIsNeverMemoised() {
        service.snapshot();
        service.setState( ContentIndexRebuildService.State.RUNNING );
        service.snapshot();
        service.snapshot();
        // 1 (idle, memoised) + 2 (running: read through every time)
        verify( chunkRepo, times( 3 ) ).stats();

        service.setState( ContentIndexRebuildService.State.IDLE );   // the run's end drops the memo
        service.snapshot();
        service.snapshot();
        verify( chunkRepo, times( 4 ) ).stats();
    }
}
