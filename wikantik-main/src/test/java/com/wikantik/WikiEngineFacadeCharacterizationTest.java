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

import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.content.DefaultRecentArticlesManager;
import com.wikantik.content.DefaultSystemPageRegistry;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.event.WikiEngineEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.testing.LogCapture;
import com.wikantik.ui.CommandResolver;
import com.wikantik.url.URLConstructor;
import com.wikantik.variables.VariableManager;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.File;
import java.net.MalformedURLException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins {@link WikiEngine}'s observable behaviour on the paths the rest of the suite leaves untouched — the start-up
 * failure diagnostics, the working-directory and container checks, the template fallback, the {@code getManager}
 * fallthrough and its log levels, snapshot rebuilds on {@code setManager}, and the small facade accessors — so the
 * engine can be decomposed into collaborators without changing any of it.
 */
class WikiEngineFacadeCharacterizationTest {

    /** An isolated property set for an engine built outside {@link TestEngine}. */
    private static Properties isolatedProps( final String label ) {
        final Properties props = TestEngine.getTestProperties();
        final String suffix = "facade-" + label + "-" + System.nanoTime();
        props.setProperty( "wikantik.fileSystemProvider.pageDir", "target/" + suffix + "/pages" );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", "target/" + suffix + "/attachments" );
        props.setProperty( "wikantik.workDir", "target/" + suffix + "/work" );
        props.put( com.wikantik.auth.AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        return props;
    }

    /** A URLConstructor whose initialization fails with an unchecked exception. */
    public static final class ThrowingUrlConstructor implements URLConstructor {
        @Override
        public void initialize( final Engine engine, final Properties props ) {
            throw new IllegalStateException( "url constructor refused to start" );
        }

        @Override
        public String makeURL( final String context, final String name, final String parameters ) {
            return null;
        }

        @Override
        public String parsePage( final String context, final HttpServletRequest request, final Charset encoding ) {
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Construction and start-up failures
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void thePropertiesConstructorNoLongerFailsOnTheBaseUrlWithoutAServletContainer() throws Exception {
        // No servlet context: the base URL is the empty (ROOT) context path, not an NPE.
        assertEquals( "", new WikiEngine( ( ServletContext ) null, "no-container" ).getBaseURL() );

        // Start-up now gets past the base URL. Without a container it still stops later, because the file-based
        // security policy is found only through WEB-INF under the root path or the servlet context.
        final WikiException ex = assertThrows( WikiException.class, () -> new WikiEngine( isolatedProps( "props-ctor" ) ) );
        assertTrue( ex.getMessage().contains( "security policy" ), ex.getMessage() );
    }

    @Test
    void anUnstartedEngineWithoutAContainerHasNoSnapshotsAndFiresToNoOne() throws Exception {
        final WikiEngine engine = new WikiEngine( ( ServletContext ) null, "unstarted" );
        assertNull( engine.getServletContext() );
        assertEquals( System.getProperty( "user.dir" ), engine.getRootPath() );
        assertTrue( !engine.isConfigured() );

        // A swap before boot builds no snapshot: a partial one would poison later initializers.
        engine.setManager( VariableManager.class, Mockito.mock( VariableManager.class ) );
        assertNull( engine.getCoreSubsystem() );
        assertNull( engine.getAuthSubsystem() );
        assertNull( engine.getKnowledgeSubsystem() );
        assertNull( engine.pageCanonicalIdsDao() );

        final List< Object > seen = new ArrayList<>();
        final WikiEventListener listener = seen::add;
        engine.firePageEvent( WikiPageEvent.PAGE_DELETED, "Nobody" );
        assertTrue( seen.isEmpty() );
        WikiEventManager.addWikiEventListener( engine, listener );
        try {
            engine.firePageEvent( WikiPageEvent.PAGE_DELETED, "Somebody" );
            engine.fireEvent( WikiEngineEvent.INITIALIZED );
        } finally {
            WikiEventManager.removeWikiEventListener( engine, listener );
        }
        assertEquals( 2, seen.size() );
        assertEquals( "Somebody", ( ( WikiPageEvent ) seen.get( 0 ) ).getPageName() );
        assertEquals( WikiEngineEvent.INITIALIZED, ( ( WikiEngineEvent ) seen.get( 1 ) ).getType() );
    }

    @Test
    void anUncheckedManagerFailureIsReportedAsFailedToStartManagers() {
        final Properties props = isolatedProps( "runtime-fail" );
        props.setProperty( Engine.PROP_URLCONSTRUCTOR, ThrowingUrlConstructor.class.getName() );
        final WikiException ex = assertThrows( WikiException.class, () -> new WikiEngine( props ) );
        assertEquals( "Failed to start managers: url constructor refused to start", ex.getMessage() );
        assertInstanceOf( IllegalStateException.class, ex.getCause() );
    }

    @Test
    void anUnknownReferenceManagerIsReportedThroughTheCatchAll() {
        final Properties props = isolatedProps( "refmgr-fail" );
        props.setProperty( Engine.PROP_REF_MANAGER_IMPL, "com.example.NoSuchReferenceManager" );
        final ServletContext ctx = HttpMockFactory.createServletContext( "facade-refmgr-fail" );
        final InternalWikiException outer = assertThrows( InternalWikiException.class, () -> WikiEngine.getInstance( ctx, props ) );
        assertEquals( "No wiki engine, check logs.", outer.getMessage() );
        final Throwable ex = outer.getCause().getCause();
        assertInstanceOf( WikiException.class, ex );
        assertTrue( ex.getMessage().startsWith( "Failed to start. Caused by: Could not instantiate ReferenceManager: " ),
            ex.getMessage() );
        assertTrue( ex.getMessage().endsWith( "; please check log files for better information." ), ex.getMessage() );
        final Throwable inner = ex.getCause();
        assertInstanceOf( WikiException.class, inner );
        assertInstanceOf( ClassNotFoundException.class, inner.getCause() );
        // The constructor stashed the engine before it started, and nothing takes the failed one back off.
        assertInstanceOf( WikiEngine.class, ctx.getAttribute( "com.wikantik.WikiEngine" ) );
    }

    @Test
    void anInvalidHighAvailabilityModeRefusesTheStart() {
        final Properties props = isolatedProps( "ha-invalid" );
        props.setProperty( "wikantik.ha.mode", "bogus" );
        final WikiException ex = assertThrows( WikiException.class, () -> new WikiEngine( props ) );
        assertTrue( ex.getMessage().startsWith( "Invalid high-availability configuration: " ), ex.getMessage() );
        assertInstanceOf( IllegalArgumentException.class, ex.getCause() );
    }

    @Test
    void aWorkDirThatIsAFileIsRefused( @TempDir final Path tmp ) throws Exception {
        final Path file = Files.writeString( tmp.resolve( "not-a-dir" ), "x" );
        final Properties props = isolatedProps( "workdir-file" );
        props.setProperty( "wikantik.workDir", file.toString() );
        final WikiException ex = assertThrows( WikiException.class, () -> new WikiEngine( props ) );
        assertEquals( "wikantik.workDir does not point to a directory: " + file, ex.getMessage() );
    }

    @Test
    void aWorkDirThatCannotBeCreatedIsRefusedWithAWarning( @TempDir final Path tmp ) throws Exception {
        final Path file = Files.writeString( tmp.resolve( "blocker" ), "x" );
        final String below = file + File.separator + "work";
        final Properties props = isolatedProps( "workdir-uncreatable" );
        props.setProperty( "wikantik.workDir", below );
        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.WARN ) ) {
            final WikiException ex = assertThrows( WikiException.class, () -> new WikiEngine( props ) );
            assertEquals( "Work directory does not exist: " + below, ex.getMessage() );
            assertTrue( log.events().stream().anyMatch( e -> e.getLevel() == Level.WARN
                && e.getMessage().getFormattedMessage().equals(
                    "mkdirs() reported failure and the working directory still does not exist: " + below ) ) );
        }
    }

    @Test
    void aServlet30ContainerIsRefusedAndA31ContainerIsAccepted() {
        final ServletContext old = HttpMockFactory.createServletContext( "facade-servlet30" );
        Mockito.doReturn( 3 ).when( old ).getMajorVersion();
        Mockito.doReturn( 0 ).when( old ).getMinorVersion();
        assertThrows( InternalWikiException.class, () -> WikiEngine.getInstance( old, isolatedProps( "servlet30" ) ) );

        final ServletContext ok = HttpMockFactory.createServletContext( "facade-servlet31" );
        Mockito.doReturn( 3 ).when( ok ).getMajorVersion();
        Mockito.doReturn( 1 ).when( ok ).getMinorVersion();
        final WikiEngine engine = WikiEngine.getInstance( ok, isolatedProps( "servlet31" ) );
        try {
            assertTrue( engine.isConfigured() );
            assertEquals( "/facade-servlet31", engine.getBaseURL() );
        } finally {
            engine.stop();
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Template directory
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aCustomTemplateFoundThroughTheContainerResourceIsKept( @TempDir final Path tmp ) throws Exception {
        final ServletContext ctx = HttpMockFactory.createServletContext( "facade-template-kept" );
        final String viewTemplate = "templates" + File.separator + "custom-kept" + File.separator + "ViewTemplate.jsp";
        final Path jsp = Files.writeString( tmp.resolve( "ViewTemplate.jsp" ), "<%-- view --%>" );
        Mockito.doReturn( jsp.toUri().toURL() ).when( ctx ).getResource( viewTemplate );
        final Properties props = isolatedProps( "template-kept" );
        props.setProperty( Engine.PROP_TEMPLATEDIR, "custom-kept" );
        final WikiEngine engine = WikiEngine.getInstance( ctx, props );
        try {
            assertEquals( "custom-kept", engine.getTemplateDir() );
        } finally {
            engine.stop();
        }
    }

    @Test
    void aMalformedTemplateResourceFallsBackToTheDefaultTemplate() throws Exception {
        final ServletContext ctx = HttpMockFactory.createServletContext( "facade-template-malformed" );
        final String viewTemplate = "templates" + File.separator + "custom-broken" + File.separator + "ViewTemplate.jsp";
        Mockito.doThrow( new MalformedURLException( "bad" ) ).when( ctx ).getResource( viewTemplate );
        final Properties props = isolatedProps( "template-malformed" );
        props.setProperty( Engine.PROP_TEMPLATEDIR, "custom-broken" );
        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.WARN ) ) {
            final WikiEngine engine = WikiEngine.getInstance( ctx, props );
            try {
                assertEquals( Engine.DEFAULT_TEMPLATE_NAME, engine.getTemplateDir() );
                final List< String > warnings = log.events().stream()
                    .map( e -> e.getMessage().getFormattedMessage() ).toList();
                assertTrue( warnings.contains( "template not found with viewTemplate " + viewTemplate ), warnings.toString() );
                assertTrue( warnings.contains( "Configured template 'custom-broken' not found — falling back to 'default'." ),
                    warnings.toString() );
            } finally {
                engine.stop();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // getManager / setManager
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void getManagerFallsThroughToTheCoreLeafManagersForTheirConcreteTypes() {
        final TestEngine engine = TestEngine.build();
        try {
            final CoreSubsystem.Services core = engine.getCoreSubsystem();
            assertSame( core.systemPageRegistry(), engine.getManager( DefaultSystemPageRegistry.class ) );
            assertSame( core.recentArticlesManager(), engine.getManager( DefaultRecentArticlesManager.class ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void getManagerWarnsForAnUnknownTypeAndOnlyDebugsForAKnownUnregisteredOne() {
        final TestEngine engine = TestEngine.build();
        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.DEBUG ) ) {
            assertNull( engine.getManager( StringBuilder.class ) );
            assertNull( engine.getManager( ContextRetrievalService.class ) );
            final List< LogEvent > events = log.events();
            assertTrue( events.stream().anyMatch( e -> e.getLevel() == Level.WARN && e.getMessage().getFormattedMessage()
                .equals( "getManager(java.lang.StringBuilder) returned null — class is not a known registered service type" ) ) );
            assertTrue( events.stream().anyMatch( e -> e.getLevel() == Level.DEBUG && e.getMessage().getFormattedMessage()
                .equals( "getManager(" + ContextRetrievalService.class.getName()
                    + ") returned null — service not yet registered (called before its initComponent)" ) ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void swappingACoreManagerAfterBootRebuildsTheCoreSnapshot() {
        final TestEngine engine = TestEngine.build();
        try {
            final CoreSubsystem.Services before = engine.getCoreSubsystem();
            final VariableManager replacement = Mockito.mock( VariableManager.class );
            engine.setManager( VariableManager.class, replacement );
            final CoreSubsystem.Services after = engine.getCoreSubsystem();
            assertNotSame( before, after );
            assertSame( replacement, after.variableManager() );
            assertSame( replacement, engine.getManager( VariableManager.class ) );
        } finally {
            engine.stop();
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Small facade accessors
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void specialPageReferencesComeFromTheCommandResolver() {
        final TestEngine engine = TestEngine.build();
        try {
            final CommandResolver resolver = engine.getManager( CommandResolver.class );
            assertEquals( resolver.getSpecialPageReference( "RecentChanges" ),
                engine.getSpecialPageReference( "RecentChanges" ) );
            assertEquals( resolver.getSpecialPageReference( "NoSuchSpecialPage" ),
                engine.getSpecialPageReference( "NoSuchSpecialPage" ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void attributesCanBeSetReadAndRemoved() {
        final TestEngine engine = TestEngine.build();
        try {
            engine.setAttribute( "facade.key", 42 );
            assertEquals( Integer.valueOf( 42 ), engine.getAttribute( "facade.key" ) );
            assertEquals( Integer.valueOf( 42 ), engine.removeAttribute( "facade.key" ) );
            assertNull( engine.getAttribute( "facade.key" ) );
            assertNull( engine.removeAttribute( "facade.key" ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void aUtf8EngineDecodesAndEncodesInUtf8AndALatin1EngineInLatin1() throws Exception {
        final Properties utf8 = TestEngine.getTestProperties();
        utf8.setProperty( Engine.PROP_ENCODING, StandardCharsets.UTF_8.name() );
        final TestEngine engine = new TestEngine( utf8 );
        try {
            assertSame( StandardCharsets.UTF_8, engine.getContentEncoding() );
            assertEquals( "A≢Α.", engine.decodeName( "A%E2%89%A2%CE%91." ) );
        } finally {
            engine.stop();
        }
        final TestEngine latin1 = TestEngine.build();
        try {
            assertSame( StandardCharsets.ISO_8859_1, latin1.getContentEncoding() );
            assertEquals( "abcåäö", latin1.decodeName( "abc%E5%E4%F6" ) );
        } finally {
            latin1.stop();
        }
    }

    @Test
    void urlsForANullPageNameGoToTheFrontPage() {
        final TestEngine engine = TestEngine.build();
        try {
            final URLConstructor urls = engine.getManager( URLConstructor.class );
            assertEquals( urls.makeURL( "view", engine.getFrontPage(), null ), engine.getURL( "view", null, null ) );
            assertEquals( urls.makeURL( "view", "SomePage", "a=b" ), engine.getURL( "view", "SomePage", "a=b" ) );
        } finally {
            engine.stop();
        }
    }
}
