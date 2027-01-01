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
package com.wikantik.attestation;

import com.wikantik.TestEngine;
import com.wikantik.api.connectors.CredentialStore;
import com.wikantik.connectors.config.ConnectorConfigRow;
import com.wikantik.connectors.config.JdbcConnectorConfigStore;
import com.wikantik.connectors.runtime.ConnectorRuntime;
import com.wikantik.derived.ConnectorConfigService;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.connectors.SyncOrchestrator;
import com.wikantik.connectors.SyncReport;
import com.wikantik.connectors.filesystem.FilesystemSourceConnector;
import com.wikantik.connectors.state.JdbcSyncStateStore;
import com.wikantik.derived.DerivedPage;
import com.wikantik.derived.DerivedIngestionServiceFactory;
import com.wikantik.derived.DerivedPageSinkAdapter;
import com.wikantik.api.connectors.SourceConnector;
import com.wikantik.api.connectors.SyncStateStore;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.jdbc.testing.FaultInjectingDataSource;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static com.wikantik.attestation.AttestationFixture.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An attested page and its attested versions cannot be destroyed (DPA-25), and the feature is off for a page store
 * that keeps no history (DPA-26): a real engine, real deletes, real records.
 */
@RequiresPostgres
class AttestedVersionProtectionTest {

    private static final String PAGE = "AttestedPage";
    private static final String RENAMED = "AttestedRenamed";
    private static final String COPY = "AttestedCopy";

    private TestEngine engine;
    private PageManager pages;
    private String cid;

    @BeforeEach
    void setUp() {
        truncate();
        cid = newCanonicalId();
    }

    @AfterEach
    void tearDown() {
        if ( engine != null ) {
            truncate();
            engine.deleteQuietly( PAGE, RENAMED, COPY );
            engine.stop();
        }
    }

    private void startWithVersions( final int versions ) throws Exception {
        engine = start( true );
        save( versions );
    }

    private void save( final int versions ) throws Exception {
        pages = engine.getManager( PageManager.class );
        for ( int i = 1; i <= versions; i++ ) {
            engine.saveText( PAGE, page( cid, "Body " + i + "." ) );
        }
    }

    private String text( final int version ) {
        return pages.getPureText( PAGE, version );
    }

    private Page version( final int version ) {
        return pages.getPage( PAGE, version );
    }

    private static void assertNames( final String message, final int version ) {
        for ( final String part : new String[] { APPROVER, ACTED_AT.toString(), "version " + version, SOURCE_ITEM,
                "administrator", "release" } ) {
            assertTrue( message.contains( part ), "'" + part + "' is missing from: " + message );
        }
    }

    @Test
    void anAttestedPageIsNotDeletedAndKeepsItsHistory() throws Exception {
        startWithVersions( 3 );
        approve( cid, PAGE, 2 );

        final ProviderException refused = assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );
        assertNames( refused.getMessage(), 2 );
        assertThrows( ProviderException.class, () -> pages.deletePage( pages.getPage( PAGE ) ) );

