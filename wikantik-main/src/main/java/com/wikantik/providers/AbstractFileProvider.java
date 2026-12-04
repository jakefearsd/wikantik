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

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.search.QueryItem;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.spi.Wiki;
import com.wikantik.search.SearchMatcher;
import com.wikantik.search.SearchResultComparator;
import com.wikantik.util.AtomicFileWriter;
import com.wikantik.util.FileUtil;
import com.wikantik.util.TextUtil;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;


/**
 *  Abstract base for file-system-backed {@link PageProvider} implementations.
 *
 *  <h2>Template Method Pattern</h2>
 *
 *  <p>This class implements the <em>Template Method</em> pattern (GoF).  It provides the
 *  invariant skeleton for page I/O while allowing concrete subclasses to customise
 *  metadata handling, versioning, and deletion behaviour by overriding a small set of
 *  <em>hook methods</em>.</p>
 *
 *  <h3>Template methods (the skeleton -- subclasses typically do NOT override these)</h3>
 *  <ul>
 *    <li>{@link #initialize(Engine, Properties)} -- sets up the page directory, encoding,
 *        and property limits.  Subclasses may call {@code super.initialize()} and then
 *        perform additional setup (e.g.&nbsp;{@code VersioningFileProvider} creates the
 *        {@code OLD/} directory).</li>
 *    <li>{@link #findPage(String)} -- resolves a page name to a {@code File} on disk,
 *        checking {@code .md} before {@code .txt} and caching the result.</li>
 *    <li>{@link #getPageText(String, int)} -- reads raw page content from the file returned
 *        by {@code findPage()}.  The base implementation ignores the version parameter and
 *        always reads the current file.</li>
 *    <li>{@link #getAllPages()} -- lists every wiki file in the page directory, delegates to
 *        {@link #getPageInfo(String, int)} (a hook) for each file to build the metadata.</li>
 *    <li>{@link #putPageText(Page, String)} -- writes raw page content to disk.  Subclasses
 *        extend this to persist additional metadata (properties files, version archives).</li>
 *    <li>{@link #findPages(QueryItem[])} -- full-text search across all page files.</li>
 *  </ul>
 *
 *  <h3>Hook methods (subclasses override these to customise behaviour)</h3>
 *  <ul>
 *    <li>{@link #getPageInfo(String, int)} -- returns a {@link Page} with metadata.
 *        The base implementation creates a bare {@code Page} with only a last-modified date.
 *        {@code FileSystemProvider} adds author/changenote from a {@code .properties} file;
 *        {@code VersioningFileProvider} adds per-version author, changenote, and version
 *        number from a versioned properties store.</li>
 *    <li>{@link #putPageText(Page, String)} -- the base implementation writes the text;
 *        {@code FileSystemProvider} calls {@code super} then persists page properties;
 *        {@code VersioningFileProvider} archives the previous version before calling
 *        {@code super} and then writes versioned properties.</li>
 *    <li>{@link #getVersionHistory(String)} -- returns a list of all page versions.
 *        The base implementation returns a single-element list (no versioning);
 *        {@code VersioningFileProvider} returns the full history.</li>
 *    <li>{@link #deleteVersion(String, int)} -- deletes a single version.
 *        The base implementation simply deletes the current file when
 *        {@code LATEST_VERSION} is requested; {@code VersioningFileProvider} handles
 *        promotion of the previous version and property cleanup.</li>
 *    <li>{@link #deletePage(String)} -- deletes a page entirely.
 *        The base implementation removes the page file; subclasses call {@code super}
 *        and then clean up properties files and version directories.</li>
 *    <li>{@link #pageExists(String, int)} -- version-aware existence check.
 *        The base implementation ignores the version; {@code VersioningFileProvider}
 *        checks the {@code OLD/} directory for historical versions.</li>
 *    <li>{@link #movePage(String, String)} -- renames a page.  Not implemented here;
 *        each subclass handles the rename of its own metadata/version artifacts.</li>
 *  </ul>
 *
 *  <h3>Typical call flow for a page save</h3>
 *  <ol>
 *    <li>Caller invokes {@link #putPageText(Page, String)} on the concrete provider.</li>
 *    <li>Subclass performs pre-save work (e.g.&nbsp;archiving the old version in
 *        {@code VersioningFileProvider}).</li>
 *    <li>Subclass calls {@code super.putPageText()} which writes raw text to disk.</li>
 *    <li>Subclass performs post-save work (e.g.&nbsp;writing metadata properties).</li>
 *  </ol>
 *
 *  <h3>Typical call flow for a page read</h3>
 *  <ol>
 *    <li>Caller invokes {@link #getPageInfo(String, int)} on the concrete provider.</li>
 *    <li>Subclass calls {@code super.getPageInfo()} which locates the file via
 *        {@code findPage()} and returns a bare {@code Page} with last-modified date.</li>
 *    <li>Subclass enriches the {@code Page} with author, changenote, and version metadata
 *        from its own properties store.</li>
 *  </ol>
 *
 *  <h3>Creating a new file-based provider</h3>
 *  <p>To create a new provider, extend this class and override the hook methods listed above.
 *  At a minimum you will want to override {@link #getPageInfo(String, int)} and
 *  {@link #putPageText(Page, String)} to handle your metadata format.  Call through to
 *  {@code super} for the file I/O skeleton.</p>
 *
 *  <P>
 *  All files have ".txt" appended to make life easier for those who insist on using Windows
 *  or other software which makes assumptions on the files contents based on its name.
 *
 *  @since 2.1.21.
 */
