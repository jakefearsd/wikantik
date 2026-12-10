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

package com.wikantik;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.Release;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.providers.AttachmentProvider;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.api.managers.PageManager;
import com.wikantik.providers.AbstractFileProvider;
import com.wikantik.providers.BasicAttachmentProvider;
import com.wikantik.providers.FileSystemProvider;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.render.RenderingManager;
import com.wikantik.util.FileUtil;
import com.wikantik.util.PropertyReader;
import com.wikantik.util.TextUtil;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.StringReader;
import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 *  Simple test engine that always assumes pages are found.
 */
public class TestEngine extends WikiEngine {
    private static final Logger LOG = LogManager.getLogger( TestEngine.class );

    /**
     * Filename dropped into every test-owned page/attachment directory. Its
     * presence is the first of two guards that {@link #emptyWikiDir} requires
     * before it will consent to delete.
     */
    static final String TEST_OWNERSHIP_MARKER = ".testengine-owned";

    /**
     * Second guard on {@link #emptyWikiDir}: if the directory contains any
     * file older than this, the cleanup is refused and logged loudly. Test
     * pages and attachments created during a run are always newer than this
     * threshold; a production corpus is almost always older. One hour.
     */
    static final long OWNERSHIP_AGE_LIMIT_MS = 60L * 60L * 1000L;

    private Session m_adminWikiSession;
    private Session m_janneWikiSession;
    private Session m_guestWikiSession;

    // combined properties file (wikantik.properties + custom override, if any)
    private static Properties combinedProperties;

    /**
     * Creates WikiSession with the privileges of the administrative user. For testing purposes, obviously.
     *
     * @return the wiki session
     * @throws WikiSecurityException admin login operation had some trouble
     */
    public Session adminSession() throws WikiSecurityException {
        if ( m_adminWikiSession == null ) {
            // Set up long-running admin session
            final HttpServletRequest request = HttpMockFactory.createHttpRequest();
            m_adminWikiSession = WikiSession.getWikiSession( this, request );
            this.getManager( AuthenticationManager.class ).login( m_adminWikiSession, request, Users.ADMIN, Users.ADMIN_PASS );
        }
        return m_adminWikiSession;
    }

    /**
     * Creates guest WikiSession with the no privileges. For testing purposes, obviously.
     *
     * @return the wiki session
     */
    public Session guestSession() {
        if ( m_guestWikiSession == null ) {
            // Set up guest session
            final HttpServletRequest request = HttpMockFactory.createHttpRequest();
            m_guestWikiSession = WikiSession.getWikiSession( this, request );
        }
        return m_guestWikiSession;
    }

    /**
     * Creates WikiSession with the privileges of the Janne. For testing purposes, obviously.
     *
     * @return the wiki session
     * @throws WikiSecurityException janne login operation had some trouble
     */
    public Session janneSession() throws WikiSecurityException {
        if ( m_janneWikiSession == null ) {
            // Set up a test Janne session
            final HttpServletRequest request = HttpMockFactory.createHttpRequest();
            m_janneWikiSession = WikiSession.getWikiSession( this, request );
            this.getManager( AuthenticationManager.class ).login( m_janneWikiSession, request, Users.JANNE, Users.JANNE_PASS );
        }
        return m_janneWikiSession;
    }

    /**
     * Obtains a TestEngine using {@link #getTestProperties()}.
     *
     * @return TestEngine using {@link #getTestProperties()}.
     */
    public static TestEngine build() {
        return build( getTestProperties() );
    }

    /**
     * Obtains a TestEngine using {@link #getTestProperties()} and additional configuration.
     *
     * @param entries additional configuration entries that may overwrite default test properties.
     * @return TestEngine using {@link #getTestProperties()} and additional configuration.
     */
    @SafeVarargs
    public static TestEngine build( final Map.Entry< String, String >... entries ) {
        final Properties properties = getTestProperties();
        for( final Map.Entry< String, String > entry : entries ) {
            properties.setProperty( entry.getKey(), entry.getValue() );
        }
        return build( properties );
    }

    /**
     * Helper method, intended to be imported statically, to ease passing properties to {@link #build(Map.Entry[])}.
     *
     * @param prop property name.
     * @param value property value.
     * @return populated entry ready to be used in {@link #build(Map.Entry[])}.
     */
    public static Map.Entry< String, String > with( final String prop, final String value ) {
        return new AbstractMap.SimpleEntry<>( prop, value );
    }

