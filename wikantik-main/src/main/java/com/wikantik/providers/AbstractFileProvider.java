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
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.search.QueryItem;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.spi.Wiki;
import com.wikantik.util.TextUtil;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FilenameFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Properties;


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
 *  <h3>On disk</h3>
 *  <p>A page is one file in the page directory named {@code <mangled name>.md} or {@code .txt}
 *  ({@link #mangleName(String)}); {@code .md} wins when both exist and is used for every new page.
 *  Text is written with {@link com.wikantik.util.AtomicFileWriter}, so a crash leaves the complete old or the
 *  complete new text, never a truncated file.  This base class takes no lock: concurrency control belongs
 *  to the subclass or the {@link CachingProvider} above it.</p>
 *
 *  @since 2.1.21.
 */
public abstract class AbstractFileProvider implements PageProvider {

    private static final Logger LOG = LogManager.getLogger(AbstractFileProvider.class);
    /** Canonical page directory; the {@code /tmp/} placeholder is replaced by {@link #initialize}. */
    private String pageDirectory = "/tmp/";
    /** Charset of page files and of {@link #mangleName}'s URL encoding; set by {@link #initialize}. */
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

    /** The limits on custom page properties (count, key length, value length) and their validation. */
    private final CustomPageProperties customPropertyPolicy = new CustomPageProperties();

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
    private final PageFileExtensions fileExtensionCache = new PageFileExtensions( this::mangleName );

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

        PageDirectoryScanner.ensureUsableDirectory( new File( pageDirectory ) );

        this.engine = engine;
        encoding = properties.getProperty( Engine.PROP_ENCODING, DEFAULT_ENCODING );
        customPropertyPolicy.configure( properties );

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
        pagename = pagename.replace( "/", "%2F" );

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
        return fileExtensionCache.find( pageDirectory, page );
    }

    /**
     *  The file a page moved from {@code fromFile} to the name {@code to} occupies: the destination keeps the
     *  source's extension, so a Markdown page stays {@code .md} and a legacy page stays {@code .txt}. ({@link #findPage}
     *  would answer {@code .txt} for a name with no file yet, turning every renamed Markdown page into a {@code .txt}.)
     */
    protected File moveTargetFor( final File fromFile, final String to ) {
        final String ext = fromFile.getName().endsWith( MARKDOWN_EXT ) ? MARKDOWN_EXT : FILE_EXT;
        return new File( pageDirectory, mangleName( to ) + ext );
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
        return fileExtensionCache.extensionOf( pageDirectory, page );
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
     *  Read the text directly from the correct file: {@code null} when the page has no file.
     *
     *  @throws ProviderException the page's file exists but cannot be read
     */
    private String getPageText( final String page ) throws ProviderException {
        return PageTextFile.read( findPage( page ), page, encoding );
    }

    /**
     *  {@inheritDoc}
     *
     *  <p>Failure modes: an existing {@code .txt} file of a page whose markup syntax is {@code markdown} is first
     *  renamed to {@code .md} (a failed rename is logged and the text is written to the {@code .txt} file); then the
     *  text is replaced atomically.  A crash between the two leaves the old text under the new name.  A refused write
     *  guard or an I/O error throws {@link ProviderException} with the previous text intact.</p>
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
            final File mdFile = new File( pageDirectory, mangleName( page.getName() ) + MARKDOWN_EXT );
            if( PageTextFile.migrateToMarkdown( file, mdFile, page ) ) {
                file = mdFile;
                fileExtensionCache.remember( page.getName(), MARKDOWN_EXT );
            }
        }

        ProviderWriteGuard.check( "write page file " + page.getName() );
        PageTextFile.write( file, page.getName(), text, encoding );

        // Remember the extension just written
        final String actualExtension = file.getName().endsWith( MARKDOWN_EXT ) ? MARKDOWN_EXT : FILE_EXT;
        fileExtensionCache.remember( page.getName(), actualExtension );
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
        return scanner().all( PageDirectoryScanner.latestVersionOf( this ) );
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
        return scanner().changedSince( date, PageDirectoryScanner.latestVersionOf( this ) );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public int getPageCount() {
        return scanner().count();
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
        return scanner().search( query, engine, encoding );
    }

    /** The scanner over the current page directory; cheap, so built per call (the directory is set in initialize). */
    private PageDirectoryScanner scanner() {
        return new PageDirectoryScanner( pageDirectory, this::unmangleName );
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
            fileExtensionCache.forget( pageName );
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
        fileExtensionCache.forget( pageName );
    }

    /**
     * Set the custom properties provided into the given page.
     *
     * @since 2.10.2
     */
    protected void setCustomProperties( final Page page, final Properties properties ) {
        CustomPageProperties.applyTo( page, properties );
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
        return CustomPageProperties.collectFrom( page );
    }

    /**
     * Default validation, validates that key and value is ASCII <code>StringUtils.isAsciiPrintable()</code> and within lengths set up in wikantik-custom.properties.
     * This can be overwritten by custom FileSystemProviders to validate additional properties
     * See https://issues.apache.org/jira/browse/JSPWIKI-856
     * @since 2.10.2
     * @param customProperties the custom page properties being added
     */
    protected void validateCustomPageProperties( final Properties customProperties ) throws IOException {
        customPropertyPolicy.validate( customProperties );
    }

    /**
     * Test seam: overrides this instance's custom-property validation limits without
     * going through {@link #initialize(Engine, Properties)}. Package-private — visible
     * only to {@code com.wikantik.providers} tests exercising {@link #validateCustomPageProperties}.
     */
    void setCustomPropertyLimitsForTesting( final int maxPropLimit, final int maxPropKeyLength, final int maxPropValueLength ) {
        customPropertyPolicy.setLimits( maxPropLimit, maxPropKeyLength, maxPropValueLength );
    }

    /**
     * Invalidates the file extension cache entry for the specified page.
     * This should be called when a page is deleted, moved, or when an external
     * change to the filesystem is detected.
     *
     * @param pageName The name of the page to invalidate from the cache.
     */
    void invalidateFileExtensionCache( final String pageName ) {
        fileExtensionCache.forget( pageName );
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