public abstract class AbstractFileProvider implements PageProvider {

    private static final Logger LOG = LogManager.getLogger(AbstractFileProvider.class);
    private String pageDirectory = "/tmp/";
    protected String encoding;

    protected Engine engine;

    public static final String PROP_CUSTOMPROP_MAXLIMIT = "custom.pageproperty.max.allowed";
    public static final String PROP_CUSTOMPROP_MAXKEYLENGTH = "custom.pageproperty.key.length";
    public static final String PROP_CUSTOMPROP_MAXVALUELENGTH = "custom.pageproperty.value.length";

    public static final int DEFAULT_MAX_PROPLIMIT = 200;
    public static final int DEFAULT_MAX_PROPKEYLENGTH = 255;
    public static final int DEFAULT_MAX_PROPVALUELENGTH = 4096;

    // Per-instance (NOT static): several Engine instances can share one JVM (e.g. tests,
    // or multiple wikis in one container), each initialize()d from its own Properties.
    // A static here would let the last-initialized instance's limit silently win for
    // every other instance (SpotBugs ST_WRITE_TO_STATIC_FROM_INSTANCE_METHOD).

    /** This parameter limits the number of custom page properties allowed on a page */
    private int maxPropLimit = DEFAULT_MAX_PROPLIMIT;

    /**
     * This number limits the length of a custom page property key length. The default value here designed with future JDBC providers in mind.
     */
    private int maxPropKeyLength = DEFAULT_MAX_PROPKEYLENGTH;

    /**
     * This number limits the length of a custom page property value length. The default value here designed with future JDBC providers in mind.
     */
    private int maxPropValueLength = DEFAULT_MAX_PROPVALUELENGTH;

    /** Name of the property that defines where page directories are. */
    public static final String PROP_PAGEDIR = "wikantik.fileSystemProvider.pageDir";

    /**
     *  Legacy wiki-syntax files use this extension.
     */
    public static final String FILE_EXT = ".txt";

    /**
     *  Markdown files should have this extension to be recognized as Markdown syntax files.
     */
    public static final String MARKDOWN_EXT = ".md";

    /** The default encoding. */
    public static final String DEFAULT_ENCODING = StandardCharsets.ISO_8859_1.toString();

    /**
     * Cache for page file extensions to avoid redundant filesystem existence checks.
     * Maps page name to file extension (".md" or ".txt").
     * This significantly reduces disk I/O as findPage() is called frequently.
     */
    private final ConcurrentHashMap<String, String> fileExtensionCache = new ConcurrentHashMap<>();