    /**
     * Obtains a TestEngine using the provided properties.
     *
     * @param props configuration entries.
     * @return TestEngine using the provided properties.
     */
    public static TestEngine build( final Properties props ) {
        try {
            return new TestEngine( props );
        } catch( final WikiException we ) {
            throw new UnsupportedOperationException( "Unable to build TestEngine: " + we.getMessage(), we );
        }
    }

    public TestEngine() throws WikiException {
        this( getTestProperties() );
    }

    public TestEngine( final Properties props ) throws WikiException {
        super( HttpMockFactory.createServletContext( "test" ), "test" );
        try {
            start( cleanTestProps( props ) );
        } catch( final Exception e ) {
            throw new WikiException( Release.APPNAME + ": Unable to load and setup properties from wikantik.properties. " + e.getMessage(), e );
        }

        // Wait for ReferenceManager to complete initialization.
        // In production, ReferenceManager initializes asynchronously to speed up startup.
        // For tests, we need to wait to ensure predictable behavior.
        waitForReferenceManager();

        // Claim the page and attachment dirs so emptyWikiDir is willing to
        // delete them on shutdown. Without this marker, emptyWikiDir refuses.
        writeOwnershipMarkers( getWikiProperties() );

        // Stash the WikiEngine in the servlet context
        final ServletContext servletContext = this.getServletContext();
        servletContext.setAttribute( "com.wikantik.WikiEngine", this );
    }

    /**
     * Writes {@link #TEST_OWNERSHIP_MARKER} into the page dir and attachment
     * dir so {@link #safelyEmptyTestOwnedDir} will consent to delete them.
     * Called at engine init.
     */
    private static void writeOwnershipMarkers( final Properties props ) {
        touchMarker( props.getProperty( AbstractFileProvider.PROP_PAGEDIR ) );
        touchMarker( props.getProperty( AttachmentProvider.PROP_STORAGEDIR ) );
    }

    private static void touchMarker( final String dir ) {
        if ( dir == null ) return;
        final File f = new File( dir );
        if ( !f.exists() && !f.mkdirs() ) {
            LOG.warn( "Could not create dir to mark as test-owned: {}", f.getAbsolutePath() );
            return;
        }
        if ( !f.isDirectory() ) return;
        final File marker = new File( f, TEST_OWNERSHIP_MARKER );
        if ( marker.exists() ) return;
        try {
            java.nio.file.Files.writeString(
                marker.toPath(),
                "created=" + java.time.Instant.now() + "\n"
                + "by=" + TestEngine.class.getName() + "\n"
                + "notice=emptyWikiDir will nuke this directory on engine shutdown.\n" );
        } catch ( final IOException e ) {
            LOG.warn( "Could not write ownership marker {}: {}",
                    marker.getAbsolutePath(), e.getMessage() );
        }
    }

    /**
     * Deletes the named test pages, logging (never rethrowing) any failure — the
     * standard tearDown cleanup helper. Replaces the copy-pasted
     * {@code try { pm.deletePage(n); } catch( Exception e ) { /* ignore *&#47; }} shape.
     *
     * @param pageNames pages to delete; missing pages are fine.
     */
    public void deleteQuietly( final String... pageNames ) {
        final PageManager pm = getManager( PageManager.class );
        for( final String name : pageNames ) {
            try {
                pm.deletePage( name );
            } catch( final Exception e ) {
                LOG.warn( "test cleanup: could not delete page '{}': {}", name, e.getMessage() );
            }
        }
    }

