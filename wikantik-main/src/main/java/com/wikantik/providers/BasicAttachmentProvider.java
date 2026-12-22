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
import com.wikantik.api.core.Attachment;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.AttachmentProvider;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.search.QueryItem;
import com.wikantik.api.spi.Wiki;
import com.wikantik.pages.PageTimeComparator;
import com.wikantik.util.AtomicFileWriter;
import com.wikantik.util.FileUtil;
import com.wikantik.util.TextUtil;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 *  Provides basic, versioning attachments.
 *
 *  <PRE>
 *   Structure is as follows:
 *      attachment_dir/
 *         ThisPage-att/
 *            attachment.doc-dir/
 *               attachment.properties
 *               1.doc
 *               2.doc
 *               3.doc
 *            picture.png-dir/
 *               attachment.properties
 *               1.png
 *               2.png
 *         ThatPage-att/
 *            picture.png-dir/
 *               attachment.properties
 *               1.png
 *
 *  </PRE>
 *
 *  The names of the directories are URL-encoded; directories of older layouts without the {@code -dir} suffix are
 *  still found.
 *  <p>
 *  "attachment.properties" consists of the following items:
 *  <UL>
 *   <LI>1.author = author name for version 1 (etc)
 *   <LI>1.changenote = change note of version 1, when it had one
 *  </UL>
 *
 *  The directory and file naming lives in {@link AttachmentStorage}; the page-rename move in
 *  {@link AttachmentDirectoryMover}.
 *
 *  <p>No lock is held anywhere in this class. The next version number is the highest version file on disk plus one,
 *  so two uploads of one attachment racing each other pick the same number and the later replaces the earlier file.
 *  Each file is replaced atomically, but a version file and the properties naming its author are two separate writes.</p>
 */
public class BasicAttachmentProvider implements AttachmentProvider {

    private Engine engine;
    private AttachmentStorage storage;

    /** Attachments whose name matches are marked not cacheable by the client; null when {@link #PROP_DISABLECACHE} is unset. */
    private Pattern disableCache;

    /** The property name for specifying which attachments are not cached.  Value is <tt>{@value}</tt>. */
    public static final String PROP_DISABLECACHE = "wikantik.basicAttachmentProvider.disableCache";

    /** The name of the property file. */
    public static final String PROPERTY_FILE = "attachment.properties";

    /** The default extension for the page attachment directory name. */
    public static final String DIR_EXTENSION = "-att";

    /** The default extension for the attachment directory. */
    public static final String ATTDIR_EXTENSION = "-dir";

    private static final Logger LOG = LogManager.getLogger( BasicAttachmentProvider.class );

    /**
     *  {@inheritDoc}
     */
    @Override
    public void initialize( final Engine engine, final Properties properties ) throws NoRequiredPropertyException, IOException {
        this.engine = engine;
        final String storageDir = TextUtil.getCanonicalFilePathProperty( properties, PROP_STORAGEDIR,
                                                       System.getProperty("user.home") + File.separator + "wikantik-files");
        storage = new AttachmentStorage( storageDir );

        final String patternString = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties().getProperty( PROP_DISABLECACHE );
        if ( patternString != null ) {
            disableCache = Pattern.compile(patternString);
        }

        //  Check if the directory exists - if it doesn't, create it.
        final File f = new File( storageDir );
        if( !f.exists() && !f.mkdirs() ) {
            LOG.warn( "Failed to create attachment storage directory: {}", storageDir );
        }

        // Some sanity checks
        if( !f.exists() ) {
            throw new IOException( "Could not find or create attachment storage directory '" + storageDir + "'" );
        }

        if( !f.canWrite() ) {
            throw new IOException( "Cannot write to the attachment storage directory '" + storageDir + "'" );
        }

        if( !f.isDirectory() ) {
            throw new IOException( "Your attachment storage points to a file, not a directory: '" + storageDir + "'" );
        }
    }

    /**
     *  Returns the file extension.  For example "test.png" returns "png".
     *  <p>
     *  If file has no extension, will return "bin"
     *
     *  @param filename The file name to check
     *  @return The extension.  If no extension is found, returns "bin".
     */
    protected static String getFileExtension( final String filename ) {
        return AttachmentStorage.fileExtension( filename );
    }