        assertTrue( pages.pageExists( PAGE ) );
        assertEquals( 3, pages.getVersionHistory( PAGE ).size() );
    }

    @Test
    void anAttestedVersionIsNotDeletedAndTheOthersAre() throws Exception {
        startWithVersions( 3 );
        approve( cid, PAGE, 1 );
        final String approved = text( 1 );

        final ProviderException refused =
                assertThrows( ProviderException.class, () -> pages.deleteVersion( version( 1 ) ) );
        assertNames( refused.getMessage(), 1 );

        pages.deleteVersion( version( 2 ) );
        assertEquals( approved, text( 1 ) );
        assertEquals( List.of( 3, 1 ), pages.getVersionHistory( PAGE ).stream().map( p -> p.getVersion() ).toList() );
    }

    @Test
    void theAttestedCurrentVersionIsNotDeletedWhenNamedAsTheLatest() throws Exception {
        startWithVersions( 2 );
        approve( cid, PAGE, 2 );
        final Page latest = Wiki.contents().page( engine, PAGE );
        latest.setVersion( -1 );

        assertThrows( ProviderException.class, () -> pages.deleteVersion( latest ) );
        assertEquals( 2, pages.getPage( PAGE ).getVersion() );
    }

    @Test
    void theOnlyVersionOfAnAttestedPageIsNotDeletedWhicheverVersionTheRecordNames() throws Exception {
        startWithVersions( 1 );
        approve( cid, PAGE, 7 );

        assertThrows( ProviderException.class, () -> pages.deleteVersion( version( 1 ) ) );
        assertTrue( pages.pageExists( PAGE ) );
    }

    @Test
    void aPageWhoseAttestationsAreAllWithdrawnDeletesAsBefore() throws Exception {
        startWithVersions( 2 );
        final long first = approve( cid, PAGE, 1 );
        final long second = approve( cid, PAGE, 2 );
        withdraw( first, cid, PAGE );
        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );
        withdraw( second, cid, PAGE );

        pages.deleteVersion( version( 1 ) );
        pages.deletePage( PAGE );

        assertFalse( pages.pageExists( PAGE ) );
    }

    @Test
    void withdrawingTheApprovalAlsoEndsTheProtectionOfTheBuiltRecordWrittenUnderIt() throws Exception {
        startWithVersions( 2 );
        final long approval = approve( cid, PAGE, 1 );
        confirmBuilt( cid, PAGE, 2 );
        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );

        withdraw( approval, cid, PAGE );

        pages.deleteVersion( version( 1 ) );
        pages.deletePage( PAGE );
        assertFalse( pages.pageExists( PAGE ) );
    }

    @Test
    void aRenameKeepsTheAttestationsAndTheProtection() throws Exception {
        startWithVersions( 2 );
        approve( cid, PAGE, 1 );
        final Context context = Wiki.context().create( engine, pages.getPage( PAGE ) );

        engine.getPageSubsystem().pageRenamer().renamePage( context, PAGE, RENAMED, false );

        assertEquals( 1, new PageAttestationRepository( PostgresTestDb.createDataSource() ).listForPage( cid ).size() );
        final ProviderException refused = assertThrows( ProviderException.class, () -> pages.deletePage( RENAMED ) );
        assertNames( refused.getMessage(), 1 );
        assertThrows( ProviderException.class, () -> pages.deleteVersion( pages.getPage( RENAMED, 1 ) ) );
        assertTrue( pages.pageExists( RENAMED ) );
    }

    @Test
    void aCopyThatCarriesAnAttestedPagesIdIsNotProtectedAndDoesNotTakeItsRow() throws Exception {
        startWithVersions( 2 );
        approve( cid, PAGE, 2 );
        final PageBodyStateRepository rows = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
        final PageBodyState before = rows.find( cid ).orElseThrow();

        // Someone pastes the approved page's source, frontmatter included, into a new page.
        engine.saveText( COPY, page( cid, "A copy that says something else." ) );

        final PageBodyState after = rows.find( cid ).orElseThrow();
        assertEquals( PAGE, after.slug(), "the row of the id stays with the page that held it first" );
        assertEquals( before.seq(), after.seq() );
        assertEquals( before.bodyHash(), after.bodyHash() );

        assertDoesNotThrow( () -> pages.deletePage( COPY ), "the copy is not the attested page" );
        assertFalse( pages.pageExists( COPY ) );
        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );
        assertFalse( rows.find( cid ).orElseThrow().deleted() );
    }

    @Test
    void aPageFileThatLostItsCanonicalIdIsStillProtected() throws Exception {
        startWithVersions( 1 );
        approve( cid, PAGE, 1 );
        engine.saveTextUnfiltered( PAGE, "No frontmatter any more.\n" );

        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );
    }

    @Test
    void aConnectorKeepsARefusedDeleteForLaterAndRemovesThePageOnceReleased( @TempDir final Path source ) throws Exception {
        engine = start( true );
        pages = engine.getManager( PageManager.class );
        PostgresTestDb.truncate( "connector_synced_item", "connector_sync_state" );
        final DerivedPageSinkAdapter sink = new DerivedPageSinkAdapter( DerivedIngestionServiceFactory.build(
                engine, pages, engine.getManager( AttachmentManager.class ) ), pages::deletePage, "connector-sync" );
        final SyncStateStore store = new JdbcSyncStateStore( PostgresTestDb.createDataSource() );
        final SyncOrchestrator orchestrator = new SyncOrchestrator( store, sink );
        final SourceConnector connector = new FilesystemSourceConnector( "c1", source );
        // a second file stays: a source that reports nothing at all is treated as an outage
        Files.writeString( source.resolve( "kept.md" ), "Kept." );
        Files.writeString( source.resolve( "gone.md" ), "Going away." );
        assertEquals( 2, orchestrator.sync( connector ).created() );
        final String derived = store.pageNameFor( "c1", "file:gone.md" ).orElseThrow();
        try {
            // the id the save filter gives every page in a running wiki; this test engine does not wire it
            engine.saveText( derived, pages.getPureText( derived, -1 )
                    .replaceFirst( "^---\\R", "---\ncanonical_id: " + cid + "\n" ) );
            assertTrue( pages.getPureText( derived, -1 ).contains( "canonical_id: " + cid ), "test set-up" );
            final long approval = approve( cid, derived, pages.getPage( derived ).getVersion() );
            Files.delete( source.resolve( "gone.md" ) );

            final SyncReport refused = orchestrator.sync( connector );

            assertTrue( pages.pageExists( derived ), "the connector removed an attested page" );
            assertEquals( 0, refused.deleted(), "a refused delete is not a delete" );
            assertEquals( 1, refused.failed() );
            assertEquals( Optional.of( derived ), store.pageNameFor( "c1", "file:gone.md" ) );

            withdraw( approval, cid, derived );
            final SyncReport released = orchestrator.sync( connector );

            assertEquals( 1, released.deleted() );
            assertEquals( 0, released.failed() );
            assertFalse( pages.pageExists( derived ) );
            assertEquals( Optional.empty(), store.pageNameFor( "c1", "file:gone.md" ) );
        } finally {
            truncate();
            engine.deleteQuietly( derived, DerivedPage.pageNameFor( "kept.md" ) );
        }
    }

    @Test
    void removingAConnectorWithItsPagesKeepsTheAttestedPageAndSaysSo( @TempDir final Path source ) throws Exception {
        engine = start( true );
        pages = engine.getManager( PageManager.class );
        PostgresTestDb.truncate( "connector_synced_item", "connector_sync_state", "connector_configs" );
        final DataSource ds = PostgresTestDb.createDataSource();
        final DerivedPageSinkAdapter sink = new DerivedPageSinkAdapter( DerivedIngestionServiceFactory.build(
                engine, pages, engine.getManager( AttachmentManager.class ) ), pages::deletePage, "connector-sync" );
        final SyncStateStore store = new JdbcSyncStateStore( ds );
        Files.writeString( source.resolve( "plain.md" ), "Plain." );
        Files.writeString( source.resolve( "approved.md" ), "Approved." );
        assertEquals( 2, new SyncOrchestrator( store, sink ).sync( new FilesystemSourceConnector( "c1", source ) ).created() );
        final String attested = store.pageNameFor( "c1", "file:approved.md" ).orElseThrow();
        final String plain = store.pageNameFor( "c1", "file:plain.md" ).orElseThrow();
        final JdbcConnectorConfigStore configs = new JdbcConnectorConfigStore( ds );
        configs.upsert( new ConnectorConfigRow( "c1", "github", false, 0, "{}", null, null, null ) );
        final ConnectorConfigService service = new ConnectorConfigService( configs, store,
                Mockito.mock( CredentialStore.class ), Mockito.mock( ConnectorRuntime.class ),
                new ConnectorConfigService.PropertiesOrigin( Map.of(), Map.of(), Map.of() ),
                new ConnectorConfigService.Seams( pages::deletePage,
                        DerivedIngestionServiceFactory.orphanStamper( engine, pages ), c -> { }, id -> { } ),
                new Properties() );
        try {
            // the id the save filter gives every page in a running wiki; this test engine does not wire it
            engine.saveText( attested, pages.getPureText( attested, -1 )
                    .replaceFirst( "^---\\R", "---\ncanonical_id: " + cid + "\n" ) );
            assertTrue( pages.getPureText( attested, -1 ).contains( "canonical_id: " + cid ), "test set-up" );
            approveText( engine, cid, attested, pages.getPage( attested ).getVersion() );

            final ConnectorConfigService.DeleteResult result = service.delete( "c1", true );

            assertTrue( pages.pageExists( attested ), "removal destroyed an attested page" );
            assertFalse( pages.pageExists( plain ) );
            assertEquals( 1, result.pagesDeleted(), "a refused delete is not a delete" );
            assertEquals( 1, result.pagesKept() );
            assertEquals( List.of( new ConnectorConfigService.KeptPage( attested, "approved" ) ), result.keptPages() );
            assertTrue( configs.get( "c1" ).isEmpty() );
            assertTrue( store.items( "c1" ).isEmpty() );
            // Kept means what it means for a removal without pages: the page says its source is gone. Only
            // the frontmatter changed, so the approval still stands.
            assertTrue( pages.getPureText( attested, -1 ).contains( "derived_orphaned: true" ),
                    "a kept page still claims to be synced by the removed connector" );
            assertEquals( "approved", new ApprovalViews( engine.getManager( AttestationStore.class ), pages )
                    .summaries( List.of( cid ), false ).get( cid ).get( "state" ) );
        } finally {
            truncate();
            engine.deleteQuietly( attested, plain );
        }
    }

    /** DPA-25 end to end: approve, try each way the page manager destroys text, withdraw, delete. */
    @Test
    void approveTryEveryDeleteWithdrawThenDelete() throws Exception {
        startWithVersions( 2 );
        final long approval = approve( cid, PAGE, 2 );

        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );
        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE, "someone" ) );
        assertThrows( ProviderException.class, () -> pages.deletePage( pages.getPage( PAGE ) ) );
        assertThrows( ProviderException.class, () -> pages.deleteVersion( version( 2 ) ) );
        assertEquals( 2, pages.getVersionHistory( PAGE ).size() );

        withdraw( approval, cid, PAGE );
        pages.deleteVersion( version( 2 ) );
        pages.deletePage( PAGE );
        assertFalse( pages.pageExists( PAGE ) );
    }

    @Test
    void aDeleteIsRefusedWhenTheRecordsCannotBeRead() throws Exception {
        final FaultInjectingDataSource faulty = new FaultInjectingDataSource( PostgresTestDb.createDataSource() );
        engine = start( true, "VersioningFileProvider", faulty );
        save( 1 );
        faulty.reset();
        faulty.failOn( 1, new IllegalStateException( "the database is away" ) );

        assertThrows( ProviderException.class, () -> pages.deletePage( PAGE ) );
        assertTrue( pages.pageExists( PAGE ) );
        faulty.reset();
    }

    @Test
    void noDeleteConsultsAnythingWhileTheSettingIsOff() throws Exception {
        final DataSource untouched = Mockito.mock( DataSource.class );
        engine = start( false, "VersioningFileProvider", untouched );
        save( 2 );
        approve( cid, PAGE, 1 );

        pages.deleteVersion( version( 1 ) );
        pages.deletePage( PAGE );

        assertFalse( pages.pageExists( PAGE ) );
        Mockito.verifyNoInteractions( untouched );
    }

    @Test
    void aPageStoreWithoutHistoryLogsOneErrorAndTheFeatureIsOff() throws Exception {
        final DataSource untouched = Mockito.mock( DataSource.class );
        final List< LogEvent > events = new ArrayList<>();
        final AbstractAppender appender = new AbstractAppender( "capture", null, null, true, Property.EMPTY_ARRAY ) {
            @Override
            public void append( final LogEvent event ) {
                if ( event.getLevel().isMoreSpecificThan( Level.WARN ) ) {
                    events.add( event.toImmutable() );
                }
            }
        };
        appender.start();
        final Logger logger = ( Logger ) LogManager.getLogger( AttestationWiring.class );
        logger.addAppender( appender );
        try {
            engine = start( true, "FileSystemProvider", untouched );
            save( 1 );
            approve( cid, PAGE, 1 );
            pages.deletePage( PAGE );
        } finally {
            logger.removeAppender( appender );
        }

        assertEquals( 1, events.size(), events.toString() );
        final String message = events.get( 0 ).getMessage().getFormattedMessage();
        assertTrue( message.contains( "history" ) && message.contains( "FileSystemProvider" ), message );
        assertNull( engine.getManager( PageBodyStateService.class ) );
        assertFalse( pages.pageExists( PAGE ) );
        Mockito.verifyNoInteractions( untouched );
    }
}
