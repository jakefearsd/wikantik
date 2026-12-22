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

import com.wikantik.InternalWikiException;
import com.wikantik.api.core.Page;
import com.wikantik.util.AtomicFileWriter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Properties;
import java.util.function.UnaryOperator;

/**
 * Owns the version-property files of {@link VersioningFileProvider} and the cache in front of them.
 *
 * <p>On-disk layout (all paths relative to the provider's page directory, {@code <name>} being the
 * mangled page name):
 * <pre>
 *   &lt;name&gt;.txt|.md            the live (latest) page text, owned by the superclass
 *   &lt;name&gt;.properties         "heritage" properties written by FileSystemProvider before the page came
 *                              under versioning; read only, to seed version 1's author
 *   OLD/&lt;name&gt;/N.txt          archived text of version N (always {@code .txt}, see PageVersionArchive)
 *   OLD/&lt;name&gt;/page.properties  one file per page holding every version's metadata as
 *                              N.author, N.changenote, N.markup.syntax, N.ha.epoch and custom keys
 * </pre>
 * The latest version number is not stored: it is the highest N that has an {@code N.author} key.
 *
 * <p>This class does no locking. The provider's read-write lock serialises callers; the cache is keyed by page
 * name (heritage entries by {@code heritage:<name>}) and validated against the file's last-modified time.
 */
final class PageVersionProperties {

    private static final Logger LOG = LogManager.getLogger( VersioningFileProvider.class );

    private final String pageDirectory;
    private final UnaryOperator<String> mangler;
    private final PropertyCacheStrategy cache;

    PageVersionProperties( final String pageDirectory, final UnaryOperator<String> mangler, final PropertyCacheStrategy cache ) {
        this.pageDirectory = pageDirectory;
        this.mangler = mangler;
        this.cache = cache;
    }

    /**
     * Picks the cache strategy from the configured size: negative disables caching, zero keeps a single entry,
     * positive is an LRU of that size (whose statistics are published to the meter registry, best effort).
     */
    static PropertyCacheStrategy createCache( final int cacheSize ) {
        if ( cacheSize < 0 ) {
            LOG.info( "Property caching disabled" );
            return new NoOpPropertyCache();
        } else if ( cacheSize == 0 ) {
            LOG.info( "Using single-entry property cache" );
            return new SingleEntryPropertyCache();
        }
        final LruPropertyCache lruCache = new LruPropertyCache( cacheSize );
        LOG.info( "Using LRU property cache with size {}", cacheSize );
        // Publish Caffeine cache size/hits/misses/evictions. Same pattern as
        // FrontmatterMetadataCache (registered at its construction site in
        // WikiEngine). Best-effort — wrapped to swallow any classloader /
        // observability hiccup so a metrics failure can't block the provider.
        try {
            final io.micrometer.core.instrument.MeterRegistry meterReg =
                com.wikantik.api.observability.MeterRegistryHolder.get();
            if ( meterReg != null ) {
                com.wikantik.observability.CaffeineCacheMetricsBridge
                    .register( meterReg, "page_properties", lruCache.cache() );
            }
        } catch ( final Throwable t ) {
            LOG.warn( "LruPropertyCache metric registration failed: {}", t.getMessage(), t );
        }
        return lruCache;
    }

    /** The directory under OLD/ where the archived versions and {@code page.properties} of {@code page} live. */
    File oldPageDir( final String page ) {
        if( page == null ) {
            throw new InternalWikiException( "Page may NOT be null in the provider!" );
        }
        return new File( new File( pageDirectory, VersioningFileProvider.PAGEDIR ), mangler.apply( page ) );
    }

    /** The highest version number that has an author entry in {@code props}, or -1. */
    static int latestVersionIn( final Properties props ) {
        int version = -1;
        for( final Object propertyKey : props.keySet() ) {
            final String key = ( String )propertyKey;
            if( key.endsWith( ".author" ) ) {
                final int cutpoint = key.indexOf( '.' );
                if( cutpoint > 0 ) {
                    final String pageNum = key.substring( 0, cutpoint );
                    try {
                        final int res = Integer.parseInt( pageNum );
                        if( res > version ) {
                            version = res;
                        }
                    } catch( final NumberFormatException e ) {
                        LOG.debug( "skipping non-numeric version key '{}' while computing latest version", pageNum );
                    }
                }
            }
        }

        return version;
    }

