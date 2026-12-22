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
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;

import com.wikantik.util.AtomicFileWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Properties;

/**
 *  Non-versioning, file-system-backed {@link com.wikantik.api.providers.PageProvider}.
 *
 *  <p>This is the simplest concrete subclass of {@link AbstractFileProvider}.  It stores each
 *  page as a single content file ({@code .md} or {@code .txt}) plus a companion
 *  {@code .properties} file for author, changenote, and custom metadata.  No version history
 *  is maintained -- every save overwrites the previous content.</p>
 *
 *  <h3>Hook methods overridden from {@code AbstractFileProvider}</h3>
 *  <ul>
 *    <li>{@link #putPageText(Page, String)} -- calls {@code super} to write content, then
 *        persists page properties (author, changenote, custom attributes) to the companion
 *        {@code .properties} file.</li>
 *    <li>{@link #getPageInfo(String, int)} -- calls {@code super} to get the base
 *        {@code Page}, then enriches it with metadata read from the {@code .properties}
 *        file.</li>
 *    <li>{@link #deletePage(String)} -- calls {@code super} to remove the content file,
 *        then deletes the companion {@code .properties} file.</li>
 *    <li>{@link #movePage(String, String)} -- renames both the content file and the
 *        {@code .properties} file.</li>
 *  </ul>
 *
 *  @see AbstractFileProvider
 *  @see VersioningFileProvider
 */
public class FileSystemProvider extends AbstractFileProvider {

    private static final Logger LOG = LogManager.getLogger( FileSystemProvider.class );

    /** All metadata is stored in a file with this extension. */
    public static final String PROP_EXT = ".properties";

    /**
     *  {@inheritDoc}
     *
     *  <p>Order of writes: custom properties are validated first, then the page text is replaced atomically, then
     *  the {@code .properties} file is replaced atomically.  Each file is crash-safe on its own, but the pair is not:
     *  a crash or I/O failure between the two leaves the new text with the previous author and change note.
     *  No lock is held; concurrent saves of one page can interleave their two writes.</p>
     */
    @Override
    public void putPageText( final Page page, final String text ) throws ProviderException {
        try {
            // Refuse invalid custom properties before the text is written: validating them afterwards left
            // the new text on disk under a save that was reported as failed.
            getCustomProperties( page, new Properties() );
        } catch( final IOException e ) {
            LOG.error( "Refusing to save page '{}': {}", page.getName(), e.getMessage(), e );
            throw new ProviderException( "Could not save page properties for '" + page.getName() + "': " + e.getMessage(), e );
        }
        super.putPageText( page, text );
        ProviderWriteGuard.check( "write page properties " + page.getName() );
        try {
            putPageProperties( page );
        } catch( final IOException e ) {
            LOG.error( "Saving properties of page '{}' failed: {}", page.getName(), e.getMessage(), e );
            throw new ProviderException( "Could not save page properties for '" + page.getName() + "': " + e.getMessage(), e );
        }
    }

    /**
     *  Stores basic metadata to a file.
     */
    private void putPageProperties( final Page page ) throws IOException {
        final Properties props = new Properties();
        final String author = page.getAuthor();
        final String changenote = page.getAttribute( Page.CHANGENOTE );
        final String viewcount = page.getAttribute( Page.VIEWCOUNT );
        final String markupSyntax = page.getAttribute( Page.MARKUP_SYNTAX );

        if( author != null ) {
            props.setProperty( Page.AUTHOR, author );
        }

        if( changenote != null ) {
            props.setProperty( Page.CHANGENOTE, changenote );
        }

        if( viewcount != null ) {
            props.setProperty( Page.VIEWCOUNT, viewcount );
        }

        if( markupSyntax != null ) {
            props.setProperty( Page.MARKUP_SYNTAX, markupSyntax );
        }

        // Get additional custom properties from page and add to props
        getCustomProperties( page, props );

        final File file = new File( getPageDirectory(), mangleName( page.getName() ) + PROP_EXT );
        AtomicFileWriter.write( file.toPath(), out -> props.store( out, "JSPWiki page properties for page "+page.getName() ) );
    }
    
