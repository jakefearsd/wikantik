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
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.Lock;
import org.apache.lucene.store.MMapDirectory;
import org.apache.lucene.store.NIOFSDirectory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * The on-disk home of a memory-mapped {@link LuceneHnswChunkVectorIndex}: a fresh {@code idx-*} directory under
 * {@code <workDir>/dense-hnsw/}. Directories left by a previous run are swept when a new one is claimed; a
 * directory this JVM owns, or whose Lucene write lock is held by another process, is never swept.
 */
final class HnswIndexDirectory {

    private static final Logger LOG = LogManager.getLogger( LuceneHnswChunkVectorIndex.class );
    private static final String DIR_ROOT_NAME = "dense-hnsw";
    private static final String DIR_PREFIX = "idx-";
    /** Index directories this JVM currently owns; the stale-directory sweep must never touch them. */
    private static final Set< Path > LIVE_DIRS = ConcurrentHashMap.newKeySet();

    /** A claimed directory and the memory-mapped Lucene directory opened over it. */
    record Mapped( Path path, Directory directory ) { }

    private HnswIndexDirectory() {
    }

    /**
     * As {@link #open} but fail-soft: a {@code null} {@code workDir}, or any failure to create the directory
     * (logged {@code WARN}), yields a heap {@link ByteBuffersDirectory} with a {@code null} path.
     */
    static Mapped openOrHeap( final Path workDir ) {
        if ( workDir != null ) {
            try {
                return open( workDir );
            } catch ( final IOException | RuntimeException e ) {
                LOG.warn( "Lucene HNSW: cannot create a memory-mapped index under {} ({}); falling back to the heap",
                    workDir, e.getMessage(), e );
            }
        }
        return new Mapped( null, new ByteBuffersDirectory() );
    }

    /**
     * Claims a fresh directory under {@code workDir} and maps it.
     *
     * @throws IOException if the directory cannot be created or mapped (nothing is left claimed)
     */
    static Mapped open( final Path workDir ) throws IOException {
        final Path dir = claim( workDir.resolve( DIR_ROOT_NAME ) );
        try {
            return new Mapped( dir, new NoSyncDirectory( new MMapDirectory( dir ) ) );
        } catch ( final IOException | RuntimeException e ) {
            release( dir );
            throw e;
        }
    }

    /**
     * Closes every resource, each in its own try so one failure cannot skip the rest, then releases the
     * claimed directory ({@code dir} may be null for a heap index).
     */
    static void closeAndRelease( final Path dir, final AutoCloseable... resources ) {
        for ( final AutoCloseable r : resources ) {
            try {
                r.close();
            } catch ( final Exception e ) {
                LOG.warn( "Lucene HNSW close failed: {}", e.getMessage(), e );
            }
        }
        if ( dir != null ) release( dir );
    }

    /** Gives a claimed directory back: forgets it and deletes its files. */
    static void release( final Path dir ) {
        LIVE_DIRS.remove( dir );
        deleteTree( dir );
    }

    /** Sweeps stale index directories under {@code root}, then creates and registers a fresh one. */
    private static synchronized Path claim( final Path root ) throws IOException {
        Files.createDirectories( root );
        try ( Stream< Path > children = Files.list( root ) ) {
            for ( final Path child : children.toList() ) {
                if ( child.getFileName().toString().startsWith( DIR_PREFIX ) && isStale( child ) ) {
                    deleteTree( child );
                }
            }
        }
        final Path dir = Files.createTempDirectory( root, DIR_PREFIX );
        LIVE_DIRS.add( dir );
        return dir;
    }

    /** Stale: not owned by this JVM and its Lucene write lock is free (no other process is using it). */
    private static boolean isStale( final Path dir ) {
        if ( LIVE_DIRS.contains( dir ) || !Files.isDirectory( dir ) ) return false;
        try ( NIOFSDirectory d = new NIOFSDirectory( dir );
              Lock ignored = d.obtainLock( IndexWriter.WRITE_LOCK_NAME ) ) {
            return true;
        } catch ( final IOException e ) {
            LOG.info( "Lucene HNSW: leaving index directory {} alone (in use): {}", dir, e.getMessage() );
            return false;
        }
    }

    private static void deleteTree( final Path dir ) {
        try ( Stream< Path > walk = Files.walk( dir ) ) {
            for ( final Path p : walk.sorted( Comparator.reverseOrder() ).toList() ) {
                Files.deleteIfExists( p );
            }
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene HNSW: could not delete index directory {}: {}", dir, e.getMessage(), e );
        }
    }
}