    /**
     *  {@inheritDoc}
     *  @throws FileNotFoundException If the specified page directory does not exist.
     *  @throws IOException In case the specified page directory is a file, not a directory.
     *  @implNote <b>Template method (skeleton).</b> Sets up the page directory, encoding, and
     *  custom-property limits.  Subclasses that override this method <em>must</em> call
     *  {@code super.initialize()} first so the base directory and encoding are ready before
     *  any subclass-specific setup runs.
     */
    @Override
    public void initialize( final Engine engine, final Properties properties ) throws NoRequiredPropertyException, IOException, FileNotFoundException {
        LOG.debug( "Initing FileSystemProvider" );
        pageDirectory = TextUtil.getCanonicalFilePathProperty( properties, PROP_PAGEDIR,
                                                          System.getProperty( "user.home" ) + File.separator + "wikantik-files" );

        final File f = new File( pageDirectory );

        if( !f.exists() ) {
            if( !f.mkdirs() ) {
                throw new IOException( "Failed to create page directory " + f.getAbsolutePath() + " , please check property " + PROP_PAGEDIR );
            }
        } else {
            if( !f.isDirectory() ) {
                throw new IOException( "Page directory is not a directory: " + f.getAbsolutePath() );
            }
            if( !f.canWrite() ) {
                throw new IOException( "Page directory is not writable: " + f.getAbsolutePath() );
            }
        }

        this.engine = engine;
        encoding = properties.getProperty( Engine.PROP_ENCODING, DEFAULT_ENCODING );
        maxPropLimit = TextUtil.getIntegerProperty( properties, PROP_CUSTOMPROP_MAXLIMIT, DEFAULT_MAX_PROPLIMIT );
        maxPropKeyLength = TextUtil.getIntegerProperty( properties, PROP_CUSTOMPROP_MAXKEYLENGTH, DEFAULT_MAX_PROPKEYLENGTH );
        maxPropValueLength = TextUtil.getIntegerProperty( properties, PROP_CUSTOMPROP_MAXVALUELENGTH, DEFAULT_MAX_PROPVALUELENGTH );

        LOG.info( "Wikipages are read from '{}'", pageDirectory );
    }


    String getPageDirectory()
    {
        return pageDirectory;
    }

    /**
     *  This makes sure that the queried page name is still readable by the file system.  For example, all XML entities
     *  and slashes are encoded with the percent notation.
     *
     *  @param pagename The name to mangle
     *  @return The mangled name.
     */
    protected String mangleName( String pagename ) {
        pagename = TextUtil.urlEncode( pagename, encoding );
        pagename = TextUtil.replaceString( pagename, "/", "%2F" );

        //  Names which start with a dot must be escaped to prevent problems. Since we use URL encoding, this is invisible in our unescaping.
        if( pagename.startsWith( "." ) ) {
            pagename = "%2E" + pagename.substring( 1 );
        }

        return pagename;
    }

    /**
     *  This makes the reverse of mangleName.
     *
     *  @param filename The filename to unmangle
     *  @return The unmangled name.
     */
    String unmangleName( final String filename ) {
        return TextUtil.urlDecode( filename, encoding );
    }

    /** Lease mode: flags a latest version written by a former active container. Advisory; the default does nothing. */
    void checkStaleWrite( final String pageName ) {
        // only the versioning provider records epochs
    }