    /**
     *  {@inheritDoc}
     *
     *  <p>Writes {@code N.<ext>} (N = latest + 1) atomically from {@code data}, then rewrites
     *  {@code attachment.properties} with that version's author and change note. A crash or failure between the two leaves
     *  a version file that has no author entry; it still counts as the latest version and the next upload becomes N+1.
     *  I/O failures are logged and rethrown as the original {@link IOException}.</p>
     */
    @Override
    public void putAttachmentData( final Attachment att, final InputStream data ) throws ProviderException, IOException {
        final File attDir = storage.attachmentDir( att );

        if( !attDir.exists() && !attDir.mkdirs() ) {
            LOG.warn( "Failed to create attachment directory: {}", attDir.getAbsolutePath() );
        }
        final int latestVersion = storage.latestVersion( att );
        final int versionNumber = latestVersion + 1;

        final File newfile = new File( attDir, versionNumber + "." + getFileExtension( att.getFileName() ) );
        try {
            LOG.info( "Uploading attachment {} to page {}", att.getFileName(), att.getParentName() );
            LOG.info( "Saving attachment contents to {}", newfile.getAbsolutePath() );
            ProviderWriteGuard.check( "write attachment " + att.getName() );
            AtomicFileWriter.write( newfile.toPath(), out -> FileUtil.copyContents( data, out ) );

            final Properties props = storage.readProperties( att );

            String author = att.getAuthor();
            if( author == null ) {
                author = "unknown"; // not localized: no context is available at this layer
            }
            props.setProperty( versionNumber + ".author", author );

            final String changeNote = att.getAttribute( Page.CHANGENOTE );
            if( changeNote != null ) {
                props.setProperty( versionNumber + ".changenote", changeNote );
            }

            storage.writeProperties( att, props );
        } catch( final IOException e ) {
            LOG.error( "Could not save attachment data: ", e );
            throw (IOException) e.fillInStackTrace();
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public String getProviderInfo() {
        return "";
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public InputStream getAttachmentData( final Attachment att ) throws IOException, ProviderException {
        final File attDir = storage.attachmentDir( att );
        try {
            final File f = storage.versionFile( attDir, att );
            return Files.newInputStream( f.toPath() );
        } catch( final FileNotFoundException e ) {
            LOG.error( "File not found: {}", e.getMessage() );
            throw new ProviderException( "No such page was found.", e );
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public List< Attachment > listAttachments( final Page page ) throws ProviderException {
        final List< Attachment > result = new ArrayList<>();
        final File dir = storage.pageDir( page.getName() );
        final String[] attachments = dir.list();
        if( attachments != null ) {
            //  We now have a list of all potential attachments in the directory.
            for( final String attachment : attachments ) {
                final Attachment att = resolveAttachmentEntry( page, dir, attachment );
                if( att != null ) {
                    result.add( att );
                }
            }
        }

        return result;
    }

    /**
     *  Resolves a single directory entry under a page's attachment directory into an
     *  {@link Attachment}, or {@code null} if the entry isn't an attachment directory
     *  (or, for a legacy-style directory, has no property file — not obviously an
     *  attachment). Logs and returns {@code null} if the entry's info has disappeared
     *  since the directory listing was taken. Split out of {@link #listAttachments(Page)}
     *  to keep that method's complexity in check.
     */
    private Attachment resolveAttachmentEntry( final Page page, final File dir, final String attachment ) throws ProviderException {
        final File f = new File( dir, attachment );
        if( !f.isDirectory() ) {
            return null;
        }
        String attachmentName = AttachmentStorage.unmangleName( attachment );

        //  Is it a new-stylea attachment directory?  If yes, we'll just deduce the name.  If not, however,
        //  we'll check if there's a suitable property file in the directory.
        if( attachmentName.endsWith( ATTDIR_EXTENSION ) ) {
            attachmentName = attachmentName.substring( 0, attachmentName.length() - ATTDIR_EXTENSION.length() );
        } else {
            final File propFile = new File( f, PROPERTY_FILE );
            if( !propFile.exists() ) {
                //  This is not obviously a JSPWiki attachment, so let's just skip it.
                return null;
            }
        }

        final Attachment att = getAttachmentInfo( page, attachmentName, WikiProvider.LATEST_VERSION );
        //  Sanity check - shouldn't really be happening, unless you mess with the repository directly.
        if( att == null ) {
            LOG.error( "Attachment disappeared while reading information:"
                    + " if you did not touch the repository, there is a serious bug somewhere or perhaps it"
                    + " was deleted by antivirus software, etc. " + "Attachment = " + attachment
                    + ", decoded = " + attachmentName );
        }
        return att;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Collection< Attachment > findAttachments( final QueryItem[] query ) {
        return new ArrayList<>();
    }

    /**
     *  {@inheritDoc}
     */
    // Walks every attachment directory on each call; not indexed.
    @Override
    public List< Attachment > listAllChanged( final Date timestamp ) throws ProviderException {
        final String storageDir = storage.storageDir();
        final File attDir = new File( storageDir );
        if( !attDir.exists() && !attDir.mkdirs() ) {
            throw new ProviderException( "Specified attachment directory " + storageDir + " does not exist!" );
        }

        final var list = new ArrayList< Attachment >();
        final String[] pagesWithAttachments = attDir.list( new AttachmentFilter() );

        if( pagesWithAttachments != null ) {
            for( final String pagesWithAttachment : pagesWithAttachments ) {
                String pageId = AttachmentStorage.unmangleName( pagesWithAttachment );
                pageId = pageId.substring( 0, pageId.length() - DIR_EXTENSION.length() );

                final Collection< Attachment > c = listAttachments( Wiki.contents().page( engine, pageId ) );
                for( final Attachment att : c ) {
                    if( att.getLastModified().after( timestamp ) ) {
                        list.add( att );
                    }
                }
            }
        }

        list.sort( new PageTimeComparator() );

        return list;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Attachment getAttachmentInfo( final Page page, final String name, int version ) throws ProviderException {
        final Attachment att = new com.wikantik.attachment.Attachment( engine, page.getName(), name );
        final File dir = storage.attachmentDir( att );
        if( !dir.exists() ) {
            // LOG.debug("Attachment dir not found - thus no attachment can exist.");
            return null;
        }

        if( version == WikiProvider.LATEST_VERSION ) {
            version = storage.latestVersion( att );
        }

        att.setVersion( version );

        // Should attachment be cachable by the client (browser)?
        if( disableCache != null ) {
            final Matcher matcher = disableCache.matcher( name );
            if( matcher.matches() ) {
                att.setCacheable( false );
            }
        }

        try {
            final Properties props = storage.readProperties( att );
            att.setAuthor( props.getProperty( version+".author" ) );
            final String changeNote = props.getProperty( version+".changenote" );
            if( changeNote != null ) {
                att.setAttribute( Page.CHANGENOTE, changeNote );
            }

            final File f = storage.versionFile( dir, att );
            att.setSize( f.length() );
            att.setLastModified( new Date( f.lastModified() ) );
        } catch( final FileNotFoundException e ) {
            LOG.error( "Can't get attachment properties for {}", att, e );
            return null;
        } catch( final IOException e ) {
            LOG.error("Can't read page properties", e );
            throw new ProviderException("Cannot read page properties: "+e.getMessage(), e);
        }

        return att;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public List< Attachment > getVersionHistory( final Attachment att ) {
        final var list = new ArrayList< Attachment >();
        try {
            final int latest = storage.latestVersion( att );
            for( int i = latest; i >= 1; i-- ) {
                final Attachment a = getAttachmentInfo( Wiki.contents().page( engine, att.getParentName() ), att.getFileName(), i );
                if( a != null ) {
                    list.add( a );
                }
            }
        } catch( final ProviderException e ) {
            LOG.error( "Getting version history failed for page: {}", att, e );
            // The failure is logged and an empty history is returned rather than failing the caller.
        }

        return list;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void deleteVersion( final Attachment att ) throws ProviderException {
        final File dir = storage.attachmentDir( att );
        int version = att.getVersion();
        if( version == WikiProvider.LATEST_VERSION ) {
            version = storage.latestVersion( att );
        }

        try {
            final File versionFile = storage.versionFile( dir, att );
            ProviderWriteGuard.check( "delete attachment version " + att.getName() );
            if( !versionFile.delete() ) {
                throw new ProviderException( "Failed to delete attachment version file " + versionFile.getAbsolutePath() );
            }
            final Properties props = storage.readProperties( att );
            props.remove( version + ".author" );
            props.remove( version + ".changenote" );
            storage.writeProperties( att, props );
        } catch( final FileNotFoundException e ) {
            // Version already absent — treat as a no-op, consistent with deleteAttachment's
            // tolerance of missing files.
            LOG.warn( "deleteVersion: no stored file for {} version {}: {}", att.getName(), version, e.getMessage() );
        } catch( final IOException e ) {
            throw new ProviderException( "Could not update attachment properties after deleting version "
                    + version + " of " + att.getName() + ": " + e.getMessage(), e );
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void deleteAttachment( final Attachment att ) throws ProviderException {
        final File dir = storage.attachmentDir( att );
        final String[] files = dir.list();
        if( files == null ) {
            return;
        }
        ProviderWriteGuard.check( "delete attachment " + att.getName() );
        for( final String filename : files ) {
            final File file = new File( dir.getAbsolutePath() + "/" + filename );
            if( !file.delete() ) {
                LOG.warn( "Failed to delete attachment file: {}", file.getAbsolutePath() );
            }
        }
        if( !dir.delete() ) {
            LOG.warn( "Failed to delete attachment directory: {}", dir.getAbsolutePath() );
            return;
        }

        // Last attachment of the page gone: do not leave an empty <page>-att directory behind.
        final File pageDir = dir.getParentFile();
        final String[] remaining = pageDir == null ? null : pageDir.list();
        if( remaining != null && remaining.length == 0 && !pageDir.delete() ) {
            LOG.warn( "Failed to delete empty attachment directory: {}", pageDir.getAbsolutePath() );
        }
    }

    /**
     *  Returns only those directories that contain attachments.
     */
    public static class AttachmentFilter implements FilenameFilter {
        /**
         *  {@inheritDoc}
         */
        @Override
        public boolean accept( final File dir, final String name )
        {
            return name.endsWith( DIR_EXTENSION );
        }
    }

    /**
     *  Accepts only files that are actual versions, no control files.
     */
    public static class AttachmentVersionFilter implements FilenameFilter {
        /**
         *  {@inheritDoc}
         */
        @Override
        public boolean accept( final File dir, final String name )
        {
            // In-flight AtomicFileWriter temp files are not versions (hidden, ".tmp").
            return !PROPERTY_FILE.equals( name ) && !name.startsWith( "." ) && !name.endsWith( AtomicFileWriter.TMP_SUFFIX );
        }
    }

    /**
     *  {@inheritDoc}
     *
     *  <p>Delegates to {@link AttachmentDirectoryMover}; a failed move is never reported as success:</p>
     *  <ul>
     *    <li>If the source attachment directory does not exist there's nothing
     *        to move and we silently succeed (the typical case for pages
     *        without attachments).</li>
     *    <li>If the destination directory already exists we fail loudly with a
     *        {@link ProviderException} — the caller is responsible for ensuring
     *        the target slot is free.</li>
     *    <li>If a single-syscall rename fails (e.g. a cross-filesystem move),
     *        we fall back to a copy-then-delete using NIO. If the copy fails,
     *        the partial copy is rolled back and a {@link ProviderException} is
     *        thrown so the page rename pipeline can decide whether to abort
     *        the whole operation.</li>
     *  </ul>
     */
    @Override
    public void moveAttachmentsForPage( final String oldParent, final String newParent ) throws ProviderException {
        AttachmentDirectoryMover.move( storage.pageDir( oldParent ), storage.pageDir( newParent ), oldParent, newParent );
    }

}
