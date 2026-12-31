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

import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.ha.StaleWriteDetector;
import com.wikantik.util.AtomicFileWriter;
import com.wikantik.util.FileUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Properties;

/**
 * The {@code OLD/<page>/} directory of {@link VersioningFileProvider}: the archived {@code N.txt} files of
 * one page. It copies the live file in before an overwrite, restores the previous version after a delete,
 * removes a page's history and moves it on a rename. The sibling of {@link PageVersionProperties}, which
 * owns the {@code page.properties} half of the same directory.
 *
 * <p>Archive files are always named {@code N.txt}, whatever the extension of the live file. This class takes no
 * lock; the provider's read-write lock guards every call.
 */
final class PageVersionArchive {

    // Same logger name as the provider: log lines moved here keep their source category.
    private static final Logger LOG = LogManager.getLogger( VersioningFileProvider.class );

    private final PageVersionProperties versions;

    PageVersionArchive( final PageVersionProperties versions ) {
        this.versions = versions;
    }

    /**
     *  Atomically replaces {@code to} with the content of {@code from}, preserving its last-modified time
     *  (the version history relies on it).
     */
    static void copyAtomically( final File from, final File to ) throws IOException {
        AtomicFileWriter.write( to.toPath(), out -> {
            try( InputStream in = new BufferedInputStream( Files.newInputStream( from.toPath() ) ) ) {
                FileUtil.copyContents( in, out );
            }
        } );
        if( !to.setLastModified( from.lastModified() ) ) {
            LOG.warn( "Failed to preserve last-modified timestamp on {}", to.getAbsolutePath() );
        }
    }

    /**
     *  Copies the live page file to {@code OLD/<version>.txt} before it is overwritten.
     *
     *  <p>The archive file may already exist: a crash between the archive copy and the live write leaves exactly
     *  that file behind. Identical bytes mean the copy is already done and nothing is rewritten; different bytes
     *  mean another writer saved this version, which is refused rather than overwritten.
     */
    static void archiveLiveVersion( final Page page, final File oldFile, final File pageDir, final int versionNumber,
                                    final int latest, final Properties preflight ) throws IOException, ProviderException {
        // Advisory only: a latest version written under an older epoch after this container was promoted
        // is a frozen former active that wrote late. The save goes on either way.
        StaleWriteDetector.check( page.getName(), latest, preflight, oldFile.lastModified() );
        final File pageFile = new File( pageDir, versionNumber + AbstractFileProvider.FILE_EXT );
        if( !pageFile.exists() ) {
            ProviderWriteGuard.check( "archive version " + versionNumber + " of " + page.getName() );
            copyAtomically( oldFile, pageFile );
        } else if( !Arrays.equals( Files.readAllBytes( pageFile.toPath() ), Files.readAllBytes( oldFile.toPath() ) ) ) {
            throw new ProviderException( "version " + versionNumber + " of " + page.getName()
                    + " is already archived with different content; another writer saved this page" );
        }
    }

    /**
     *  Finds the file holding a non-latest version in the OLD/ directory, or {@code null} if the directory or the
     *  version file is missing.
     */
    File archivedVersionFile( final String page, final int version ) {
        // The file is not the most recent, so we'll need to find it from the deep trenches of the "OLD" directory structure.
        final File dir = versions.oldPageDir( page );
        if( !dir.exists() || !dir.isDirectory() ) {
            return null;
        }

        final File file = new File( dir, version + AbstractFileProvider.FILE_EXT );
        return file.exists() ? file : null;
    }

    /** Whether {@code OLD/<page>/<version>.txt} exists. */
    boolean hasArchivedVersion( final String page, final int version ) {
        return archivedVersionFile( page, version ) != null;
    }

    /**
     *  Removes the page's directory under "OLD", but not any extra subdirectories in it: only the files that
     *  look like wiki pages, the property file and then the (by now hopefully empty) directory.
     *
     *  <p>Not atomic: each removal that fails is logged at warn level and skipped, so a partly removed history can be
     *  left behind without the caller being told; only a refused write guard throws.</p>
     */
    void deleteHistory( final String page ) throws ProviderException {
        final File dir = versions.oldPageDir( page );
        if( dir.exists() && dir.isDirectory() ) {
            ProviderWriteGuard.check( "delete version history of " + page );
            final File[] files = dir.listFiles( new AbstractFileProvider.WikiFileFilter() );
            if( files == null ) {
                LOG.warn( "Could not list old version files for deleted page '{}' in {}", page, dir.getAbsolutePath() );
                return;
            }
            for( final File file : files ) {
                if( !file.delete() ) {
                    LOG.warn( "Failed to delete old version file: {}", file.getAbsolutePath() );
                }
            }

            final File propfile = new File( dir, VersioningFileProvider.PROPERTYFILE );
            if( propfile.exists() && !propfile.delete() ) {
                LOG.warn( "Failed to delete properties file: {}", propfile.getAbsolutePath() );
            }

            if( !dir.delete() ) {
                LOG.warn( "Failed to delete versions directory: {}", dir.getAbsolutePath() );
            }
        }
    }

