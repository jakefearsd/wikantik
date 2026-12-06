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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.InternalWikiException;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.ha.HaRole;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.StaleWriteDetector;
import com.wikantik.util.AtomicFileWriter;
import com.wikantik.util.FileUtil;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Properties;

/**
 *  Versioning, file-system-backed {@link com.wikantik.api.providers.PageProvider}.
 *
 *  <p>This subclass of {@link AbstractFileProvider} adds full version history.  The current
 *  version of each page lives as a single file in the page directory (handled by the
 *  superclass), while previous versions are archived under an {@code OLD/} subdirectory
 *  with the following layout:</p>
 *  <PRE>
 *    Main.txt
 *    Foobar.txt
 *    OLD/
 *       Main/
 *          1.txt
 *          2.txt
 *          page.properties
 *       Foobar/
 *          page.properties
 *  </PRE>
 *
 *  <p>In this example, "Main" has three versions (1.txt, 2.txt, and the current Main.txt),
 *  while "Foobar" has just one version.</p>
 *
 *  <p>The {@code page.properties} file stores per-version metadata (author, changenote,
 *  markup syntax) keyed by version number (e.g. {@code 2.author=admin}).
 *  <b>DO NOT MODIFY IT BY HAND.</b></p>
 *
 *  <h3>Hook methods overridden from {@code AbstractFileProvider}</h3>
 *  <ul>
 *    <li>{@link #initialize(Engine, Properties)} -- calls {@code super} then creates the
 *        {@code OLD/} directory and initialises the property cache.</li>
 *    <li>{@link #putPageText(Page, String)} -- archives the current file into {@code OLD/},
 *        calls {@code super} to write the new content, then writes versioned metadata.</li>
 *    <li>{@link #getPageText(String, int)} -- for the latest version, delegates to
 *        {@code super}; for older versions, reads from the {@code OLD/} directory.</li>
 *    <li>{@link #getPageInfo(String, int)} -- for the latest version, calls {@code super}
 *        then enriches with versioned metadata; for older versions, reads directly from
 *        {@code OLD/}.</li>
 *    <li>{@link #getVersionHistory(String)} -- returns all versions in descending order.</li>
 *    <li>{@link #deleteVersion(String, int)} -- removes a specific version, promoting the
 *        previous version when the latest is deleted.</li>
 *    <li>{@link #deletePage(String)} -- calls {@code super} then removes the entire version
 *        directory under {@code OLD/}.</li>
 *    <li>{@link #pageExists(String, int)} -- checks the {@code OLD/} directory for
 *        historical versions.</li>
 *    <li>{@link #getAllPages()} -- calls {@code super} then re-fetches each page to include
 *        version numbers.</li>
 *    <li>{@link #movePage(String, String)} -- renames both the current file and the version
 *        directory.</li>
 *  </ul>
 *
 *  @see AbstractFileProvider
 *  @see FileSystemProvider
 */
public class VersioningFileProvider extends AbstractFileProvider {

    private static final Logger LOG = LogManager.getLogger( VersioningFileProvider.class );

    /** Name of the directory where the old versions are stored. */
    public static final String PAGEDIR = "OLD";

    /** Name of the property file which stores the metadata. */
    public static final String PROPERTYFILE = "page.properties";

    /** Property name for configuring the property cache size. Set to 0 for single-entry, -1 for no caching. */
    public static final String PROP_CACHE_SIZE = "wikantik.versioningFileProvider.cacheSize";

    /** Default property cache size. */
    public static final int DEFAULT_CACHE_SIZE = 100;

    /** Version-property files and their cache; created in {@link #initialize}. */
    private PageVersionProperties versions;

    /**
     * Read-write lock guarding the page-text / page-metadata read &amp; write paths.
     * Replaces the previous method-level {@code synchronized} so concurrent
     * readers proceed without serialising through one mutex. Writers
     * ({@link #putPageText}, {@link #deletePage}, {@link #deleteVersion},
     * {@link #movePage}) acquire the exclusive write lock; readers acquire the
     * shared read lock. Non-fair — wiki workloads are dominated by reads, and
     * non-fair gives better throughput under that mix.
     */
    private final java.util.concurrent.locks.ReentrantReadWriteLock rwLock =
        new java.util.concurrent.locks.ReentrantReadWriteLock( /*fair*/ false );