    /**
     * Waits for the ReferenceManager to complete its background initialization.
     * This ensures tests have predictable behavior when checking reference data.
     * <p>
     * The timeout is set to 10 seconds which should be more than enough for test
     * wikis with a small number of pages. If this timeout is exceeded, it likely
     * indicates a problem with the ReferenceManager initialization.
     */
    private void waitForReferenceManager() {
        final ReferenceManager refMgr = getManager( ReferenceManager.class );
        if ( refMgr != null ) {
            final long startTime = System.currentTimeMillis();
            final long timeout = 10000; // 10 second timeout (sufficient for test wikis)
            // Polled every millisecond: the reference manager of a test wiki is usually ready a few milliseconds
            // after start, and a 50 ms poll made every engine build wait out most of a 50 ms sleep (about 1,800
            // builds per wikantik-main run).
            while ( !refMgr.isInitialized() && ( System.currentTimeMillis() - startTime ) < timeout ) {
                try {
                    Thread.sleep( 1 ); // sleep kept: 1 ms poll on a hot path (~1,800 engine builds per run); Awaitility's overhead would cost more
                } catch ( final InterruptedException e ) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if ( !refMgr.isInitialized() ) {
                LOG.warn( "ReferenceManager did not complete initialization within timeout" );
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    public void shutdown() {
        super.shutdown();
        // MUST come before the directory wipes. Engine shutdown only *requests* that
        // WikiBackgroundThreads stop — WikiBackgroundThread.shutdown() sets a killMe
        // flag and returns ("the shutdown is not immediate"). Deleting the work dir
        // straight afterwards yanks it out from under a thread that is still running,
        // which is why passing runs still logged
        // `NoSuchFileException: .../lucene/write.lock`.
        //
        // The leak matters beyond the noise: a test class that builds several engines
        // (e.g. PluginCoverageTest$SearchPluginTests, five @Tests each calling
        // initEngine() with wikantik.lucene.indexdelay=0) accumulates orphaned Lucene
        // indexers that spin for the rest of the fork. Under `-T 1C` the box is
        // saturated, the orphans starve the *current* test's indexer, and the 10s
        // await for search results expires — an intermittent failure that reproduces
        // only under parallel load.
        awaitBackgroundThreadsStopped();
        TestEngine.emptyWikiDir( getWikiProperties() );
        TestEngine.emptyWorkDir( getWikiProperties() );
    }

    /**
     * Blocks until this engine's {@link WikiBackgroundThread}s have actually died, so
     * the caller can safely delete the directories they were writing to. Scoped to
     * <em>this</em> engine ({@link WikiBackgroundThread#getEngine()}) — other tests'
     * engines may legitimately still be running in the same JVM fork.
     *
     * <p>Bounded, and deliberately non-fatal on expiry: a stuck background thread must
     * not convert one test's problem into a hang. It warns instead, which is a far
     * better signal than the silent directory race it replaces.
     */
    private void awaitBackgroundThreadsStopped() {
        // A plain loop, not Awaitility: TestEngine ships in the test-jar, and test-scope dependencies are not
        // transitive, so Awaitility here would have to be added to every module that consumes the jar.
        final long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos( 10 );
        while( System.nanoTime() < deadlineNanos ) {
            if( liveBackgroundThreads().isEmpty() ) {
                return;
            }
            try {
                Thread.sleep( 5 ); // sleep kept: test-jar fixture, see above
            } catch( final InterruptedException e ) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        LOG.warn( "TestEngine.shutdown: background threads still alive after 10s, "
                  + "wiping work dir anyway (expect NoSuchFileException noise): {}",
                  liveBackgroundThreads() );
    }

    /** Names of this engine's still-live background threads; empty once all have died. */
    private List< String > liveBackgroundThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                     .filter( WikiBackgroundThread.class::isInstance )
                     .map( WikiBackgroundThread.class::cast )
                     .filter( t -> t.isAlive() && t.getEngine() == this )
                     .map( Thread::getName )
                     .collect( Collectors.toList() );
    }

    public static void emptyWorkDir() {
        emptyWorkDir( null );
    }

    public static void emptyWorkDir(Properties properties) {
        if( properties == null ) {
            properties = getTestProperties();
        }

        final String workdir = properties.getProperty( WikiEngine.PROP_WORKDIR );
        if( workdir != null ) {
            final File f = new File( workdir );

            if( f.exists() && f.isDirectory() && new File( f, "refmgr.ser" ).exists() ) {
                // System.out.println( "Deleting " + f.getAbsolutePath() );
                deleteAll( f );
            }
        }
    }

    public static void emptyWikiDir() {
        emptyWikiDir( null );
    }

    public static void emptyWikiDir( Properties properties ) {
        if( properties == null ) {
            properties = getTestProperties();
        }
        safelyEmptyTestOwnedDir( properties.getProperty( AbstractFileProvider.PROP_PAGEDIR ) );
        safelyEmptyTestOwnedDir( properties.getProperty( AttachmentProvider.PROP_STORAGEDIR ) );
    }

    /**
     * Legacy helper preserved for callers outside the {@code emptyWikiDir}
     * path. Prefer {@link #safelyEmptyTestOwnedDir} for anything new — it
     * has two guards ({@link #TEST_OWNERSHIP_MARKER} file and a per-file
     * age check) that prevent a misconfigured test from wiping real data.
     */
    static void emptyDir( final String dir ) {
        if ( dir != null ) {
            final File f = new File( dir );
            if( f.exists() && f.isDirectory() ) {
                deleteAll( f );
            }
        }
    }

    /**
     * Empties {@code dir} only if it is demonstrably a TestEngine-owned
     * directory. Two guards:
     *
     * <ol>
     *   <li>{@link #TEST_OWNERSHIP_MARKER} must be present in the directory
     *       root. The engine writes this on init. If the marker is missing
     *       this call returns without touching anything and logs a WARN —
     *       the caller probably pointed the engine at a non-test directory.</li>
     *   <li>No regular file in the tree (recursively, excluding the marker
     *       itself) may have a modification time older than
     *       {@link #OWNERSHIP_AGE_LIMIT_MS}. If such files are present, the
     *       marker might be stale or the directory may be a real corpus
     *       with an accidentally-written marker. The call logs at ERROR,
     *       enumerates the first handful of offending paths, and returns
     *       without deleting.</li>
     * </ol>
     *
     * <p>Both guards are designed to fail loudly but recoverably — the
     * method never throws, so shutdown continues (in particular so that
     * {@link #emptyWorkDir} still runs).
     */
    static void safelyEmptyTestOwnedDir( final String dir ) {
        if ( dir == null ) return;
        final File root = new File( dir );
        if ( !root.exists() || !root.isDirectory() ) return;

        final File marker = new File( root, TEST_OWNERSHIP_MARKER );
        if ( !marker.exists() ) {
            LOG.warn( "Refusing to empty {}: {} marker is missing. "
                    + "Did a test point TestEngine at a non-test directory?",
                    root.getAbsolutePath(), TEST_OWNERSHIP_MARKER );
            return;
        }

        final long ageCutoff = System.currentTimeMillis() - OWNERSHIP_AGE_LIMIT_MS;
        final java.util.List< File > stale = new java.util.ArrayList<>();
        scanForStaleFiles( root, marker, ageCutoff, stale );

        if ( !stale.isEmpty() ) {
            LOG.error( "" );
            LOG.error( "===========================================================" );
            LOG.error( "  REFUSING TO DELETE: {}" , root.getAbsolutePath() );
            LOG.error( "  This directory carries a {} ownership marker, but it",
                    TEST_OWNERSHIP_MARKER );
            LOG.error( "  also contains {} file(s) older than {} ms (~1 hour).",
                    stale.size(), OWNERSHIP_AGE_LIMIT_MS );
            LOG.error( "  This looks like production data with an accidentally" );
            LOG.error( "  written marker. Aborting cleanup to avoid data loss." );
            LOG.error( "  First 5 offending files by age:" );
            stale.stream().sorted( java.util.Comparator.comparingLong( File::lastModified ) )
                    .limit( 5 )
                    .forEach( f -> LOG.error( "    {}  (modified {})",
                            f.getAbsolutePath(),
                            java.time.Instant.ofEpochMilli( f.lastModified() ) ) );
            LOG.error( "  Fix: delete {} by hand after confirming it is safe,",
                    marker.getAbsolutePath() );
            LOG.error( "  OR point the engine's pageDir at a fresh tmp directory." );
            LOG.error( "===========================================================" );
            LOG.error( "" );
            return;
        }
        deleteAll( root );
    }

    private static void scanForStaleFiles( final File dir, final File marker,
                                            final long ageCutoff,
                                            final java.util.List< File > out ) {
        final File[] entries = dir.listFiles();
        if ( entries == null ) return;
        for ( final File e : entries ) {
            if ( e.equals( marker ) ) continue;
            if ( e.isDirectory() ) {
                scanForStaleFiles( e, marker, ageCutoff, out );
            } else if ( e.lastModified() < ageCutoff ) {
                out.add( e );
            }
        }
    }

    public static Properties getTestProperties() {
        if( combinedProperties == null ) {
            combinedProperties = PropertyReader.getCombinedProperties(PropertyReader.CUSTOM_WIKANTIK_CONFIG);
        }
        // better to make a copy via putAll instead of Properties(properties)
        // constructor, see http://stackoverflow.com/a/2004900
        final Properties propCopy = new Properties();
        propCopy.putAll( combinedProperties );
        return propCopy;
    }

    public static Properties getTestProperties( final String customPropFile ) {
        return PropertyReader.getCombinedProperties( customPropFile );
    }

    /**
     *  Deletes all files under this directory, and does them recursively.
     */
    public static void deleteAll( final File file ) {
        if( file != null ) {
            if( file.isDirectory() ) {
                final File[] files = file.listFiles();
                if( files != null ) {
                    for( final File file2 : files ) {
                        if( file2.isDirectory() ) {
                            deleteAll( file2 );
                        }

                        file2.delete();
                    }
                }
            }

            file.delete();
        }
    }

    /**
     *  Copied from FileSystemProvider
     */
    protected static String mangleName( String pagename ) {
        final Properties properties = new Properties();
        final String m_encoding = properties.getProperty( WikiEngine.PROP_ENCODING, AbstractFileProvider.DEFAULT_ENCODING );

        pagename = TextUtil.urlEncode( pagename, m_encoding );
        pagename = pagename.replace( "/", "%2F" );
        return pagename;
    }

    /**
     *  Removes a page, but not any auxiliary information.  Works only
     *  with FileSystemProvider.
     */
    public void deleteTestPage( final String name ) {
        final Properties properties = getTestProperties();
        try {
            final String files = properties.getProperty( FileSystemProvider.PROP_PAGEDIR );

            File f = new File( files, mangleName(name)+FileSystemProvider.FILE_EXT );

            f.delete();

            // Remove the property file, too
            f = new File( files, mangleName(name)+".properties" );

            if( f.exists() ) {
				f.delete();
			}

            deleteAttachments( name );
            firePageEvent( WikiPageEvent.PAGE_DELETED, name );
        } catch( final Exception e ) {
            LOG.error("Couldn't delete "+name, e );
        }
    }

    /**
     *  Deletes all attachments related to the given page.
     */
    public static void deleteAttachments( final String page ) {
        final Properties properties = getTestProperties();

        try {
            final String files = properties.getProperty( AttachmentProvider.PROP_STORAGEDIR );
            final File f = new File( files, TextUtil.urlEncodeUTF8( page ) + BasicAttachmentProvider.DIR_EXTENSION );

            deleteAll( f );
        } catch( final Exception e ) {
            LOG.error("Could not remove attachments.",e);
        }
    }

    /**
     *  Makes a temporary file with some content, and returns a handle to it.
     */
    public File makeAttachmentFile() throws Exception {
        final File tmpFile = File.createTempFile("test","txt");
        tmpFile.deleteOnExit();

        try( final FileWriter out = new FileWriter( tmpFile ) ) {
            FileUtil.copyContents( new StringReader( "asdfa???dfzbvasdjkfbwfkUg783gqdwog" ), out );
        }

        return tmpFile;
    }

    /**
     * Adds an attachment to a page for testing purposes.
     *
     * @param pageName page name
     * @param attachmentName attachment name
     * @param data attachment data
     */
    public void addAttachment( final String pageName, final String attachmentName, final byte[] data ) throws ProviderException, IOException {
        final Attachment att = Wiki.contents().attachment( this, pageName, attachmentName );
        getManager( AttachmentManager.class ).storeAttachment( att, new ByteArrayInputStream( data ) );
    }

    /**
     * Convenience method that saves a wiki page by constructing a fake WikiContext and HttpServletRequest. We always want to do this
     * using a WikiContext whose subject contains Role.ADMIN. Note: the WikiPage author will have the default value of "Guest".
     *
     * @param pageName page name
     * @param content page content
     * @throws WikiException associated login operation or page save had some trouble
     */
    public void saveText( final String pageName, final String content ) throws WikiException {
        // Build new request and associate our admin session
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final Session wikiSession = SessionMonitor.getInstance( this ).find( request.getSession() );
        this.getManager( AuthenticationManager.class ).login( wikiSession, request, Users.ADMIN, Users.ADMIN_PASS );

        // Create page and wiki context
        final Page page = Wiki.contents().page( this, pageName );
        final Context context = Wiki.context().create( this, request, page );
        getManager( PageManager.class ).saveText( context, content );
    }

    /**
     * Stores {@code content} as the page's next version straight through the page provider, past every save filter: how
     * a test sets up a page saved before a filter existed. Use it for a page whose access rules the wiki cannot read
     * (locked, #104), which {@link #saveText} refuses now; reference and search indexes are not told.
     *
     * @param pageName page name
     * @param content page content
     * @throws ProviderException the provider could not store it
     */
    public void saveTextUnfiltered( final String pageName, final String content ) throws ProviderException {
        final PageManager pages = getManager( PageManager.class );
        final Page stored = pages.getPage( pageName );
        pages.getProvider().putPageText( stored != null ? stored : Wiki.contents().page( this, pageName ), content );
    }

    public void saveTextAsJanne( final String pageName, final String content ) throws WikiException {
        // Build new request and associate our Janne session
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final Session wikiSession = SessionMonitor.getInstance( this ).find( request.getSession() );
        this.getManager( AuthenticationManager.class ).login( wikiSession, request, Users.JANNE, Users.JANNE_PASS );

        // Create page and wiki context
        final Page page = Wiki.contents().page( this, pageName );
        page.setAuthor(Users.JANNE);
        final Context context = Wiki.context().create( this, request, page );
        getManager( PageManager.class ).saveText( context, content );
    }

    /**
     * Some pages may produce some i18n text, so we enforce english locale in order to
     * be able to compare properly to assertion texts.
     *
     * @param pagename name of the page.
     * @return (english) contents corresponding to the given page name.
     */
    public String getI18nHTML( final String pagename ) {
        final Page page = getManager( PageManager.class ).getPage( pagename, PageProvider.LATEST_VERSION );
        final Context context = Wiki.context().create( this, HttpMockFactory.createHttpRequest(), page );
        context.setRequestContext( ContextEnum.PAGE_NONE.getRequestContext() );
        return getManager( RenderingManager.class ).getHTML( context, page );
    }

    /**
     * Supplies a clean set of test properties for the TestEngine constructor.
     * @param props the properties supplied by callers
     * @return the corrected/clean properties
     */
    private static Properties cleanTestProps( final Properties props ) {
        final long millis = System.currentTimeMillis();
        if( !"true".equalsIgnoreCase( props.getProperty( "wikantik.test.disable-clean-props" ) ) ) {
            props.put( AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
            props.setProperty( "wikantik.fileSystemProvider.pageDir", cleanNewDirFrom( props.getProperty( "wikantik.fileSystemProvider.pageDir" ), millis ) );
            props.setProperty( "wikantik.basicAttachmentProvider.storageDir", cleanNewDirFrom( props.getProperty( "wikantik.basicAttachmentProvider.storageDir" ), millis ) );
            props.setProperty( "wikantik.workDir", cleanNewDirFrom( props.getProperty( "wikantik.workDir" ), millis ) );
        }

        return props;
    }

    private static String cleanNewDirFrom( final String pageDir, final long millis ) {
        final String testEngineCreationOrigin = getTestEngineCreationOrigin();
        if( StringUtils.isBlank( pageDir ) ) {
            return "target" + File.separator + millis + "-" + testEngineCreationOrigin;
        }
        // take into account executions on Windows boxes can have both / and \
        final int lastDirPosition = Math.max( pageDir.lastIndexOf( '/' ), pageDir.lastIndexOf( File.separator ) );
        if( lastDirPosition == -1 ) {
            return "target" + File.separator + millis + "-" + testEngineCreationOrigin + "-" + pageDir;
        }
        final String stripNumbers = pageDir.substring( lastDirPosition );
        return pageDir.substring( 0, lastDirPosition + 1 )
             + millis
             + "-" + testEngineCreationOrigin
             + stripNumbers.replaceAll( "\\d", StringUtils.EMPTY ); // place all related tests' folders one next to the others
    }

    private static String getTestEngineCreationOrigin() {
        for( final StackTraceElement trace : Thread.currentThread().getStackTrace() ) {
            if( !( trace.getClassName().contains( TestEngine.class.getSimpleName() ) ||
                   trace.getClassName().contains( Thread.class.getSimpleName() ) ) ) {
                return trace.getClassName() + "-" + trace.getMethodName().replace( "<", "" ) // <init> -> init
                                                                         .replace( ">", "" );
            }
        }
        return "Unable to locate TestEngine creation";
    }

}
