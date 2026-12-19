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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Perf O1 step 2: the HNSW index is memory-mapped under the instance work directory, off the heap. */
class LuceneHnswMappedDirectoryTest {

    private static final HnswParams PARAMS = new HnswParams( 16, 64, 100 );

    @Test
    void indexLivesUnderTheWorkDirAndServesQueries( @TempDir final Path work ) throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, PARAMS, 50, work );
        final UUID a = UUID.randomUUID();
        idx.addOrReplace( a, "PageA", new float[]{ 1f, 0f, 0f } );
        idx.addOrReplace( UUID.randomUUID(), "PageB", new float[]{ 0f, 1f, 0f } );
        assertTrue( idx.commitAndRefresh() );

        final Path dir = idx.indexDirectory();
        assertNotNull( dir, "mapped directory expected" );
        assertTrue( dir.startsWith( work ), "index must live under the work dir: " + dir );
        try ( var files = Files.list( dir ) ) {
            assertTrue( files.findAny().isPresent(), "segment files must be on disk" );
        }
        assertEquals( a, idx.topKChunks( new float[]{ 1f, 0f, 0f }, 1 ).get( 0 ).chunkId() );
        idx.close();
    }

    @Test
    void closeRemovesFilesIsIdempotentAndSearchesReturnEmpty( @TempDir final Path work ) {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, PARAMS, 50, work );
        idx.addOrReplace( UUID.randomUUID(), "P", new float[]{ 1f, 0f, 0f } );
        idx.commitAndRefresh();
        final Path dir = idx.indexDirectory();
        idx.close();
        idx.close();
        assertFalse( Files.exists( dir ), "close must remove the mapped files" );
        assertEquals( List.of(), idx.topKChunks( new float[]{ 1f, 0f, 0f }, 1 ) );
    }

    @Test
    void startCleansStaleDirectoriesButNotLiveOnes( @TempDir final Path work ) throws Exception {
        final Path root = work.resolve( "dense-hnsw" );
        final Path stale = Files.createDirectories( root.resolve( "idx-stale" ) );
        Files.writeString( stale.resolve( "_0.cfs" ), "junk" );
        final LuceneHnswChunkVectorIndex first = LuceneHnswChunkVectorIndex.forTesting( 3, PARAMS, 50, work );
        assertFalse( Files.exists( stale ), "stale directory must be removed at start" );
        final LuceneHnswChunkVectorIndex second = LuceneHnswChunkVectorIndex.forTesting( 3, PARAMS, 50, work );
        assertTrue( Files.exists( first.indexDirectory() ), "a live instance's directory must survive a second start" );
        first.addOrReplace( UUID.randomUUID(), "P", new float[]{ 1f, 0f, 0f } );
        assertTrue( first.commitAndRefresh() );
        first.close();
        second.close();
    }

    @Test
    void unusableWorkDirFallsBackToTheHeap( @TempDir final Path work ) throws Exception {
        final Path blocker = Files.writeString( work.resolve( "not-a-dir" ), "x" );   // a file where a dir is needed
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, PARAMS, 50, blocker );
        assertNull( idx.indexDirectory(), "fallback is the heap directory" );
        final UUID a = UUID.randomUUID();
        idx.addOrReplace( a, "P", new float[]{ 1f, 0f, 0f } );
        idx.commitAndRefresh();
        assertEquals( a, idx.topKChunks( new float[]{ 1f, 0f, 0f }, 1 ).get( 0 ).chunkId() );
        idx.close();
    }

    @Test
    void searchesRunningWhileClosingFinishWithoutError( @TempDir final Path work ) throws Exception {
        final LuceneHnswChunkVectorIndex idx = LuceneHnswChunkVectorIndex.forTesting( 3, PARAMS, 50, work );
        for ( int i = 0; i < 200; i++ ) {
            idx.addOrReplace( UUID.randomUUID(), "P", new float[]{ i + 1f, 1f, 0.5f } );
        }
        idx.commitAndRefresh();
        final var failure = new java.util.concurrent.atomic.AtomicReference< Throwable >();
        final Thread searcher = new Thread( () -> {
            try {
                for ( int i = 0; i < 2000; i++ ) idx.topKChunks( new float[]{ 1f, 1f, 0f }, 5 );
            } catch ( final Throwable t ) {
                failure.set( t );
            }
        } );
        searcher.start();
        Thread.sleep( 20 );
        idx.close();
        searcher.join( 30_000 );
        assertNull( failure.get(), "a search racing close must not throw" );
    }
}
