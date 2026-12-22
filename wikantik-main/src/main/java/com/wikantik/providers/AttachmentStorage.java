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

import com.wikantik.api.core.Attachment;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.util.AtomicFileWriter;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * The on-disk layout of {@link BasicAttachmentProvider}: where a page's attachment directory, an
 * attachment's version directory and its version files live, and how its {@code attachment.properties}
 * file is read and written. Split out of the provider so the layout rules sit in one place.
 *
 * <p>Invariant: every name and path produced here is byte-identical to the layout already on disk
 * (URL-encoded UTF-8 directory names, the {@code -att}/{@code -dir} suffixes, the legacy plain-name
 * directories, {@code N.ext} version files); nothing here changes it.
 */
final class AttachmentStorage {

    // Same logger name as the provider: log lines moved here keep their source category.
    private static final Logger LOG = LogManager.getLogger( BasicAttachmentProvider.class );

    private final String storageDir;

    AttachmentStorage( final String storageDir ) {
        this.storageDir = storageDir;
    }

    String storageDir() {
        return storageDir;
    }

    static String mangleName( final String wikiname ) {
        return TextUtil.urlEncodeUTF8( wikiname );
    }

    static String unmangleName( final String filename ) {
        return TextUtil.urlDecodeUTF8( filename );
    }

    /** The file extension of an attachment name ("test.png" gives "png"), or "bin" when it has none. */
    static String fileExtension( final String filename ) {
        String fileExt = "bin";

        final int dot = filename.lastIndexOf('.');
        if( dot >= 0 && dot < filename.length()-1 ) {
            fileExt = mangleName( filename.substring( dot+1 ) );
        }

        return fileExt;
    }

    /** Finds a page's attachment directory and makes sure that, if it exists, it is a directory. */
    File pageDir( final String wikipage ) throws ProviderException {
        final File f = new File( storageDir, mangleName( wikipage ) + BasicAttachmentProvider.DIR_EXTENSION );
        if( f.exists() && !f.isDirectory() ) {
            throw new ProviderException( "Storage dir '" + f.getAbsolutePath() + "' is not a directory!" );
        }

        return contained( f, wikipage );
    }

    /**
     * Refuses any path that does not resolve strictly inside the storage root: the page name is only URL-encoded, which
     * leaves '/' and '.' intact, so a name such as {@code Real/../../x} would otherwise leave the storage directory.
     * Compares {@link Path}s (never strings), so a sibling sharing the root's name prefix is not mistaken for inside.
     */
    private File contained( final File f, final String name ) throws ProviderException {
        final Path root = new File( storageDir ).toPath().toAbsolutePath().normalize();
        final Path p = f.toPath().toAbsolutePath().normalize();
        if( !p.startsWith( root ) || p.equals( root ) ) {
            LOG.warn( "Refusing attachment path for '{}': '{}' is outside the storage directory '{}'", name, p, root );
            throw new ProviderException( "Attachment name '" + name + "' resolves outside the attachment storage directory" );
        }
        return f;
    }

    /** Finds the directory in which the attachment lives, honouring the two legacy directory namings. */
    File attachmentDir( final Attachment att ) throws ProviderException {
        final String fileName = att.getFileName();
        if( ".".equals( fileName ) || "..".equals( fileName ) ) {
            LOG.warn( "Refusing attachment file name '{}' on page '{}'", fileName, att.getParentName() );
            throw new ProviderException( "Invalid attachment file name '" + fileName + "'" );
        }
        File f = contained( new File( pageDir( att.getParentName() ), mangleName( att.getFileName() + BasicAttachmentProvider.ATTDIR_EXTENSION ) ), att.getName() );

        //  Migration code for earlier versions of JSPWiki. Originally, we used plain filename.  Then we realized we need
        //  to urlencode it.  Then we realized that we have to use a postfix to make sure illegal file names are never formed.
        if( !f.exists() ) {
            File oldf = contained( new File( pageDir( att.getParentName() ), mangleName( att.getFileName() ) ), att.getName() );
            if( oldf.exists() ) {
                f = oldf;
            } else {
                oldf = contained( new File( pageDir( att.getParentName() ), att.getFileName() ), att.getName() );
                if( oldf.exists() ) {
                    f = oldf;
                }
            }
        }

        return f;
    }

    /**
     * Goes through the attachment directory and decides which version is the newest one.
     *
     * @return Latest version number, or 0 if there is none.
     */
    int latestVersion( final Attachment att ) throws ProviderException {
        final String[] pages = attachmentDir( att ).list( new BasicAttachmentProvider.AttachmentVersionFilter() );
        if( pages == null ) {
            return 0; // No such thing found.
        }

        int version = 0;
        for( final String page : pages ) {
            final int cutpoint = page.indexOf( '.' );
            final String pageNum = ( cutpoint > 0 ) ? page.substring( 0, cutpoint ) : page;

            try {
                version = Math.max( version, Integer.parseInt( pageNum ) );
            } catch( final NumberFormatException e ) {
                LOG.debug( "skipping non-numeric version entry '{}' while computing latest version", pageNum );
            }
        }

        return version;
    }

    /**
     * The file holding the attachment's requested version inside {@code dir}: {@code N.<ext>}, or for an attachment
     * with no extension also the legacy {@code N.} name.
     *
     * @throws FileNotFoundException when neither exists
     */
    File versionFile( final File dir, final Attachment att ) throws FileNotFoundException, ProviderException {
        int version = att.getVersion();
        if( version == WikiProvider.LATEST_VERSION ) {
            version = latestVersion( att );
        }

        final String ext = fileExtension( att.getFileName() );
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

    /** Writes the attachment's properties back to the file system, replacing any previous ones. */
    void writeProperties( final Attachment att, final Properties properties ) throws IOException, ProviderException {
        final File propertyFile = new File( attachmentDir( att ), BasicAttachmentProvider.PROPERTY_FILE );
        ProviderWriteGuard.check( "write attachment properties " + att.getName() );
        AtomicFileWriter.write( propertyFile.toPath(),
                                out -> properties.store( out, " JSPWiki page properties for " + att.getName() + ". DO NOT MODIFY!" ) );
    }

    /**
     * Reads the attachment's properties; empty when there is no property file. A file that exists but cannot be read is
     * logged and also reads as empty, so the caller cannot tell the two apart.
     */
    Properties readProperties( final Attachment att ) throws IOException, ProviderException {
        final Properties props = new Properties();
        final File propertyFile = new File( attachmentDir( att ), BasicAttachmentProvider.PROPERTY_FILE );
        if( propertyFile.exists() ) {
            try( InputStream in = Files.newInputStream( propertyFile.toPath() ) ) {
                props.load( in );
            } catch( final IOException ioe ) {
                // LOG.error justified: unreadable property file in the attachment store is a storage failure operators must see
                LOG.error( ioe.getMessage() );
            }
        }

        return props;
    }
}