    /**
     *  Goes through the repository and decides which version is the newest one in that directory.
     *
     *  @return Latest version number in the repository, or -1, if there is no page in the repository.
     */
    int latestVersion( final String page ) {
        try {
            return latestVersionIn( read( page ) );
        } catch( final IOException e ) {
            LOG.error( "Unable to figure out latest version - dying...", e );
        }
        return -1;
    }

    /**
     * Reads the page's {@code page.properties} (through the cache), or an empty object if there is none.
     * The result is the cached instance, not a copy: the provider edits it in place under its write lock
     * before {@link #write}, and readers must not modify it.  An unreadable file reads as empty (logged).
     */
    Properties read( final String page ) throws IOException {
        final File propertyFile = new File( oldPageDir( page ), VersioningFileProvider.PROPERTYFILE );
        if( propertyFile.exists() ) {
            final long lastModified = propertyFile.lastModified();
            return cache.get( page, lastModified, () -> load( propertyFile ) );
        }

        return new Properties(); // Returns an empty object
    }

    /**
     *  Atomically writes the page properties back to the file system and refreshes the cache.
     *  Note that it WILL overwrite any previous properties.
     */
    void write( final String page, final Properties properties ) throws IOException {
        final File propertyFile = new File( oldPageDir( page ), VersioningFileProvider.PROPERTYFILE );
        AtomicFileWriter.write( propertyFile.toPath(),
                                out -> properties.store( out, " JSPWiki page properties for "+page+". DO NOT MODIFY!" ) );

        // Update cache with the new properties
        cache.put( page, properties, propertyFile.lastModified() );
    }

    /** Drops the cached properties of {@code page} (used when its files are moved). */
    void invalidate( final String page ) {
        cache.invalidate( page );
    }

    /**
     * Support for migration of simple properties created by the FileSystemProvider when coming under Versioning
     * management. Simulates an initial version: the heritage {@code author} becomes {@code 1.author}.
     */
    Properties readHeritage( final String page ) throws IOException {
        final File propertyFile = new File( pageDirectory, mangler.apply( page ) + FileSystemProvider.PROP_EXT );
        if ( propertyFile.exists() ) {
            final long lastModified = propertyFile.lastModified();
            // Use a special cache key prefix to distinguish heritage properties from regular versioned properties
            final String cacheKey = "heritage:" + page;
            return cache.get( cacheKey, lastModified, () -> loadHeritage( propertyFile ) );
        }

        return new Properties(); // Returns an empty object
    }

    /** Loads properties from a file; an unreadable file yields an empty object (logged). Cache loader. */
    private static Properties load( final File propertyFile ) {
        try( InputStream in = new BufferedInputStream( Files.newInputStream( propertyFile.toPath() ) ) ) {
            final Properties props = new Properties();
            props.load( in );
            return props;
        } catch( final IOException e ) {
            LOG.error( "Failed to load properties from {}", propertyFile.getAbsolutePath(), e );
            return new Properties();
        }
    }

    /** Loads heritage properties and transforms them for versioning compatibility. */
    private static Properties loadHeritage( final File propertyFile ) {
        try( InputStream in = new BufferedInputStream( Files.newInputStream( propertyFile.toPath() ) ) ) {
            final Properties props = new Properties();
            props.load( in );

            final String originalAuthor = props.getProperty( Page.AUTHOR );
            if ( originalAuthor != null && !originalAuthor.isEmpty() ) {
                // simulate original author as if already versioned
                props.setProperty( "1.author", originalAuthor );
            }

            return props;
        } catch( final IOException e ) {
            LOG.error( "Failed to load heritage properties from {}", propertyFile.getAbsolutePath(), e );
            return new Properties();
        }
    }
}
