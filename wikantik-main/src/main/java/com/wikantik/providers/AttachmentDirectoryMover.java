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
package com.wikantik.providers;

import com.wikantik.api.exceptions.ProviderException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Moves a page's attachment directory when the page is renamed (D9). Split out of
 * {@link BasicAttachmentProvider}; the rules are documented on
 * {@link BasicAttachmentProvider#moveAttachmentsForPage(String, String)}.
 *
 * <p>The fast path is one {@code renameTo}.  When that fails, the directory is copied and then the source is deleted;
 * a copy that fails part-way is undone (the destination is deleted again) and surfaces as a {@link ProviderException}.
 * Once the copy is complete the destination is never deleted: a source delete that fails part-way leaves every file in
 * the source, the destination or both, and surfaces as a {@link ProviderException} saying the move is incomplete.
 * The caller holds no lock here.
 */
final class AttachmentDirectoryMover {

    // Same logger name as the provider: log lines moved here keep their source category.
    private static final Logger LOG = LogManager.getLogger( BasicAttachmentProvider.class );

    private AttachmentDirectoryMover() {
    }

    /**
     * Moves {@code srcDir} to {@code destDir}: a rename, else copy + delete with rollback on failure.
     * Does nothing when {@code srcDir} is absent; refuses (error logged, {@link ProviderException}) when {@code destDir}
     * already exists, so an existing attachment directory is never merged into or overwritten.
     */
    static void move( final File srcDir, final File destDir, final String oldParent, final String newParent ) throws ProviderException {
        LOG.debug( "Trying to move all attachments from {} to {}", srcDir, destDir );

        if( !srcDir.exists() ) {
            // Nothing to move — page had no attachments.
            return;
        }

        if( destDir.exists() ) {
            // LOG.error justified: a rename that would clobber an existing attachment directory must be visible to operators
            LOG.error( "Page rename failed because target directory {} exists", destDir );
            throw new ProviderException(
                    "Cannot move attachments: target directory already exists for " + newParent );
        }

        ProviderWriteGuard.check( "move attachments of " + oldParent );
        if( srcDir.renameTo( destDir ) ) {
            return;
        }

        // Single-syscall rename failed (often a cross-device move on bind-mounted
        // storage). Fall back to a recursive copy + delete.
        LOG.warn( "Single-syscall rename of attachment dir {} -> {} failed; falling back to copy+delete",
                srcDir, destDir );
        try {
            copyDirectoryRecursive( srcDir.toPath(), destDir.toPath() );
        } catch( final IOException e ) {
            // The source is still complete: roll back the partial copy so we don't leave the attachments
            // orphaned in two places at once.
            try {
                deleteDirectoryRecursive( destDir.toPath() );
            } catch( final IOException cleanupErr ) {
                LOG.warn( "Failed to roll back partial copy at {}: {}", destDir, cleanupErr.getMessage() );
            }
            throw new ProviderException(
                    "Failed to move attachments from '" + oldParent + "' to '" + newParent
                            + "': " + e.getMessage(), e );
        }
        // The copy is complete. From here the destination must never be deleted: files already removed from the
        // source exist only there.
        try {
            deleteDirectoryRecursive( srcDir.toPath() );
        } catch( final IOException e ) {
            LOG.warn( "Attachments of '{}' were copied to {} but the source {} could not be fully removed: {}",
                    oldParent, destDir, srcDir, e.getMessage() );
            throw new ProviderException(
                    "Attachments from '" + oldParent + "' were copied to '" + newParent
                            + "' but the old directory could not be fully removed (move incomplete, no file was lost): "
                            + e.getMessage(), e );
        }
    }

    /** D9: NIO-based recursive directory copy used by the rename fallback. */
    static void copyDirectoryRecursive( final Path src, final Path dst ) throws IOException {
        Files.walkFileTree( src, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory( final Path dir, final BasicFileAttributes attrs ) throws IOException {
                final Path target = dst.resolve( src.relativize( dir ) );
                if( !Files.exists( target ) ) {
                    Files.createDirectories( target );
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile( final Path file, final BasicFileAttributes attrs ) throws IOException {
                final Path target = dst.resolve( src.relativize( file ) );
                Files.copy( file, target, StandardCopyOption.REPLACE_EXISTING );
                return FileVisitResult.CONTINUE;
            }
        } );
    }

    /** D9: NIO-based recursive directory delete used after a successful copy fallback. */
    static void deleteDirectoryRecursive( final Path root ) throws IOException {
        if( !Files.exists( root ) ) {
            return;
        }
        Files.walkFileTree( root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile( final Path file, final BasicFileAttributes attrs ) throws IOException {
                Files.delete( file );
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory( final Path dir, final IOException exc ) throws IOException {
                if( exc != null ) {
                    throw exc;
                }
                Files.delete( dir );
                return FileVisitResult.CONTINUE;
            }
        } );
    }
}
