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
 *         ThisPage/
 *            attachment.doc/
 *               attachment.properties
 *               1.doc
 *               2.doc
 *               3.doc
 *            picture.png/
 *               attachment.properties
 *               1.png
 *               2.png
 *         ThatPage/
 *            picture.png/
 *               attachment.properties
 *               1.png
 *             
 *  </PRE>
 *
 *  The names of the directories will be URLencoded.
 *  <p>
 *  "attachment.properties" consists of the following items:
 *  <UL>
 *   <LI>1.author = author name for version 1 (etc)
 *  </UL>
 */
public class BasicAttachmentProvider implements AttachmentProvider {

    private Engine engine;
    private String storageDir;
    
    /*
     * Disable client cache for files with patterns
     * since 2.5.96
     */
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
        storageDir = TextUtil.getCanonicalFilePathProperty( properties, PROP_STORAGEDIR,
                                                       System.getProperty("user.home") + File.separator + "wikantik-files");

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
     *  Finds storage dir, and if it exists, makes sure that it is valid.
     *
     *  @param wikipage Page to which this attachment is attached.
     */
    private File findPageDir( String wikipage ) throws ProviderException {
        wikipage = mangleName( wikipage );

        final File f = new File( storageDir, wikipage + DIR_EXTENSION );
        if( f.exists() && !f.isDirectory() ) {
            throw new ProviderException( "Storage dir '" + f.getAbsolutePath() + "' is not a directory!" );
        }

        return f;
    }

    private static String mangleName( final String wikiname ) {
        return TextUtil.urlEncodeUTF8( wikiname );
    }

    private static String unmangleName( final String filename )
    {
        return TextUtil.urlDecodeUTF8( filename );
    }
    
    /**
     *  Finds the dir in which the attachment lives.
     */
    private File findAttachmentDir( final Attachment att ) throws ProviderException {
        File f = new File( findPageDir( att.getParentName() ), mangleName( att.getFileName() + ATTDIR_EXTENSION ) );

        //  Migration code for earlier versions of JSPWiki. Originally, we used plain filename.  Then we realized we need
        //  to urlencode it.  Then we realized that we have to use a postfix to make sure illegal file names are never formed.
        if( !f.exists() ) {
            File oldf = new File( findPageDir( att.getParentName() ), mangleName( att.getFileName() ) );
            if( oldf.exists() ) {
                f = oldf;
            } else {
                oldf = new File( findPageDir( att.getParentName() ), att.getFileName() );
                if( oldf.exists() ) {
                    f = oldf;
                }
            }
        }

        return f;
    }

    /**
     * Goes through the repository and decides which version is the newest one in that directory.
     *
     * @return Latest version number in the repository, or 0, if there is no page in the repository.
     */
    private int findLatestVersion( final Attachment att ) throws ProviderException {
        final File attDir  = findAttachmentDir( att );
        final String[] pages = attDir.list( new AttachmentVersionFilter() );
        if( pages == null ) {
            return 0; // No such thing found.
        }

        int version = 0;
        for( final String page : pages ) {
            final int cutpoint = page.indexOf( '.' );
            final String pageNum = ( cutpoint > 0 ) ? page.substring( 0, cutpoint ) : page;

            try {
                final int res = Integer.parseInt( pageNum );

                if( res > version ) {
                    version = res;
                }
            } catch( final NumberFormatException e ) {
                LOG.debug( "skipping non-numeric version entry '{}' while computing latest version", pageNum );
            }
        }

        return version;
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
        String fileExt = "bin";

        final int dot = filename.lastIndexOf('.');
        if( dot >= 0 && dot < filename.length()-1 ) {
            fileExt = mangleName( filename.substring( dot+1 ) );
        }

        return fileExt;
    }

    /**
     *  Writes the page properties back to the file system.
     *  Note that it WILL overwrite any previous properties.
     */
    private void putPageProperties( final Attachment att, final Properties properties ) throws IOException, ProviderException {
        final File attDir = findAttachmentDir( att );
        final File propertyFile = new File( attDir, PROPERTY_FILE );
        ProviderWriteGuard.check( "write attachment properties " + att.getName() );
        AtomicFileWriter.write( propertyFile.toPath(),
                                out -> properties.store( out, " JSPWiki page properties for " + att.getName() + ". DO NOT MODIFY!" ) );
    }

