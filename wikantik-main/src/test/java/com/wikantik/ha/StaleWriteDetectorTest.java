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
package com.wikantik.ha;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Page;
import com.wikantik.api.spi.Wiki;
import com.wikantik.providers.AbstractFileProvider;
import com.wikantik.providers.VersioningFileProvider;
import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaleWriteDetectorTest {

    private static final long PROMOTED = 1_800_000_000_000L;

    private TestEngine engine;
    private LogCapture events;
    private AutoCloseable runtime;

    @BeforeEach
    void setUp() {
        events = new LogCapture( HaEvents.LOGGER_NAME, Level.INFO );
        StaleWriteDetector.reset();
    }

    @AfterEach
    void tearDown() throws Exception {
        if ( runtime != null ) {
            runtime.close();
            HaRuntime.resetForTests();   // a lease-mode runtime's restore leaves writing closed for good
        }
        StaleWriteDetector.reset();
        events.close();
        if ( engine != null ) {
            engine.stop();
        }
    }

    private void activeAtEpoch( final long epoch ) {
        installRuntime( epoch, HaRole.ACTIVE );
    }

    private void installRuntime( final long epoch, final HaRole role ) {
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "me", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:1/api/health" ), Duration.ZERO );
        final RoleMachine m = Mockito.mock( RoleMachine.class );
        Mockito.when( m.role() ).thenReturn( role );
        Mockito.when( m.epoch() ).thenReturn( epoch );
        Mockito.when( m.holder() ).thenReturn( "me" );
        runtime = HaRuntime.install( HaRuntime.forMachine( cfg, m ) );
        StaleWriteDetector.promotedAt( PROMOTED );
    }

    private VersioningFileProvider provider( final File pageDir ) throws Exception {
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( AbstractFileProvider.PROP_PAGEDIR, pageDir.getAbsolutePath() );
        final VersioningFileProvider p = new VersioningFileProvider();
        p.initialize( engine, props );
        return p;
    }

    private Page page() {
        final Page p = Wiki.contents().page( engine, "P" );
        p.setAuthor( "tester" );
        return p;
    }

    private static Properties readProps( final File pageDir ) throws Exception {
        final Properties props = new Properties();
        try ( InputStream in = Files.newInputStream( pageDir.toPath().resolve( "OLD/P/page.properties" ) ) ) {
            props.load( in );
        }
        return props;
    }

    /** Rewrites the live file's version property and mtime, as a frozen writer's late save would leave them. */
    private static void plantVersion( final File pageDir, final String version, final String epoch, final long mtime )
            throws Exception {
        final Path propFile = pageDir.toPath().resolve( "OLD/P/page.properties" );
        final Properties props = readProps( pageDir );
        if ( epoch == null ) {
            props.remove( version + ".ha.epoch" );
        } else {
            props.setProperty( version + ".ha.epoch", epoch );
        }
        try ( OutputStream out = Files.newOutputStream( propFile ) ) {
            props.store( out, null );
        }
        Files.setLastModifiedTime( pageDir.toPath().resolve( "P.md" ), java.nio.file.attribute.FileTime.fromMillis( mtime ) );
        Files.setLastModifiedTime( propFile, java.nio.file.attribute.FileTime.fromMillis( System.currentTimeMillis() + 5_000 ) );
    }

    private List< LogEvent > stale() {
        return events.events().stream()
                .filter( e -> "ha.stale_write".equals( e.getContextData().getValue( "event.action" ) ) ).toList();
    }

    @Test
    void lowerEpochVersionRaisesStaleWriteOnTheNextSave( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", "4", PROMOTED + 1_000 );

        p.putPageText( page(), "two" );

        assertEquals( 1, stale().size() );
        final LogEvent e = stale().get( 0 );
        assertEquals( "P", e.getContextData().getValue( "ha.page" ) );
        assertEquals( "1", e.getContextData().getValue( "ha.version" ) );
        assertEquals( "4", e.getContextData().getValue( "ha.version_epoch" ) );
        assertEquals( "two", p.getPageText( "P", -1 ), "the save still succeeds" );
    }

    @Test
    void lowerEpochVersionOnTheWatcherPathRaisesStaleWrite( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", "4", PROMOTED + 1_000 );

        com.wikantik.providers.PageDirectoryWatcherStaleWriteProbe.processExternalChange( engine, p, "P" );

        assertEquals( 1, stale().size() );
        assertEquals( "4", stale().get( 0 ).getContextData().getValue( "ha.version_epoch" ) );
    }

    @Test
    void versionWithNoEpochIsNotFlagged( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", null, PROMOTED + 1_000 );

        p.putPageText( page(), "two" );

        assertTrue( stale().isEmpty() );
    }

    @Test
    void versionWrittenBeforePromotionIsNotFlagged( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", "4", PROMOTED - 1_000 );

        p.putPageText( page(), "two" );

        assertTrue( stale().isEmpty() );
    }

    @Test
    void unparsableEpochWarnsAndTheSaveGoesOn( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", "not-a-number", PROMOTED + 1_000 );

        p.putPageText( page(), "two" );

        assertTrue( stale().isEmpty() );
        assertEquals( "two", p.getPageText( "P", -1 ) );
    }

    @Test
    void singleModeWritesNoEpoch( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        p.putPageText( page(), "one" );
        p.putPageText( page(), "two" );

        assertFalse( readProps( pageDir ).keySet().stream().anyMatch( k -> k.toString().endsWith( ".ha.epoch" ) ) );
    }

    @Test
    void leaseModeRecordsTheEpoch( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        p.putPageText( page(), "two" );
        p.putPageText( page(), "three" );

        assertEquals( "5", readProps( pageDir ).getProperty( "3.ha.epoch" ) );
    }

    private void saveThenPlant( final File pageDir, final String epoch ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", epoch, PROMOTED + 1_000 );
        p.putPageText( page(), "two" );
    }

    @Test
    void standbyNeverRaisesStaleWrite( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        installRuntime( 5, HaRole.STANDBY );
        StaleWriteDetector.promotedAt( PROMOTED );
        p.putPageText( page(), "one" );
        plantVersion( pageDir, "1", "4", PROMOTED + 1_000 );
        p.putPageText( page(), "two" );
        assertTrue( stale().isEmpty() );
    }

    @Test
    void equalEpochIsNotFlagged( @TempDir final File pageDir ) throws Exception {
        saveThenPlant( pageDir, "5" );
        assertTrue( stale().isEmpty() );
    }

    @Test
    void greaterEpochIsNotFlagged( @TempDir final File pageDir ) throws Exception {
        saveThenPlant( pageDir, "6" );
        assertTrue( stale().isEmpty() );
    }

    @Test
    void leaseOffWithAnEpochPresentRaisesNothingOnTheWatcherPath( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        p.putPageText( page(), "one" );
        StaleWriteDetector.promotedAt( PROMOTED );
        plantVersion( pageDir, "1", "4", PROMOTED + 1_000 );
        com.wikantik.providers.PageDirectoryWatcherStaleWriteProbe.processExternalChange( engine, p, "P" );
        assertTrue( stale().isEmpty() );
    }

    @Test
    void singleModeWatcherPathReadsNothingFromTheProvider( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = Mockito.spy( provider( pageDir ) );
        p.putPageText( page(), "one" );
        Mockito.clearInvocations( p );

        com.wikantik.providers.PageDirectoryWatcherStaleWriteProbe.processExternalChange( engine, p, "P" );

        final List< String > reads = Mockito.mockingDetails( p ).getInvocations().stream()
                .map( i -> i.getMethod().getName() ).filter( n -> n.equals( "findPage" ) ).toList();
        assertTrue( reads.isEmpty(), "the stale-write check read the page file in single mode: " + reads );
    }

    @Test
    void deletingTheLatestVersionRemovesItsEpoch( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        activeAtEpoch( 5 );
        p.putPageText( page(), "one" );
        p.putPageText( page(), "two" );
        assertEquals( "5", readProps( pageDir ).getProperty( "2.ha.epoch" ) );

        p.deleteVersion( "P", 2 );

        assertFalse( readProps( pageDir ).containsKey( "2.ha.epoch" ) );
        assertEquals( "5", readProps( pageDir ).getProperty( "1.ha.epoch" ) );
    }
}