    /**
     *  Finds a Wiki page from the page repository. Checks for both .md (Markdown) and .txt (Wiki) extensions,
     *  with .md taking precedence if both exist.
     *  <p>
     *  Uses an internal cache to avoid redundant filesystem existence checks, which significantly
     *  improves performance for frequently accessed pages.
     *
     *  @implNote <b>Template method (skeleton).</b> Used internally by the template methods
     *  {@code getPageText}, {@code putPageText}, {@code getAllPages}, and {@code findPages} to
     *  resolve a logical page name to a physical {@code File}.  Subclasses generally do not
     *  need to override this; they rely on it as infrastructure.
     *
     *  @param page The name of the page.
     *  @return A File to the page. Returns the file even if it doesn't exist (for creation purposes).
     */
    protected File findPage( final String page ) {
        final String mangledName = mangleName( page );

        // Check cache first to avoid filesystem calls
        final String cachedExtension = fileExtensionCache.get( page );
        if( cachedExtension != null ) {
            return new File( pageDirectory, mangledName + cachedExtension );
        }

        // Cache miss - check filesystem and cache result
        final File mdFile = new File( pageDirectory, mangledName + MARKDOWN_EXT );
        if( mdFile.exists() ) {
            fileExtensionCache.put( page, MARKDOWN_EXT );
            return mdFile;
        }

        // Check if .txt file exists - only cache if it does
        final File txtFile = new File( pageDirectory, mangledName + FILE_EXT );
        if( txtFile.exists() ) {
            fileExtensionCache.put( page, FILE_EXT );
        }

        // Fall back to .txt extension (traditional wiki syntax)
        return txtFile;
    }