    /**
     *  Gets basic metadata from file.
     */
    private void getPageProperties( final Page page ) throws IOException {
        final File file = new File( getPageDirectory(), mangleName( page.getName() ) + PROP_EXT );
        if( file.exists() ) {
            try( InputStream in = Files.newInputStream( file.toPath() ) ) {
                final Properties  props = new Properties();
                props.load( in );
                page.setAuthor( props.getProperty( Page.AUTHOR ) );

                final String changenote = props.getProperty( Page.CHANGENOTE );
                if( changenote != null ) {
                    page.setAttribute( Page.CHANGENOTE, changenote );
                }

                final String viewcount = props.getProperty( Page.VIEWCOUNT );
                if( viewcount != null ) {
                    page.setAttribute( Page.VIEWCOUNT, viewcount );
                }

                // Get markup syntax from properties, or infer from file extension
                String markupSyntax = props.getProperty( Page.MARKUP_SYNTAX );
                if( markupSyntax == null ) {
                    // Infer from file extension
                    final String extension = getPageFileExtension( page.getName() );
                    if( MARKDOWN_EXT.equals( extension ) ) {
                        markupSyntax = "markdown";
                    } else {
                        markupSyntax = "wiki";
                    }
                }
                page.setAttribute( Page.MARKUP_SYNTAX, markupSyntax );

                // Set the props values to the page attributes
                setCustomProperties( page, props );
            }
        } else {
            // No properties file exists, infer markup syntax from file extension
            final String extension = getPageFileExtension( page.getName() );
            if( MARKDOWN_EXT.equals( extension ) ) {
                page.setAttribute( Page.MARKUP_SYNTAX, "markdown" );
            } else {
                page.setAttribute( Page.MARKUP_SYNTAX, "wiki" );
            }
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public Page getPageInfo( final String page, final int version ) throws ProviderException {
        final Page pageInfo = super.getPageInfo( page, version );
        if( pageInfo != null ) {
            try {
                getPageProperties( pageInfo );
            } catch( final IOException e ) {
                LOG.error( "Unable to read page properties", e );
                throw new ProviderException( "Unable to read page properties, check logs.", e );
            }
        }

        return pageInfo;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public void deletePage( final String pageName) throws ProviderException {
        super.deletePage( pageName );
        ProviderWriteGuard.check( "delete page properties " + pageName );
        final File file = new File( getPageDirectory(), mangleName(pageName)+PROP_EXT );
        if( file.exists() && !file.delete() ) {
            LOG.warn( "Failed to delete properties file: {}", file.getAbsolutePath() );
        }
    }

    /**
     *  {@inheritDoc}
     *
     *  <p>Renames the page file, then the {@code .properties} file; when the second rename fails the first is
     *  undone (and logged at error level if even that fails), so the move succeeds or fails whole barring a crash
     *  between the two renames.  The extension caches are not touched here.</p>
     */
    @Override
    public void movePage( final String from, final String to ) throws ProviderException {
        final File fromPage = findPage( from );
        final File toPage = moveTargetFor( fromPage, to );
        ProviderWriteGuard.check( "move page " + from );
        // A rename that does not happen is an error: the caller goes on to rewrite links and re-key the page (BH-A1).
        if( !fromPage.renameTo( toPage ) ) {
            LOG.warn( "Failed to rename page file {} to {}", fromPage, toPage );
            throw new ProviderException( "Could not rename page '" + from + "' to '" + to + "'" );
        }

        // Also move the properties file; if it cannot follow, put the page back so the move fails whole.
        final File fromProps = new File( getPageDirectory(), mangleName( from ) + PROP_EXT );
        final File toProps = new File( getPageDirectory(), mangleName( to ) + PROP_EXT );
        if( fromProps.exists() && !fromProps.renameTo( toProps ) ) {
            LOG.warn( "Failed to rename properties file {} to {}", fromProps, toProps );
            putBack( toPage, fromPage );
            throw new ProviderException( "Could not move the properties of page '" + from + "' to '" + to + "'" );
        }
    }

    /** Undoes a page-file rename after a later step of the move failed; logs when even that cannot be done. */
    static void putBack( final File moved, final File original ) {
        if( !moved.renameTo( original ) ) {
            LOG.error( "A failed move left page file {} in place of {}; move it back by hand", moved, original );
        }
    }

}