    /**
     *  Reads page properties from the file system.
     */
    private Properties getPageProperties( final Attachment att ) throws IOException, ProviderException {
        final Properties props = new Properties();
        final File propertyFile = new File( findAttachmentDir(att), PROPERTY_FILE );
        if( propertyFile.exists() ) {
            try( InputStream in = Files.newInputStream( propertyFile.toPath() ) ) {
                props.load( in );
            } catch( final IOException ioe ) {
                LOG.error( ioe.getMessage() );
            }
        }
        
        return props;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void putAttachmentData( final Attachment att, final InputStream data ) throws ProviderException, IOException {
        final File attDir = findAttachmentDir( att );

        if( !attDir.exists() && !attDir.mkdirs() ) {
            LOG.warn( "Failed to create attachment directory: {}", attDir.getAbsolutePath() );
        }
        final int latestVersion = findLatestVersion( att );
        final int versionNumber = latestVersion + 1;

        final File newfile = new File( attDir, versionNumber + "." + getFileExtension( att.getFileName() ) );
        try {
            LOG.info( "Uploading attachment {} to page {}", att.getFileName(), att.getParentName() );
            LOG.info( "Saving attachment contents to {}", newfile.getAbsolutePath() );
            ProviderWriteGuard.check( "write attachment " + att.getName() );
            AtomicFileWriter.write( newfile.toPath(), out -> FileUtil.copyContents( data, out ) );

            final Properties props = getPageProperties( att );

            String author = att.getAuthor();
            if( author == null ) {
                author = "unknown"; // not localized: no context is available at this layer
            }
            props.setProperty( versionNumber + ".author", author );

            final String changeNote = att.getAttribute( Page.CHANGENOTE );
            if( changeNote != null ) {
                props.setProperty( versionNumber + ".changenote", changeNote );
            }
            
            putPageProperties( att, props );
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

    private File findFile( final File dir, final Attachment att ) throws FileNotFoundException, ProviderException {
        int version = att.getVersion();
        if( version == WikiProvider.LATEST_VERSION ) {
            version = findLatestVersion( att );
        }

        final String ext = getFileExtension( att.getFileName() );
        File f = new File( dir, version + "." + ext );

        if( !f.exists() ) {
            if( "bin".equals( ext ) ) {
                final File fOld = new File( dir, version + "." );
                if( fOld.exists() ) {
                    f = fOld;
                }
            }
            if( !f.exists() ) {
                throw new FileNotFoundException( "No such file: " + f.getAbsolutePath() + " exists." );
            }
        }

        return f;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public InputStream getAttachmentData( final Attachment att ) throws IOException, ProviderException {
        final File attDir = findAttachmentDir( att );
        try {
            final File f = findFile( attDir, att );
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
        final File dir = findPageDir( page.getName() );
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
        String attachmentName = unmangleName( attachment );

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
        final File attDir = new File( storageDir );
        if( !attDir.exists() && !attDir.mkdirs() ) {
            throw new ProviderException( "Specified attachment directory " + storageDir + " does not exist!" );
        }

        final var list = new ArrayList< Attachment >();
        final String[] pagesWithAttachments = attDir.list( new AttachmentFilter() );

        if( pagesWithAttachments != null ) {
            for( final String pagesWithAttachment : pagesWithAttachments ) {
                String pageId = unmangleName( pagesWithAttachment );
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
        final File dir = findAttachmentDir( att );
        if( !dir.exists() ) {
            // LOG.debug("Attachment dir not found - thus no attachment can exist.");
            return null;
        }
        
        if( version == WikiProvider.LATEST_VERSION ) {
            version = findLatestVersion(att);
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
            final Properties props = getPageProperties( att );
            att.setAuthor( props.getProperty( version+".author" ) );
            final String changeNote = props.getProperty( version+".changenote" );
            if( changeNote != null ) {
                att.setAttribute( Page.CHANGENOTE, changeNote );
            }

            final File f = findFile( dir, att );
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
            final int latest = findLatestVersion( att );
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
        final File dir = findAttachmentDir( att );
        int version = att.getVersion();
        if( version == WikiProvider.LATEST_VERSION ) {
            version = findLatestVersion( att );
        }

        try {
            final File versionFile = findFile( dir, att );
            ProviderWriteGuard.check( "delete attachment version " + att.getName() );
            if( !versionFile.delete() ) {
                throw new ProviderException( "Failed to delete attachment version file " + versionFile.getAbsolutePath() );
            }
            final Properties props = getPageProperties( att );
            props.remove( version + ".author" );
            props.remove( version + ".changenote" );
            putPageProperties( att, props );
        } catch( final FileNotFoundException e ) {
            // Version already absent — treat as a no-op, consistent with deleteAttachment's
            // tolerance of missing files.
            LOG.warn( "deleteVersion: no stored file for {} version {}: {}", att.getName(), version, e.getMessage() );
        } catch( final IOException e ) {
            throw new ProviderException( "Could not update attachment properties after deleting version "
                    + version + " of " + att.getName() + ": " + e.getMessage() );
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void deleteAttachment( final Attachment att ) throws ProviderException {
        final File dir = findAttachmentDir( att );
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
     *  D9: previously a failed rename merely logged a {@code WARN} and the API
     *  reported success — leaving attachments orphaned under the old page
     *  directory while the page itself moved. Now:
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
        final File srcDir = findPageDir( oldParent );
        final File destDir = findPageDir( newParent );

        LOG.debug( "Trying to move all attachments from {} to {}", srcDir, destDir );

        if( !srcDir.exists() ) {
            // Nothing to move — page had no attachments.
            return;
        }

        if( destDir.exists() ) {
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
            // Only delete the source if the copy succeeded in full.
            deleteDirectoryRecursive( srcDir.toPath() );
        } catch( final java.io.IOException e ) {
            // Roll back the partial copy so we don't leave the attachments
            // orphaned in two places at once.
            try {
                deleteDirectoryRecursive( destDir.toPath() );
            } catch( final java.io.IOException cleanupErr ) {
                LOG.warn( "Failed to roll back partial copy at {}: {}", destDir, cleanupErr.getMessage() );
            }
            throw new ProviderException(
                    "Failed to move attachments from '" + oldParent + "' to '" + newParent
                            + "': " + e.getMessage(), e );
        }
    }

    /** D9: NIO-based recursive directory copy used by the rename fallback. */
    private static void copyDirectoryRecursive( final java.nio.file.Path src, final java.nio.file.Path dst )
            throws java.io.IOException {
        java.nio.file.Files.walkFileTree( src, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(
                    final java.nio.file.Path dir,
                    final java.nio.file.attribute.BasicFileAttributes attrs ) throws java.io.IOException {
                final java.nio.file.Path target = dst.resolve( src.relativize( dir ) );
                if( !java.nio.file.Files.exists( target ) ) {
                    java.nio.file.Files.createDirectories( target );
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(
                    final java.nio.file.Path file,
                    final java.nio.file.attribute.BasicFileAttributes attrs ) throws java.io.IOException {
                final java.nio.file.Path target = dst.resolve( src.relativize( file ) );
                java.nio.file.Files.copy( file, target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING );
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        } );
    }

    /** D9: NIO-based recursive directory delete used after a successful copy fallback. */
    private static void deleteDirectoryRecursive( final java.nio.file.Path root ) throws java.io.IOException {
        if( !java.nio.file.Files.exists( root ) ) {
            return;
        }
        java.nio.file.Files.walkFileTree( root, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(
                    final java.nio.file.Path file,
                    final java.nio.file.attribute.BasicFileAttributes attrs ) throws java.io.IOException {
                java.nio.file.Files.delete( file );
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(
                    final java.nio.file.Path dir, final java.io.IOException exc ) throws java.io.IOException {
                if( exc != null ) throw exc;
                java.nio.file.Files.delete( dir );
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        } );
    }

}

