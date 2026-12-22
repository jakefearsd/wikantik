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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.search.QueryItem;
import com.wikantik.api.search.SearchResult;
import com.wikantik.search.SearchMatcher;
import com.wikantik.search.SearchResultComparator;
import com.wikantik.util.FileUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.TreeSet;
import java.util.function.UnaryOperator;

/**
 * Walks the page directory of an {@link AbstractFileProvider}: every listing of the wiki files in it, whether
 * for all pages, the pages changed since a date, a page count or a brute-force text search. Split out of the
 * provider; the provider passes its own {@code getPageInfo} hook as the {@link PageLoader}.
 *
 * <p>A file is a wiki page file only if it passes {@link AbstractFileProvider.WikiFileFilter};
 * a page name is the file name minus its {@code .md}/{@code .txt} extension, then unmangled; the
 * listing is never cached and is a plain directory listing, so a page that has both an {@code .md} and a
 * {@code .txt} file is counted and listed once per file. A scanner holds no state beyond its two constructor
 * arguments and takes no lock.
 */
final class PageDirectoryScanner {

    // Same logger name as the provider: log lines moved here keep their source category.
    private static final Logger LOG = LogManager.getLogger( AbstractFileProvider.class );

    /** Loads one page by name; the provider's overridable {@code getPageInfo( name, LATEST_VERSION )}. */
    @FunctionalInterface
    interface PageLoader {
        Page load( String pageName ) throws ProviderException;
    }

    private final String pageDirectory;
    private final UnaryOperator< String > unmangler;

    PageDirectoryScanner( final String pageDirectory, final UnaryOperator< String > unmangler ) {
        this.pageDirectory = pageDirectory;
        this.unmangler = unmangler;
    }

    /** Creates the page directory if missing; refuses one that is a file or is not writable. */
    static void ensureUsableDirectory( final File f ) throws IOException {
        if( !f.exists() ) {
            if( !f.mkdirs() ) {
                throw new IOException( "Failed to create page directory " + f.getAbsolutePath() + " , please check property " + AbstractFileProvider.PROP_PAGEDIR );
            }
        } else {
            if( !f.isDirectory() ) {
                throw new IOException( "Page directory is not a directory: " + f.getAbsolutePath() );
            }
            if( !f.canWrite() ) {
                throw new IOException( "Page directory is not writable: " + f.getAbsolutePath() );
            }
        }
    }

    private File[] wikiFiles() {
        return new File( pageDirectory ).listFiles( new AbstractFileProvider.WikiFileFilter() );
    }

    /** The file name minus its {@code .md} (preferred) or {@code .txt} extension, as stored on disk (mangled). */
    private static String baseName( final String filename ) {
        final int cutpoint;
        if( filename.endsWith( AbstractFileProvider.MARKDOWN_EXT ) ) {
            cutpoint = filename.lastIndexOf( AbstractFileProvider.MARKDOWN_EXT );
        } else {
            cutpoint = filename.lastIndexOf( AbstractFileProvider.FILE_EXT );
        }
        return filename.substring( 0, cutpoint );
    }

    /** The number of wiki files (not distinct pages) in the page directory; 0 when the directory is missing. */
    int count() {
        final File[] wikipages = wikiFiles();
        return wikipages != null ? wikipages.length : 0;
    }

    /**
     * All pages; a missing page directory is a {@link ProviderException}, a page that vanished is skipped. A loader
     * that throws aborts the listing (unlike {@link #changedSince}, which logs it and goes on).
     */
    Collection< Page > all( final PageLoader loader ) throws ProviderException {
        final var set = new ArrayList< Page >();
        final File[] wikipages = wikiFiles();

        if( wikipages == null ) {
            LOG.error("Wikipages directory '{}' does not exist! Please check {} in wikantik.properties.", pageDirectory, AbstractFileProvider.PROP_PAGEDIR);
            throw new ProviderException( "Page directory does not exist" );
        }

        for( final File wikipage : wikipages ) {
            final String wikiname = wikipage.getName();

            final Page page = loader.load( unmangler.apply( baseName( wikiname ) ) );
            if( page == null ) {
                // This should not really happen.
                // Skipped rather than failing the whole listing.
                LOG.error( "Page {} was found in directory listing, but could not be located individually.", wikiname );
                continue;
            }

            set.add( page );
        }

        return set;
    }

    /** Pages whose file was modified at or after {@code date}; a {@code null} or epoch date means all pages. */
    Collection< Page > changedSince( final Date date, final PageLoader loader ) {
        final var set = new ArrayList< Page >();
        final File[] wikipages = wikiFiles();

        if( wikipages == null ) {
            LOG.error( "Wikipages directory '{}' does not exist! Please check {} in wikantik.properties.", pageDirectory, AbstractFileProvider.PROP_PAGEDIR );
            return set;
        }

        final long sinceMillis = ( date == null ) ? 0L : date.getTime();

        for( final File wikipage : wikipages ) {
            // Skip files not modified since the cutoff date
            if( sinceMillis > 0L && wikipage.lastModified() < sinceMillis ) {
                continue;
            }

            final String wikiname = wikipage.getName();

            try {
                final Page page = loader.load( unmangler.apply( baseName( wikiname ) ) );
                if( page == null ) {
                    LOG.error( "Page {} was found in directory listing, but could not be located individually.", wikiname );
                    continue;
                }

                set.add( page );
            } catch( final ProviderException e ) {
                LOG.error( "Error getting page info for {}", wikiname, e );
            }
        }

        return set;
    }

    /** Brute-force full-text search over every wiki file, ordered by {@link SearchResultComparator}. */
    Collection< SearchResult > search( final QueryItem[] query, final Engine engine, final String encoding ) {
        final var res = new TreeSet<>( new SearchResultComparator() );
        final SearchMatcher matcher = new SearchMatcher( engine, query );
        final File[] wikipages = wikiFiles();

        if( wikipages != null ) {
            for( final File wikipage : wikipages ) {
                final String filename = wikipage.getName();
                final String wikiname = unmangler.apply( baseName( filename ) );
                try( InputStream input = new BufferedInputStream( Files.newInputStream( wikipage.toPath() ) ) ) {
                    final String pagetext = FileUtil.readContents( input, encoding );
                    final SearchResult comparison = matcher.matchPageContent( wikiname, pagetext );
                    if( comparison != null ) {
                        res.add( comparison );
                    }
                } catch( final IOException e ) {
                    LOG.error( "Failed to read {}", filename, e );
                }
            }
        }

        return res;
    }

    /** Loader that asks a provider for the latest version of each page. */
    static PageLoader latestVersionOf( final PageProvider provider ) {
        return name -> provider.getPageInfo( name, PageProvider.LATEST_VERSION );
    }
}
