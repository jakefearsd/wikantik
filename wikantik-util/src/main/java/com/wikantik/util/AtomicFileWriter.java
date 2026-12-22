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
package com.wikantik.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;

/**
 *  Crash-safe file replacement: the content goes to a sibling temp file, is fsynced, and is then
 *  moved over the target with {@code ATOMIC_MOVE}.  A reader (or a crash) therefore sees either the
 *  complete old content or the complete new content, never a truncated file.  Every failure of the
 *  write, the file fsync or the move is reported as an {@link IOException} and the temp file is deleted.
 *
 *  <p>What is and is not guaranteed:
 *  <ul>
 *    <li>The new content is on stable storage before the move, so a crash never exposes a partial file.</li>
 *    <li>When the filesystem refuses {@code ATOMIC_MOVE} the replace falls back to a plain
 *        {@code REPLACE_EXISTING} move (logged at WARN), which is <em>not</em> atomic: a concurrent reader
 *        or a crash can then observe a missing target.</li>
 *    <li>After the move the parent directory is fsynced so that the rename itself survives a power loss.
 *        That fsync is <em>best effort</em>: if the directory cannot be opened or forced (some
 *        filesystems and platforms do not allow it) the failure is logged at DEBUG and ignored, and
 *        {@link #write} still returns normally.  In that case a crash shortly after the call may leave
 *        the old content (never a mixture) in place of the new.</li>
 *    <li>No locking: concurrent writers to the same target each use their own temp file and the last
 *        move wins.</li>
 *  </ul>
 */
public final class AtomicFileWriter {

    private static final Logger LOG = LogManager.getLogger( AtomicFileWriter.class );

    /** Suffix of the in-flight temp file; deliberately not a wiki page or properties extension. */
    public static final String TMP_SUFFIX = ".tmp";

    private static final AtomicLong SEQ = new AtomicLong();

    /** Fixed per JVM: two processes sharing a pid (separate containers) still get different temp names. */
    private static final String RANDOM = randomHex();

    private static String randomHex() {
        final byte[] b = new byte[ 8 ];
        new java.security.SecureRandom().nextBytes( b );
        return java.util.HexFormat.of().formatHex( b );
    }

    /** Temp file name: {@code .<name>.<pid>.<random>.<seq>.tmp}. Package-private for the test. */
    static String tempName( final String fileName, final long pid, final long seq, final String random ) {
        return "." + fileName + "." + pid + "." + random + "." + seq + TMP_SUFFIX;
    }

    /** Produces the file content on the supplied stream. */
    @FunctionalInterface
    public interface ContentWriter {
        void writeTo( OutputStream out ) throws IOException;
    }

    private AtomicFileWriter() {}

    /**
     *  Atomically replaces {@code target} with {@code content}.
     *
     *  @param target file to create or replace
     *  @param content bytes to write
     *  @throws IOException if the write, file fsync or move fails; the previous target content is intact
     */
    public static void write( final Path target, final byte[] content ) throws IOException {
        write( target, out -> out.write( content ) );
    }

    /**
     *  Atomically replaces {@code target} with whatever {@code writer} produces.
     *
     *  @param target file to create or replace
     *  @param writer content producer; closing the stream it is given only flushes it
     *  @throws IOException if the write, fsync or move fails; the previous target content is intact
     */
    public static void write( final Path target, final ContentWriter writer ) throws IOException {
        final Path abs = target.toAbsolutePath();
        final Path tmp = abs.resolveSibling( tempName( abs.getFileName().toString(), ProcessHandle.current().pid(),
                                                      SEQ.incrementAndGet(), RANDOM ) );
        boolean moved = false;
        try {
            try( FileOutputStream fos = new FileOutputStream( tmp.toFile() );
                 OutputStream out = new BufferedOutputStream( fos ) ) {
                writer.writeTo( new FilterOutputStream( out ) {
                    @Override public void write( final byte[] b, final int off, final int len ) throws IOException {
                        this.out.write( b, off, len );
                    }
                    @Override public void close() throws IOException {
                        flush(); // a writer closing its wrapper must not close the file before the fsync
                    }
                } );
                out.flush();
                fos.getFD().sync();
            }
            try {
                Files.move( tmp, abs, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING );
            } catch( final AtomicMoveNotSupportedException e ) {
                LOG.warn( "Filesystem refused ATOMIC_MOVE for {}; falling back to a non-atomic replace: {}", abs, e.getMessage() );
                Files.move( tmp, abs, StandardCopyOption.REPLACE_EXISTING );
            }
            moved = true;
            syncDirectory( abs.getParent() );
        } finally {
            if( !moved ) {
                try {
                    Files.deleteIfExists( tmp );
                } catch( final IOException e ) {
                    LOG.warn( "Could not delete temp file {} after a failed write of {}: {}", tmp, abs, e.getMessage() );
                }
            }
        }
    }

    /**
     *  Makes the rename itself durable: without a directory fsync a crash can still lose the new entry.
     *  Best effort by design: a failure is only logged at DEBUG, because the move has already happened
     *  and cannot be undone, so reporting it would make a completed write look failed.
     */
    private static void syncDirectory( final Path dir ) {
        if( dir == null ) {
            return;
        }
        try( FileChannel channel = FileChannel.open( dir, StandardOpenOption.READ ) ) {
            channel.force( true );
        } catch( final IOException e ) {
            LOG.debug( "Directory fsync of {} is not supported here; the rename is still atomic: {}", dir, e.getMessage() );
        }
    }
}