    /**
     *  Determines the file extension for a given page based on which file exists.
     *  <p>
     *  Uses an internal cache to avoid redundant filesystem existence checks.
     *  Markdown (.md) is preferred and is the default for new pages.
     *
     *  @param page The name of the page.
     *  @return The file extension (".md" or ".txt"), or ".md" if neither exists (default for new pages).
     */
    protected String getPageFileExtension( final String page ) {
        // Check cache first
        final String cachedExtension = fileExtensionCache.get( page );
        if( cachedExtension != null ) {
            return cachedExtension;
        }

        // Cache miss - check filesystem
        final String mangledName = mangleName( page );
        final File mdFile = new File( pageDirectory, mangledName + MARKDOWN_EXT );

        if( mdFile.exists() ) {
            fileExtensionCache.put( page, MARKDOWN_EXT );
            return MARKDOWN_EXT;
        }

        // Check if .txt file exists - only cache if it does
        final File txtFile = new File( pageDirectory, mangledName + FILE_EXT );
        if( txtFile.exists() ) {
            fileExtensionCache.put( page, FILE_EXT );
            return FILE_EXT;
        }

        // Default to Markdown for new pages
        return MARKDOWN_EXT;
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public boolean pageExists( final String page ) {
        return findPage( page ).exists();
    }

    /**
     *  {@inheritDoc}
     *
     *  @implNote <b>Hook method.</b> The base implementation ignores the version parameter
     *  and simply checks whether the current page file exists.
     *  {@code VersioningFileProvider} overrides this to check the {@code OLD/} directory
     *  for historical versions.
     */
    @Override
    public boolean pageExists( final String page, final int version ) {
        return pageExists( page );
    }

    /**
     *  This implementation just returns the current version, as filesystem does not provide versioning information for now.
     *
     *  @implNote <b>Template method (skeleton).</b> Reads the current page file via {@link #findPage(String)}.
     *  The {@code version} parameter is ignored at this level.  {@code VersioningFileProvider}
     *  overrides this to read historical versions from the {@code OLD/} directory, delegating
     *  back to {@code super} for the latest version.
     *
     *  {@inheritDoc}
     */
    @Override
    public String getPageText( final String page, final int version ) throws ProviderException {
        return getPageText( page );
    }

    /**
     *  Read the text directly from the correct file.
     *  Uses BufferedInputStream for improved I/O performance.
     */
    private String getPageText( final String page ) {
        String result  = null;
        final File pagedata = findPage( page );
        if( pagedata.exists() ) {
            if( pagedata.canRead() ) {
                try( InputStream in = new BufferedInputStream( Files.newInputStream( pagedata.toPath() ) ) ) {
                    result = FileUtil.readContents( in, encoding );
                } catch( final IOException e ) {
                    LOG.error( "Failed to read", e );
                }
            } else {
                LOG.warn( "Failed to read page '{}' from '{}', possibly a permissions problem", page, pagedata.getAbsolutePath() );
            }
        } else {
            // This is okay.
            LOG.info( "New page '{}'", page );
        }

        return result;
    }

    /**
     *  {@inheritDoc}
     *
     *  @implNote <b>Hook method.</b> Writes raw page text to disk.  Subclasses override this
     *  to add metadata persistence: {@code FileSystemProvider} calls {@code super.putPageText()}
     *  then writes a {@code .properties} file; {@code VersioningFileProvider} archives the
     *  previous version first, calls {@code super.putPageText()} to write the new content,
     *  then records versioned metadata.  Overriding methods should always call
     *  {@code super.putPageText()} to perform the actual file write.
     */
    @Override
    public void putPageText( final Page page, final String text ) throws ProviderException {
        // Reuse the existing file if the page already exists, otherwise default to Markdown.
        File file = findPage( page.getName() );
        if( !file.exists() ) {
            file = new File( pageDirectory, mangleName( page.getName() ) + MARKDOWN_EXT );
        } else {
            // If markup syntax indicates markdown but file is .txt, migrate to .md
            final String syntax = page.getAttribute( Page.MARKUP_SYNTAX );
            if( "markdown".equals( syntax ) && file.getName().endsWith( FILE_EXT ) ) {
                ProviderWriteGuard.check( "migrate page file " + page.getName() );
                final File mdFile = new File( pageDirectory, mangleName( page.getName() ) + MARKDOWN_EXT );
                if( file.renameTo( mdFile ) ) {
                    LOG.info( "Migrated page '{}' from {} to {}", page.getName(), FILE_EXT, MARKDOWN_EXT );
                    file = mdFile;
                    fileExtensionCache.put( page.getName(), MARKDOWN_EXT );
                } else {
                    LOG.warn( "Failed to migrate page '{}' from {} to {}", page.getName(), FILE_EXT, MARKDOWN_EXT );
                }
            }
        }

        ProviderWriteGuard.check( "write page file " + page.getName() );
        try {
            AtomicFileWriter.write( file.toPath(), text.getBytes( encoding ) );
        } catch( final IOException e ) {
            LOG.error( "Saving page '{}' to '{}' failed: {}", page.getName(), file.getAbsolutePath(), e.getMessage(), e );
            throw new ProviderException( "Could not save page text for '" + page.getName() + "': " + e.getMessage(), e );
        }

        // Update cache with the extension used for this page
        final String actualExtension = file.getName().endsWith( MARKDOWN_EXT ) ? MARKDOWN_EXT : FILE_EXT;
        fileExtensionCache.put( page.getName(), actualExtension );
    }

    /**
     *  {@inheritDoc}
     *
     *  @implNote <b>Template method (skeleton).</b> Scans the page directory for wiki files
     *  and delegates to {@link #getPageInfo(String, int)} (a hook) for each file to build
     *  the metadata-enriched {@link Page} objects.  {@code VersioningFileProvider} overrides
     *  this to re-fetch each page with full version information.
     */
    @Override
    public Collection< Page > getAllPages()  throws ProviderException {
        LOG.debug("Getting all pages...");
        final var set = new ArrayList< Page >();
        final File wikipagedir = new File( pageDirectory );
        final File[] wikipages = wikipagedir.listFiles( new WikiFileFilter() );

        if( wikipages == null ) {
            LOG.error("Wikipages directory '{}' does not exist! Please check {} in wikantik.properties.", pageDirectory, PROP_PAGEDIR);
            throw new ProviderException( "Page directory does not exist" );
        }

        for( final File wikipage : wikipages ) {
            final String wikiname = wikipage.getName();

            // Determine the extension and extract the base name
            int cutpoint;
            if( wikiname.endsWith( MARKDOWN_EXT ) ) {
                cutpoint = wikiname.lastIndexOf( MARKDOWN_EXT );
            } else {
                cutpoint = wikiname.lastIndexOf( FILE_EXT );
            }

            final Page page = getPageInfo( unmangleName( wikiname.substring( 0, cutpoint ) ), PageProvider.LATEST_VERSION );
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

    /**
     *  Returns all pages that have been modified since the given date.
     *  When the date is {@code null} or represents epoch (time 0), this
     *  behaves identically to {@link #getAllPages()}.
     *
     *  @param date {@inheritDoc}
     *  @return {@inheritDoc}
     */
    @Override
    public Collection< Page > getAllChangedSince( final Date date ) {
        LOG.debug( "Getting all pages changed since {}", date );
        final var set = new ArrayList< Page >();
        final File wikipagedir = new File( pageDirectory );
        final File[] wikipages = wikipagedir.listFiles( new WikiFileFilter() );

        if( wikipages == null ) {
            LOG.error( "Wikipages directory '{}' does not exist! Please check {} in wikantik.properties.", pageDirectory, PROP_PAGEDIR );
            return set;
        }

        final long sinceMillis = ( date == null ) ? 0L : date.getTime();

        for( final File wikipage : wikipages ) {
            // Skip files not modified since the cutoff date
            if( sinceMillis > 0L && wikipage.lastModified() < sinceMillis ) {
                continue;
            }

            final String wikiname = wikipage.getName();

            // Determine the extension and extract the base name
            int cutpoint;
            if( wikiname.endsWith( MARKDOWN_EXT ) ) {
                cutpoint = wikiname.lastIndexOf( MARKDOWN_EXT );
            } else {
                cutpoint = wikiname.lastIndexOf( FILE_EXT );
            }

            try {
                final Page page = getPageInfo( unmangleName( wikiname.substring( 0, cutpoint ) ), PageProvider.LATEST_VERSION );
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

    /**
     *  {@inheritDoc}
     */
    @Override
    public int getPageCount() {
        final File wikipagedir = new File( pageDirectory );
        final File[] wikipages = wikipagedir.listFiles( new WikiFileFilter() );
        return wikipages != null ? wikipages.length : 0;
    }

    /**
     * Iterates through all WikiPages, matches them against the given query, and returns a Collection of SearchResult objects.
     *
     * @implNote <b>Template method (skeleton).</b> Performs a brute-force full-text search over
     * all wiki files in the page directory.  This method is not typically overridden by subclasses.
     *
     * {@inheritDoc}
     */
    @Override
    public Collection< SearchResult > findPages( final QueryItem[] query ) {
        final File wikipagedir = new File( pageDirectory );
        final var res = new TreeSet<>( new SearchResultComparator() );
        final SearchMatcher matcher = new SearchMatcher( engine, query );
        final File[] wikipages = wikipagedir.listFiles( new WikiFileFilter() );

        if( wikipages != null ) {
            for( final File wikipage : wikipages ) {
                final String filename = wikipage.getName();

                // Determine the extension and extract the base name
                int cutpoint;
                if( filename.endsWith( MARKDOWN_EXT ) ) {
                    cutpoint = filename.lastIndexOf( MARKDOWN_EXT );
                } else {
                    cutpoint = filename.lastIndexOf( FILE_EXT );
                }

                final String wikiname = unmangleName( filename.substring( 0, cutpoint ) );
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

    /**
     *  Always returns the latest version, since FileSystemProvider
     *  does not support versioning.
     *
     *  @implNote <b>Hook method.</b> Returns a bare {@link Page} with only the last-modified
     *  date set.  Subclasses override this to enrich the page with author, changenote,
     *  version number, and other metadata from their respective property stores.
     *  {@code FileSystemProvider} reads a {@code .properties} file alongside the page;
     *  {@code VersioningFileProvider} reads versioned properties from the {@code OLD/}
     *  directory.  Both call {@code super.getPageInfo()} to obtain the base {@code Page}
     *  object and then augment it.
     *
     *  {@inheritDoc}
     */
    @Override
    public Page getPageInfo( final String page, final int version ) throws ProviderException {
        final File file = findPage( page );
        if( !file.exists() ) {
            return null;
        }

        final Page pageInfo = Wiki.contents().page( engine, page );
        pageInfo.setLastModified( new Date( file.lastModified() ) );

        return pageInfo;
    }

    /**
     *  The FileSystemProvider provides only one version.
     *
     *  @implNote <b>Hook method.</b> The base implementation returns a single-element list
     *  (no versioning support).  {@code VersioningFileProvider} overrides this to walk the
     *  {@code OLD/} directory and return the complete version history in descending order.
     *
     *  {@inheritDoc}
     */
    @Override
    public List< Page > getVersionHistory( final String page ) throws ProviderException {
        final var list = new ArrayList< Page >();
        list.add( getPageInfo( page, PageProvider.LATEST_VERSION ) );

        return list;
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
     *
     *  @implNote <b>Hook method.</b> The base implementation simply deletes the current page
     *  file when {@code LATEST_VERSION} is requested.  {@code VersioningFileProvider} overrides
     *  this to handle version-specific deletion, property cleanup, and promotion of the
     *  previous version to become the current file.
     */
    @Override
    public void deleteVersion( final String pageName, final int version ) throws ProviderException {
        if( version == WikiProvider.LATEST_VERSION ) {
            final File f = findPage( pageName );
            ProviderWriteGuard.check( "delete page file " + pageName );
            if( !f.delete() ) {
                LOG.warn( "Failed to delete page file: {}", f.getAbsolutePath() );
            }
            // Invalidate cache since the page file no longer exists
            fileExtensionCache.remove( pageName );
        }
    }

    /**
     *  {@inheritDoc}
     *
     *  @implNote <b>Hook method.</b> Deletes the page file and invalidates the extension cache.
     *  Subclasses call {@code super.deletePage()} and then clean up their own artifacts:
     *  {@code FileSystemProvider} removes the companion {@code .properties} file;
     *  {@code VersioningFileProvider} removes the version directory under {@code OLD/}.
     *
     *  @throws ProviderException when the page file exists but could not be deleted — the page
     *          manager announces {@code PAGE_DELETED} only after this returns, and its listeners
     *          retire the page's canonical_id, owners and chunks. A missing file is not an error.
     */
    @Override
    public void deletePage( final String pageName ) throws ProviderException {
        final File f = findPage( pageName );
        ProviderWriteGuard.check( "delete page file " + pageName );
        if( !f.delete() && f.exists() ) {
            throw new ProviderException( "Failed to delete page file: " + f.getAbsolutePath() );
        }
        // Invalidate cache since the page file no longer exists
        fileExtensionCache.remove( pageName );
    }

    /**
     * Set the custom properties provided into the given page.
     *
     * @since 2.10.2
     */
    protected void setCustomProperties( final Page page, final Properties properties ) {
        final Enumeration< ? > propertyNames = properties.propertyNames();
    	while( propertyNames.hasMoreElements() ) {
            final String key = ( String )propertyNames.nextElement();
            if( !Page.AUTHOR.equals( key ) && !Page.CHANGENOTE.equals( key ) && !Page.VIEWCOUNT.equals( key ) ) {
                page.setAttribute( key, properties.get( key ) );
            }
    	}
    }

    /**
     * Get custom properties using {@link #addCustomProperties(Page, Properties)}, validate them using {@link #validateCustomPageProperties(Properties)}
     * and add them to default properties provided
     *
     * @since 2.10.2
     */
    protected void getCustomProperties( final Page page, final Properties defaultProperties ) throws IOException {
        final Properties customPageProperties = addCustomProperties( page, defaultProperties );
        validateCustomPageProperties( customPageProperties );
        defaultProperties.putAll( customPageProperties );
    }

    /**
     * By default all page attributes that start with "@" are returned as custom properties.
     * This can be overwritten by custom FileSystemProviders to save additional properties.
     * CustomPageProperties are validated by {@link #validateCustomPageProperties(Properties)}
     *
     * @since 2.10.2
     * @param page the current page
     * @param props the default properties of this page
     * @return default implementation returns empty Properties.
     */
    protected Properties addCustomProperties( final Page page, final Properties props ) {
        final Properties customProperties = new Properties();
        if( page != null ) {
            final Map< String, Object > atts = page.getAttributes();
            for( final Map.Entry< String, Object > entry : atts.entrySet() ) {
                final String key = entry.getKey();
                final Object value = entry.getValue();
                if( key.startsWith( "@" ) && value != null ) {
                    customProperties.put( key, value.toString() );
                }
            }

        }
        return customProperties;
    }

    /**
     * Default validation, validates that key and value is ASCII <code>StringUtils.isAsciiPrintable()</code> and within lengths set up in wikantik-custom.properties.
     * This can be overwritten by custom FileSystemProviders to validate additional properties
     * See https://issues.apache.org/jira/browse/JSPWIKI-856
     * @since 2.10.2
     * @param customProperties the custom page properties being added
     */
    protected void validateCustomPageProperties( final Properties customProperties ) throws IOException {
    	// Default validation rules
        if( customProperties == null || customProperties.isEmpty() ) {
            return;
        }
        if( customProperties.size() > maxPropLimit ) {
            throw new IOException( "Too many custom properties. You are adding " + customProperties.size() + ", but max limit is " + maxPropLimit );
        }
        final Enumeration< ? > propertyNames = customProperties.propertyNames();
        while( propertyNames.hasMoreElements() ) {
            final String key = ( String )propertyNames.nextElement();
            final String value = ( String )customProperties.get( key );
            validateCustomProperty( key, value );
        }
    }

    /**
     * Validates a single custom-property key/value pair: ASCII-printable and within the
     * configured length limits. Split out of {@link #validateCustomPageProperties(Properties)}
     * (2026-09, complexity burn-down) so the per-entry checks don't add nesting to the
     * loop that drives that method's cognitive complexity.
     */
    private void validateCustomProperty( final String key, final String value ) throws IOException {
        if( key.length() > maxPropKeyLength ) {
            throw new IOException( "Custom property key " + key + " is too long. Max allowed length is " + maxPropKeyLength );
        }
        if( !StringUtils.isAsciiPrintable( key ) ) {
            throw new IOException( "Custom property key " + key + " is not simple ASCII!" );
        }
        if( value == null ) {
            return;
        }
        if( value.length() > maxPropValueLength ) {
            throw new IOException( "Custom property key " + key + " has value that is too long. Value=" + value + ". Max allowed length is " + maxPropValueLength );
        }
        if( !StringUtils.isAsciiPrintable( value ) ) {
            throw new IOException( "Custom property key " + key + " has value that is not simple ASCII! Value=" + value );
        }
    }

    /**
     * Test seam: overrides this instance's custom-property validation limits without
     * going through {@link #initialize(Engine, Properties)}. Package-private — visible
     * only to {@code com.wikantik.providers} tests exercising {@link #validateCustomPageProperties}.
     */
    void setCustomPropertyLimitsForTesting( final int maxPropLimit, final int maxPropKeyLength, final int maxPropValueLength ) {
        this.maxPropLimit = maxPropLimit;
        this.maxPropKeyLength = maxPropKeyLength;
        this.maxPropValueLength = maxPropValueLength;
    }

    /**
     * Invalidates the file extension cache entry for the specified page.
     * This should be called when a page is deleted, moved, or when an external
     * change to the filesystem is detected.
     *
     * @param pageName The name of the page to invalidate from the cache.
     */
    void invalidateFileExtensionCache( final String pageName ) {
        fileExtensionCache.remove( pageName );
    }

    /**
     * Clears the entire file extension cache.
     * This is primarily useful for testing purposes.
     */
    protected void clearFileExtensionCache() {
        fileExtensionCache.clear();
    }

    /**
     * Returns the current size of the file extension cache.
     * This is primarily useful for testing and monitoring purposes.
     *
     * @return The number of entries in the file extension cache.
     */
    protected int getFileExtensionCacheSize() {
        return fileExtensionCache.size();
    }

    /**
     *  A simple filter which filters only those filenames which correspond to the
     *  file extensions used (.txt for wiki syntax, .md for markdown syntax).
     */
    public static class WikiFileFilter implements FilenameFilter {
        /**
         *  {@inheritDoc}
         */
        @Override
        public boolean accept( final File dir, final String name ) {
            return name.endsWith( FILE_EXT ) || name.endsWith( MARKDOWN_EXT );
        }
    }

}