    /**
     *  {@inheritDoc}
     */
    @Override
    public void initialize( final Engine engine, final Properties properties ) throws NoRequiredPropertyException, IOException {
        super.initialize( engine, properties );
        // some additional sanity checks :
        final File oldpages = new File( getPageDirectory(), PAGEDIR );
        if( !oldpages.exists() ) {
            if( !oldpages.mkdirs() ) {
                throw new IOException( "Failed to create page version directory " + oldpages.getAbsolutePath() );
            }
        } else {
            if( !oldpages.isDirectory() ) {
                throw new IOException( "Page version directory is not a directory: " + oldpages.getAbsolutePath() );
            }
            if( !oldpages.canWrite() ) {
                throw new IOException( "Page version directory is not writable: " + oldpages.getAbsolutePath() );
            }
        }
        LOG.info( "Using directory {} for storing old versions of pages", oldpages.getAbsolutePath() );

        // Initialize property cache strategy based on configuration
        final int cacheSize = Integer.parseInt( properties.getProperty( PROP_CACHE_SIZE, String.valueOf( DEFAULT_CACHE_SIZE ) ) );
        versions = new PageVersionProperties( getPageDirectory(), this::mangleName, PageVersionProperties.createCache( cacheSize ) );
    }

    /**
     *  {@inheritDoc}  Reads the latest version's {@code ha.epoch} and hands it to {@link StaleWriteDetector}.
     */
    @Override
    void checkStaleWrite( final String pageName ) {
        final HaRuntime ha = HaRuntime.current();
        if( !ha.leaseMode() || ha.role() != HaRole.ACTIVE ) {
            return; // single mode and standby pay nothing: no stat, no properties load
        }
        try {
            final File file = findPage( pageName );
            if( file != null && file.exists() ) {
                final Properties props = versions.read( pageName );
                final int latest = PageVersionProperties.latestVersionIn( props );
                if( latest > 0 ) {
                    StaleWriteDetector.check( pageName, latest, props, file.lastModified() );
                }
            }
        } catch( final IOException | RuntimeException e ) {
            LOG.warn( "Could not check {} for a stale write: {}", pageName, e.getMessage(), e );
        }
    }