    /**
     *  Deletes the latest version's property entries (author and HA epoch) ahead of promoting the previous
     *  version. {@code latest} is the page's latest version, or -1 when the page has none recorded (version 1's
     *  entries are then removed). Only {@code author} and the epoch go: the change note and markup syntax of the
     *  removed version stay in {@code page.properties}.
     */
    void removeLatestVersionProperties( final String page, final int latest ) throws ProviderException {
        ProviderWriteGuard.check( "delete version properties of " + page );
        try {
            // read() hands back the cached instance: change a copy, so a failed write leaves the cache as the file is.
            final Properties props = new Properties();
            props.putAll( versions.read( page ) );
            final int versionToRemove = ( latest > 0 ) ? latest : 1;
            forget( props, versionToRemove );
            // A purged version below it has no file left and cannot become the latest: without this, the restore
            // that follows looked for that file, failed, and left the page with no current text at all.
            final File dir = versions.oldPageDir( page );
            for( int v = versionToRemove - 1; v >= 1 && !new File( dir, v + AbstractFileProvider.FILE_EXT ).exists(); v-- ) {
                forget( props, v );
            }
            versions.write( page, props );
        } catch( final IOException e ) {
            LOG.error("Unable to modify page properties",e);
            throw new ProviderException("Could not modify page properties: " + e.getMessage(), e);
        }
    }

    private static void forget( final Properties props, final int version ) {
        props.remove( version + ".author" );
        props.remove( version + "." + StaleWriteDetector.EPOCH_KEY );
    }

    /** Copies the archived previous version (now the latest) back over the live file {@code pageFile}. */
    void restorePreviousVersion( final String page, final File pageFile ) throws ProviderException {
        final int latest = versions.latestVersion( page );
        if( latest < 1 ) {
            return; // the deleted version was the only one: there is nothing to restore
        }

        final File pageDir = versions.oldPageDir( page );
        final File previousFile = new File( pageDir, latest + AbstractFileProvider.FILE_EXT );
        ProviderWriteGuard.check( "restore previous version of " + page );
        try {
            copyAtomically( previousFile, pageFile );
        } catch( final IOException e ) {
            LOG.fatal("Something wrong with the page directory - you may have just lost data!",e);
            throw new ProviderException( "Could not restore version " + latest + " of " + page
                    + " over the live page file: " + e.getMessage(), e );
        }
    }

    /**
     *  Deletes the archived file of one non-latest version; a missing file is a {@link NoSuchVersionException}.
     *  A file that exists but cannot be deleted is only logged, and the call returns normally.
     */
    void deleteArchivedVersion( final String page, final int version ) throws ProviderException {
        final File dir = versions.oldPageDir( page );
        final File pageFile = new File( dir, version + AbstractFileProvider.FILE_EXT );
        if( pageFile.exists() ) {
            ProviderWriteGuard.check( "delete version " + version + " of " + page );
            if( !pageFile.delete() ) {
                LOG.error("Unable to delete page. {}", pageFile.getPath() );
            }
        } else {
            throw new NoSuchVersionException("Page "+page+", version="+version);
        }
    }

    /**
     *  Renames the history directory along with a page rename; a source without a versions directory has
     *  nothing to move and logs nothing.
     *
     *  @return whether the history is where the renamed page will look for it: false only when a rename was needed
     *          and failed
     */
    boolean moveHistory( final String from, final String to ) {
        final File fromOldDir = versions.oldPageDir( from );
        if( fromOldDir.isDirectory() ) {
            final File toOldDir = versions.oldPageDir( to );
            if( !fromOldDir.renameTo( toOldDir ) ) {
                LOG.warn( "Failed to rename versions directory {} to {}", fromOldDir, toOldDir );
                return false;
            }
        }
        return true;
    }
}
