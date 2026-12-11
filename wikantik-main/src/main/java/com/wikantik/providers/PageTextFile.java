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
import com.wikantik.util.AtomicFileWriter;
import com.wikantik.util.FileUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

/**
 * Reads and writes the text of one page file for {@link AbstractFileProvider}. Split out of the provider
 * so its two I/O primitives sit apart from the template-method skeleton.
 *
 * <p>Invariant: a read never throws (a missing, unreadable or failing file gives {@code null} and a log
 * line); a write is atomic ({@link AtomicFileWriter}) and a failure surfaces as a {@link ProviderException}.
 */
final class PageTextFile {

    // Same logger name as the provider: log lines moved here keep their source category.
    private static final Logger LOG = LogManager.getLogger( AbstractFileProvider.class );

    private PageTextFile() {
    }

    /**
     * The file's text, or {@code null} when the page has no file. A file that exists but cannot be read is an error, not
     * a missing page: a null there would let a later save replace text nobody could read (BH-A1).
     *
     * @throws ProviderException the file exists but cannot be read
     */
    static String read( final File pagedata, final String page, final String encoding ) throws ProviderException {
        if( !pagedata.exists() ) {
            // This is okay.
            LOG.info( "New page '{}'", page );
            return null;
        }
        if( !pagedata.canRead() ) {
            LOG.warn( "Failed to read page '{}' from '{}', possibly a permissions problem", page, pagedata.getAbsolutePath() );
            throw new ProviderException( "I cannot read page '" + page + "'." );
        }
        try( InputStream in = new BufferedInputStream( Files.newInputStream( pagedata.toPath() ) ) ) {
            return FileUtil.readContents( in, encoding );
        } catch( final IOException e ) {
            LOG.error( "Failed to read page '{}' from '{}': {}", page, pagedata.getAbsolutePath(), e.getMessage(), e );
            throw new ProviderException( "I/O error reading page '" + page + "': " + e.getMessage(), e );
        }
    }

    /**
     * If the page's markup syntax says markdown but its existing file is {@code .txt}, renames it to {@code mdFile}
     * (guarded) and says so. Returns true only when the rename happened, so the caller then writes to {@code mdFile}.
     */
    static boolean migrateToMarkdown( final File file, final File mdFile, final Page page ) throws ProviderException {
        final String syntax = page.getAttribute( Page.MARKUP_SYNTAX );
        if( !"markdown".equals( syntax ) || !file.getName().endsWith( AbstractFileProvider.FILE_EXT ) ) {
            return false;
        }
        ProviderWriteGuard.check( "migrate page file " + page.getName() );
        if( file.renameTo( mdFile ) ) {
            LOG.info( "Migrated page '{}' from {} to {}", page.getName(), AbstractFileProvider.FILE_EXT, AbstractFileProvider.MARKDOWN_EXT );
            return true;
        }
        LOG.warn( "Failed to migrate page '{}' from {} to {}", page.getName(), AbstractFileProvider.FILE_EXT, AbstractFileProvider.MARKDOWN_EXT );
        return false;
    }

    /** Atomically writes {@code text} to {@code file}; the caller has already run the write guard. */
    static void write( final File file, final String page, final String text, final String encoding ) throws ProviderException {
        try {
            AtomicFileWriter.write( file.toPath(), text.getBytes( encoding ) );
        } catch( final IOException e ) {
            LOG.error( "Saving page '{}' to '{}' failed: {}", page, file.getAbsolutePath(), e.getMessage(), e );
            throw new ProviderException( "Could not save page text for '" + page + "': " + e.getMessage(), e );
        }
    }
}