    /**
     *  Atomically replaces {@code to} with the content of {@code from}, preserving its last-modified time
     *  (the version history relies on it).
     */
    private static void copyAtomically( final File from, final File to ) throws IOException {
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
     *  Figures out the real version number of the page and also checks for its existence.
     *
     *  @throws NoSuchVersionException if there is no such version.
     */
    private int realVersion( final String page, final int requestedVersion ) throws NoSuchVersionException {
        //  Quickly check for the most common case.
        if( requestedVersion == WikiProvider.LATEST_VERSION ) {
            return -1;
        }

        final int latest = versions.latestVersion(page);

        if( requestedVersion == latest || (requestedVersion == 1 && latest == -1 ) ) {
            return -1;
        } else if( requestedVersion <= 0 || requestedVersion > latest ) {
            throw new NoSuchVersionException( "Requested version " + requestedVersion + ", but latest is " + latest );
        }

        return requestedVersion;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public String getPageText( final String page, int version ) throws ProviderException {
        final java.util.concurrent.locks.Lock readLock = rwLock.readLock();
        readLock.lock();
        try {
            final File dir = versions.oldPageDir( page );

            version = realVersion( page, version );
            if( version == -1 ) {
                // We can let the FileSystemProvider take care of these requests.
                return super.getPageText( page, PageProvider.LATEST_VERSION );
            }

            final File pageFile = new File( dir, ""+version+FILE_EXT );
            if( !pageFile.exists() ) {
                throw new NoSuchVersionException("Version "+version+"does not exist.");
            }

            return readFile( pageFile );
        } finally {
            readLock.unlock();
        }
    }


    // Returns null when the file does not exist.
    private String readFile( final File pagedata ) throws ProviderException {
        String result = null;
        if( pagedata.exists() ) {
            if( pagedata.canRead() ) {
                try( InputStream in = new BufferedInputStream( Files.newInputStream( pagedata.toPath() ) ) ) {
                    result = FileUtil.readContents( in, encoding );
                } catch( final IOException e ) {
                    LOG.error("Failed to read", e);
                    throw new ProviderException("I/O error: "+e.getMessage(), e);
                }
            } else {
                LOG.warn("Failed to read page from '{}', possibly a permissions problem", pagedata.getAbsolutePath());
                throw new ProviderException("I cannot read the requested page.");
            }
        } else {
            // A missing file is the normal case for a page that has not been saved yet.
            LOG.info("New page");
        }

        return result;
    }

    // Not transactional: the previous text is copied into OLD/ first, then the new text is written, then the
    // version properties are updated, so a failure part-way leaves the earlier steps in place. Writes are
    // serialised by the write lock.

    /*
      This is how the page directory should look like:

         version    pagedir       olddir
          none       empty         empty
           1         Main.txt (1)  empty
           2         Main.txt (2)  1.txt
           3         Main.txt (3)  1.txt, 2.txt
    */
    /**
     *  {@inheritDoc}
     */
    @Override
    public void putPageText( final Page page, final String text ) throws ProviderException {
        final java.util.concurrent.locks.Lock writeLock = rwLock.writeLock();
        writeLock.lock();
        try {
            savePage( page, text );
        } finally {
            writeLock.unlock();
        }
    }

    /**
     *  The save sequence behind {@link #putPageText}; the caller holds the write lock. The steps are ordered so
     *  that a failure part-way leaves a recoverable state: validate, archive the live file into OLD/, write the
     *  new live text, and only then record the version's properties.
     */
    private void savePage( final Page page, final String text ) throws ProviderException {
        // This is a bit complicated.  We'll first need to copy the old file to be the newest file.
        final int  latest  = versions.latestVersion( page.getName() );
        final File pageDir = versions.oldPageDir( page.getName() );
        if( !pageDir.exists() && !pageDir.mkdirs() ) {
            LOG.warn( "Failed to create old version directory: {}", pageDir.getAbsolutePath() );
        }

        try {
            // Refuse a page whose custom properties are invalid BEFORE touching the disk. Validating them
            // after the text is written left the new text in place with no version recorded for it, and the
            // next save then archived it over the genuine previous version.
            final Properties preflight = new Properties();
            preflight.putAll( versions.read( page.getName() ) );
            getCustomProperties( page, preflight );

            // Copy old data to safety, if one exists.
            final File oldFile = findPage( page.getName() );

            // Figure out which version should the old page be? Numbers should always start at 1.
            // "most recent" = -1 ==> 1
            // "first"       = 1  ==> 2
            int versionNumber = (latest > 0) ? latest : 1;
            final boolean firstUpdate = (versionNumber == 1);

            if( oldFile != null && oldFile.exists() ) {
                archiveLiveVersion( page, oldFile, pageDir, versionNumber, latest, preflight );
                // Kludge to make the property code to work properly.
                versionNumber++;
            }

            //  Let superclass handler writing data to a new version.
            super.putPageText( page, text );

            //  Finally, write page version data.
            recordVersionProperties( page, versionNumber, firstUpdate );
        } catch( final IOException e ) {
            LOG.error( "Saving failed", e );
            throw new ProviderException("Could not save page text: "+e.getMessage(), e);
        }
    }

    /**
     *  Copies the live page file to {@code OLD/<version>.txt} before it is overwritten.
     *
     *  <p>The archive file may already exist: a crash between the archive copy and the live write leaves exactly
     *  that file behind. Identical bytes mean the copy is already done and nothing is rewritten; different bytes
     *  mean another writer saved this version, which is refused rather than overwritten.
     */
    private static void archiveLiveVersion( final Page page, final File oldFile, final File pageDir, final int versionNumber,
                                     final int latest, final Properties preflight ) throws IOException, ProviderException {
        // Advisory only: a latest version written under an older epoch after this container was promoted
        // is a frozen former active that wrote late. The save goes on either way.
        StaleWriteDetector.check( page.getName(), latest, preflight, oldFile.lastModified() );
        final File pageFile = new File( pageDir, versionNumber + FILE_EXT );
        if( !pageFile.exists() ) {
            ProviderWriteGuard.check( "archive version " + versionNumber + " of " + page.getName() );
            copyAtomically( oldFile, pageFile );
        } else if( !Arrays.equals( Files.readAllBytes( pageFile.toPath() ), Files.readAllBytes( oldFile.toPath() ) ) ) {
            throw new ProviderException( "version " + versionNumber + " of " + page.getName()
                    + " is already archived with different content; another writer saved this page" );
        }
    }

    /**
     *  Writes the property entries ({@code N.author}, {@code N.changenote}, {@code N.markup.syntax}, custom
     *  properties and, under HA lease mode, the epoch) for the version just saved.
     *
     *  <p>For the very first update of a page that predates versioning (no {@code page.properties} yet) the
     *  original author is carried over from the heritage {@code FileSystemProvider} properties as version 1.
     */
    private void recordVersionProperties( final Page page, final int versionNumber, final boolean firstUpdate )
            throws IOException, ProviderException {
        final Properties props = versions.read( page.getName() );

        String authorFirst = null;
        // if the following file exists, we are NOT migrating from FileSystemProvider
        final File pagePropFile = new File( versions.oldPageDir( page.getName() ), "page" + FileSystemProvider.PROP_EXT );
        if( firstUpdate && ! pagePropFile.exists() ) {
            // we might not yet have a versioned author because the old page was last maintained by FileSystemProvider
            final Properties props2 = versions.readHeritage( page.getName() );

            // remember the simulated original author (or something) in the new properties
            authorFirst = props2.getProperty( "1.author", "unknown" );
            props.setProperty( "1.author", authorFirst );
        }

        VersionMetadata.record( page, props, versionNumber, authorFirst );

        // Get additional custom properties from page and add to props
        getCustomProperties( page, props );
        final HaRuntime ha = HaRuntime.current();
        if( ha.leaseMode() ) {
            props.setProperty( versionNumber + "." + StaleWriteDetector.EPOCH_KEY, Long.toString( ha.machine().epoch() ) );
        }
        // The version.ha.epoch property is written by this same guarded call, never separately.
        ProviderWriteGuard.check( "write version properties of " + page.getName() );
        versions.write( page.getName(), props );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Page getPageInfo( final String page, final int version ) throws ProviderException {
        final int latest = versions.latestVersion( page );
        final boolean isLatest = version == PageProvider.LATEST_VERSION || version == latest || (version == 1 && latest == -1);
        final int realVersion;
        final Page p;

        if( isLatest ) {
            // Yes, we need to talk to the top level directory to get this version.
            realVersion = (latest >= 0) ? latest : 1;
            p = super.getPageInfo( page, PageProvider.LATEST_VERSION );
            if( p != null ) {
                p.setVersion( realVersion );
            }
        } else {
            realVersion = version;
            final File archived = archivedVersionFile( page, version );
            if( archived != null ) {
                p = Wiki.contents().page( engine, page );
                p.setLastModified( new Date( archived.lastModified() ) );
                p.setVersion( version );
            } else {
                p = null;
            }
        }

        //  Get author and other metadata information (Modification date has already been set.)
        if( p != null ) {
            try {
                applyVersionMetadata( p, page, realVersion );
            } catch( final IOException e ) {
                LOG.error( "Cannot get author for page {}: ", page, e );
            }
        }

        return p;
    }

    /**
     *  Finds the file holding a non-latest version in the OLD/ directory, or {@code null} if the directory or the
     *  version file is missing.
     */
    private File archivedVersionFile( final String page, final int version ) {
        // The file is not the most recent, so we'll need to find it from the deep trenches of the "OLD" directory structure.
        final File dir = versions.oldPageDir( page );
        if( !dir.exists() || !dir.isDirectory() ) {
            return null;
        }

        final File file = new File( dir, version + FILE_EXT );
        return file.exists() ? file : null;
    }

    /**
     *  Copies author, change note, markup syntax and custom properties for {@code realVersion} onto {@code p}.
     *  The author falls back to the heritage properties for pages last written by FileSystemProvider; the markup
     *  syntax falls back to the live file's extension when the version recorded none.
     */
    private void applyVersionMetadata( final Page p, final String page, final int realVersion ) throws IOException {
        final Properties props = versions.read( page );
        // we might not have a versioned author because the old page was last maintained by FileSystemProvider
        final String heritageAuthor = props.getProperty( realVersion + ".author" ) == null
                ? versions.readHeritage( page ).getProperty( Page.AUTHOR )
                : null;
        // Infer the markup syntax from the file extension of the current version when none was recorded
        VersionMetadata.apply( p, props, realVersion, heritageAuthor,
                               () -> MARKDOWN_EXT.equals( getPageFileExtension( page ) ) ? "markdown" : "wiki" );

        // Set the props values to the page attributes
        setCustomProperties( p, props );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public boolean pageExists( final String pageName, final int version ) {
        if (version == PageProvider.LATEST_VERSION || version == versions.latestVersion( pageName ) ) {
            return pageExists(pageName);
        }

        final File dir = versions.oldPageDir( pageName );
        if( !dir.exists() || !dir.isDirectory() ) {
            return false;
        }

        return new File( dir, version + FILE_EXT ).exists();
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public List< Page > getVersionHistory( final String page ) throws ProviderException {
        final java.util.concurrent.locks.Lock readLock = rwLock.readLock();
        readLock.lock();
        try {
            final var list = new ArrayList< Page >();
            final int latest = versions.latestVersion( page );
            for( int i = latest; i > 0; i-- ) {
                final Page info = getPageInfo( page, i );
                if( info != null ) {
                    list.add( info );
                }
            }

            return list;
        } finally {
            readLock.unlock();
        }
    }

    /**
     *  Removes the relevant page directory under "OLD" -directory as well, but does not remove any extra subdirectories from it.
     *  It will only touch those files that it thinks to be WikiPages.
     *
     *  @param page {@inheritDoc}
     *  @throws {@inheritDoc}
     */
    @Override
    public void deletePage( final String page ) throws ProviderException {
        final java.util.concurrent.locks.Lock writeLock = rwLock.writeLock();
        writeLock.lock();
        try {
            super.deletePage( page );
            final File dir = versions.oldPageDir( page );
            if( dir.exists() && dir.isDirectory() ) {
                ProviderWriteGuard.check( "delete version history of " + page );
            }
            if( dir.exists() && dir.isDirectory() ) {
                final File[] files = dir.listFiles( new WikiFileFilter() );
                if( files == null ) {
                    LOG.warn( "Could not list old version files for deleted page '{}' in {}", page, dir.getAbsolutePath() );
                    return;
                }
                for( final File file : files ) {
                    if( !file.delete() ) {
                        LOG.warn( "Failed to delete old version file: {}", file.getAbsolutePath() );
                    }
                }

                final File propfile = new File( dir, PROPERTYFILE );
                if( propfile.exists() && !propfile.delete() ) {
                    LOG.warn( "Failed to delete properties file: {}", propfile.getAbsolutePath() );
                }

                if( !dir.delete() ) {
                    LOG.warn( "Failed to delete versions directory: {}", dir.getAbsolutePath() );
                }
            }
        } finally {
            writeLock.unlock();
        }
    }

    /**
     *  {@inheritDoc}
     *
     *  Deleting versions has never really worked, JSPWiki assumes that version histories are "not gappy". Using deleteVersion() is
     *  definitely not recommended.
     */
    @Override
    public void deleteVersion( final String page, final int version ) throws ProviderException {
        final java.util.concurrent.locks.Lock writeLock = rwLock.writeLock();
        writeLock.lock();
        try {
            final File dir = versions.oldPageDir( page );
            int latest = versions.latestVersion( page );
            if( version == PageProvider.LATEST_VERSION ||
                version == latest ||
                (version == 1 && latest == -1) ) {
                //  Delete the properties
                ProviderWriteGuard.check( "delete version properties of " + page );
                try {
                    final Properties props = versions.read( page );
                    props.remove( ((latest > 0) ? latest : 1)+".author" );
                    props.remove( ((latest > 0) ? latest : 1)+"." + StaleWriteDetector.EPOCH_KEY );
                    versions.write( page, props );
                } catch( final IOException e ) {
                    LOG.error("Unable to modify page properties",e);
                    throw new ProviderException("Could not modify page properties: " + e.getMessage(), e);
                }

                // We can let the FileSystemProvider take care of the actual deletion
                super.deleteVersion( page, PageProvider.LATEST_VERSION );

                //  Copy the old file to the new location
                latest = versions.latestVersion( page );

                final File pageDir = versions.oldPageDir( page );
                final File previousFile = new File( pageDir, latest + FILE_EXT );
                final File pageFile = findPage(page);
                ProviderWriteGuard.check( "restore previous version of " + page );
                try {
                    copyAtomically( previousFile, pageFile );
                } catch( final IOException e ) {
                    LOG.fatal("Something wrong with the page directory - you may have just lost data!",e);
                }

                return;
            }

            final File pageFile = new File( dir, ""+version+FILE_EXT );
            if( pageFile.exists() ) {
                ProviderWriteGuard.check( "delete version " + version + " of " + page );
                if( !pageFile.delete() ) {
                    LOG.error("Unable to delete page. {}", pageFile.getPath() );
                }
            } else {
                throw new NoSuchVersionException("Page "+page+", version="+version);
            }
        } finally {
            writeLock.unlock();
        }
    }

    /**
     *  {@inheritDoc}
     */
    // Reads version info for every page once (one properties lookup per page).
    @Override
    public Collection< Page > getAllPages() throws ProviderException {
        final java.util.concurrent.locks.Lock readLock = rwLock.readLock();
        readLock.lock();
        try {
            // super.getAllPages() already builds each page through the overridden getPageInfo( LATEST ).
            return super.getAllPages();
        } finally {
            readLock.unlock();
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public String getProviderInfo()
    {
        return "";
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void movePage( final String from, final String to ) throws ProviderException {
        final java.util.concurrent.locks.Lock writeLock = rwLock.writeLock();
        writeLock.lock();
        try {
            // Move the file itself
            final File fromFile = findPage( from );
            final File toFile = findPage( to );
            ProviderWriteGuard.check( "move page " + from );
            if( !fromFile.renameTo( toFile ) ) {
                LOG.warn( "Failed to rename page file {} to {}", fromFile, toFile );
            }

            // Move any old versions, but only if the source actually has a versions
            // directory — pages with no prior history have nothing to move and we
            // shouldn't log a spurious WARN for that case.
            final File fromOldDir = versions.oldPageDir( from );
            if( fromOldDir.isDirectory() ) {
                final File toOldDir = versions.oldPageDir( to );
                if( !fromOldDir.renameTo( toOldDir ) ) {
                    LOG.warn( "Failed to rename versions directory {} to {}", fromOldDir, toOldDir );
                }
            }

            // Invalidate file extension cache for both old and new page names
            invalidateFileExtensionCache( from );
            invalidateFileExtensionCache( to );

            // Invalidate property cache for both pages
            versions.invalidate( from );
            versions.invalidate( to );
        } finally {
            writeLock.unlock();
        }
    }

}
