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

import com.github.f4b6a3.ulid.UlidCreator;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.cache.CachingManager;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.filters.FilterManager;
import com.wikantik.jdbc.testing.FaultInjectingDataSource;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.pagegraph.spine.DefaultStructuralIndexService;
import com.wikantik.pagegraph.subsystem.PageGraphWiringHelper;
import com.wikantik.persistence.subsystem.PersistenceSubsystem;
import com.wikantik.persistence.subsystem.PersistenceSubsystemFactory;
import com.wikantik.providers.CachingProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.sql.DataSource;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Optional;
import java.util.Properties;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code page_body_state} follows a page through the production hooks: a real engine, the structural index wired as
 * at boot, and real saves, deletes, renames, rebuilds and changes of the page file (DPA-24).
 */
@RequiresPostgres
class PageBodyStateKeptCurrentTest {

    private static final String PAGE = "BodyStatePage";
    private static final String BODY = "\n# Heading\n\nThe first body.\n";

    private TestEngine engine;
    private PageManager pageManager;
    private DefaultStructuralIndexService index;
    private PageBodyStateRepository rows;
    private String cid;

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "page_body_state" );
        rows = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
        cid = UlidCreator.getUlid().toString();
    }

    @AfterEach
    void tearDown() {
        if ( engine != null ) {
            engine.deleteQuietly( PAGE, "BodyStateRenamed", "BodyStateReferrer" );
            engine.stop();
        }
    }

    private void start( final boolean enabled, final DataSource attestationDs ) {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.pageProvider", "VersioningFileProvider" );
        props.setProperty( CachingManager.PROP_CACHE_ENABLE, "true" );
        props.setProperty( CachingProvider.PROP_WATCHER_ENABLED, "true" );
        props.setProperty( CachingProvider.PROP_WATCHER_INTERVAL, "1" );
        props.setProperty( "wikantik.watcher.internalSaveGuardMillis", "300" );
        if ( enabled ) {
            props.setProperty( "wikantik.attestation.enabled", "true" );
        }
        engine = TestEngine.build( props );
        final CoreSubsystem.Services core = CoreSubsystemBridge.fromLegacyEngine( engine );
        final PersistenceSubsystem.Services persistence = PersistenceSubsystemFactory.create(
                new PersistenceSubsystem.Deps( PostgresTestDb.createDataSource(), core.properties() ) );
        pageManager = engine.getManager( PageManager.class );
        index = PageGraphWiringHelper.wireStructuralSpine( engine.getWikiProperties(), persistence, core,
                pageManager, engine.getManager( FilterManager.class ), engine.getManager( ReferenceManager.class ),
                engine, AttestationWiring.bodyTracker( engine, engine.getWikiProperties(), attestationDs, pageManager ) );
        awaitBootRebuild();
    }

    /** The wiring rebuilds the index on its own thread; a test must not overlap it. */
    private static void awaitBootRebuild() {
        for ( final Thread t : Thread.getAllStackTraces().keySet() ) {
            if ( "structural-index-bootstrap".equals( t.getName() ) ) {
                assertDoesNotThrow( () -> t.join( 20_000 ) );
            }
        }
    }

    private void start() {
        start( true, PostgresTestDb.createDataSource() );
    }

    private String page( final String tags, final String body ) {
        return "---\ncanonical_id: " + cid + "\ntags: [" + tags + "]\n---\n" + body;
    }

    private PageBodyState row() {
        return rows.find( cid ).orElseThrow( () -> new AssertionError( "no page_body_state row for " + cid ) );
    }

    private String storedHash( final String name ) {
        return BodyHashes.bodyHash( pageManager.getPureText( pageManager.getPage( name ) ) );
    }

    private static void await( final String what, final BooleanSupplier done ) throws InterruptedException {
        final long end = System.currentTimeMillis() + 20_000;
        while ( !done.getAsBoolean() ) {
            assertTrue( System.currentTimeMillis() < end, "timed out waiting for " + what );
            Thread.sleep( 100 );
        }
    }

    private File pageFile() {
        return new File( engine.getWikiProperties().getProperty( "wikantik.fileSystemProvider.pageDir" ), PAGE + ".md" );
    }

    @Test
    void aBodySaveUpdatesTheRowAndAFrontmatterOnlySaveDoesNot() throws Exception {
        start();
        engine.saveText( PAGE, page( "one", BODY ) );
        final PageBodyState first = row();
        assertEquals( storedHash( PAGE ), first.bodyHash() );
        assertEquals( PAGE, first.slug() );
        assertEquals( 1, first.version() );
        assertFalse( first.deleted() );

        engine.saveText( PAGE, page( "two", BODY ) );
        final PageBodyState frontmatterOnly = row();
        assertEquals( first.seq(), frontmatterOnly.seq() );
        assertEquals( first.changedAt(), frontmatterOnly.changedAt() );
        assertEquals( first.bodyHash(), frontmatterOnly.bodyHash() );
        assertEquals( 2, frontmatterOnly.version() );

        engine.saveText( PAGE, page( "two", BODY + "\nMore.\n" ) );
        assertTrue( row().seq() > first.seq() );
        assertEquals( storedHash( PAGE ), row().bodyHash() );
    }

    @Test
    void aDeleteMarksTheRowAndTheSameIdCreatedAgainReusesIt() throws Exception {
        start();
        engine.saveText( PAGE, page( "one", BODY ) );
        final PageBodyState saved = row();

        pageManager.deletePage( PAGE );
        final PageBodyState deleted = row();
        assertTrue( deleted.deleted() );
        assertTrue( deleted.seq() > saved.seq() );

        engine.saveText( PAGE, page( "one", BODY ) );
        final PageBodyState again = row();
        assertFalse( again.deleted() );
        assertTrue( again.seq() > deleted.seq() );
        assertEquals( 1, rows.changedSince( 0, 10 ).size() );
    }

    @Test
    void aRenameMovesTheSlugAndKeepsTheHashAndSeq() throws Exception {
        start();
        engine.saveText( PAGE, page( "one", BODY ) );
        final PageBodyState saved = row();
        final Context context = Wiki.context().create( engine, pageManager.getPage( PAGE ) );

        engine.getPageSubsystem().pageRenamer().renamePage( context, PAGE, "BodyStateRenamed", false );

        final PageBodyState renamed = row();
        assertEquals( "BodyStateRenamed", renamed.slug() );
        assertEquals( saved.seq(), renamed.seq() );
        assertEquals( saved.bodyHash(), renamed.bodyHash() );
        assertFalse( renamed.deleted() );
    }

    @Test
    void aRenameThatRewritesAReferrersLinksUpdatesTheReferrersRow() throws Exception {
        start();
        final String referrerId = UlidCreator.getUlid().toString();
        engine.saveText( PAGE, page( "one", BODY ) );
        engine.saveText( "BodyStateReferrer",
                "---\ncanonical_id: " + referrerId + "\n---\nSee [it](" + PAGE + ").\n" );
        final PageBodyState before = rows.find( referrerId ).orElseThrow();
        final Context context = Wiki.context().create( engine, pageManager.getPage( PAGE ) );

        engine.getPageSubsystem().pageRenamer().renamePage( context, PAGE, "BodyStateRenamed", true );

        final PageBodyState after = rows.find( referrerId ).orElseThrow();
        assertEquals( storedHash( "BodyStateReferrer" ), after.bodyHash() );
        assertNotEquals( before.bodyHash(), after.bodyHash() );
        assertTrue( after.seq() > before.seq() );
    }

    @Test
    void aPageFileChangedOnDiskUpdatesTheRowAndOneRemovedMarksIt() throws Exception {
        start();
        engine.saveText( PAGE, page( "one", BODY ) );
        final PageBodyState saved = row();
        Thread.sleep( 1_500 );   // past the watcher's internal-save guard, and past the events of the save

        Files.writeString( pageFile().toPath(), page( "one", "\nEdited on disk.\n" ), StandardCharsets.UTF_8 );
        await( "the edit on disk to reach the row", () -> row().seq() > saved.seq() );
        assertEquals( BodyHashes.bodyHash( page( "one", "\nEdited on disk.\n" ) ), row().bodyHash() );

        final long edited = row().seq();
        Files.delete( pageFile().toPath() );
        await( "the removal on disk to reach the row", () -> row().deleted() );
        assertTrue( row().seq() > edited );
    }

    @Test
    void aRebuildCorrectsAWrongHashAndLeavesACorrectRowAlone() throws Exception {
        start();
        final String otherId = UlidCreator.getUlid().toString();
        final String goneId = UlidCreator.getUlid().toString();
        engine.saveText( PAGE, page( "one", BODY ) );
        engine.saveText( "BodyStateReferrer", "---\ncanonical_id: " + otherId + "\n---\nStays.\n" );
        rows.write( cid, PAGE, 1, "v1:wrong", false );
        rows.write( goneId, "NoSuchPage", 1, "v1:gone", false );
        final PageBodyState wrong = row();
        final PageBodyState correct = rows.find( otherId ).orElseThrow();
        final long latest = rows.latestSeq();

        index.rebuild();

        assertEquals( storedHash( PAGE ), row().bodyHash() );
        assertTrue( row().seq() > wrong.seq() );
        assertEquals( correct.seq(), rows.find( otherId ).orElseThrow().seq() );
        final PageBodyState gone = rows.find( goneId ).orElseThrow();
        assertTrue( gone.deleted() );
        assertTrue( gone.seq() > latest );
    }

    @Test
    void aRebuildMarksTheRowOfAPageThatStillExistsButNoLongerCarriesItsId() throws Exception {
        start();
        engine.saveText( PAGE, BODY );                       // the page is there, without a canonical id
        rows.write( cid, PAGE, 1, "v1:stale", false );       // a row left from when it carried one, unseen since
        final long latest = rows.latestSeq();

        index.rebuild();

        assertTrue( row().deleted(), "a row under a name whose page was read without that id is of no page" );
        assertTrue( row().seq() > latest );
    }

    @Test
    void aRebuildCreatesTheRowOfAPageSavedUnseenAndAPromotionPersistChecksRowsToo() throws Exception {
        start();
        engine.saveText( PAGE, page( "one", BODY ) );
        PostgresTestDb.truncate( "page_body_state" );
        index.rebuild();
        assertEquals( storedHash( PAGE ), row().bodyHash() );

        PostgresTestDb.truncate( "page_body_state" );
        assertTrue( index.vouchProjection() );
        index.persistOrRebuild();
        assertEquals( storedHash( PAGE ), row().bodyHash() );
    }

    @Test
    void aPageWithoutACanonicalIdGetsNoRow() throws Exception {
        start();
        engine.saveText( PAGE, BODY );
        index.rebuild();
        assertTrue( rows.changedSince( 0, 10 ).isEmpty() );
    }

    @Test
    void aFailedRowWriteNeverFailsTheSaveAndTheNextRebuildCorrectsIt() throws Exception {
        final FaultInjectingDataSource faulty = new FaultInjectingDataSource( PostgresTestDb.createDataSource() );
        start( true, faulty );
        faulty.reset();
        faulty.failOn( 1, new IllegalStateException( "the database is away" ) );

        assertDoesNotThrow( () -> engine.saveText( PAGE, page( "one", BODY ) ) );

        assertTrue( pageManager.pageExists( PAGE ) );
        assertEquals( Optional.empty(), rows.find( cid ) );
        faulty.reset();
        index.rebuild();
        assertEquals( storedHash( PAGE ), row().bodyHash() );
    }

    @Test
    void removingTheNewestVersionPutsTheRowBackOnTheTextThatIsNowCurrent() throws Exception {
        start();
        engine.saveText( PAGE, page( "one", BODY ) );
        final String firstHash = row().bodyHash();
        engine.saveText( PAGE, page( "one", BODY + "\nSecond.\n" ) );
        final PageBodyState second = row();

        pageManager.deleteVersion( pageManager.getPage( PAGE ) );

        assertEquals( firstHash, row().bodyHash() );
        assertTrue( row().seq() > second.seq() );
    }

    @Test
    void aStandbyRecordsNothing() {
        final DataSource untouched = Mockito.mock( DataSource.class );
        final PageBodyStateService standby = new PageBodyStateService(
                new PageBodyStateRepository( untouched ), name -> false, () -> false );

        standby.pageRead( PAGE, cid, 1, BODY );
        standby.pageGone( PAGE );
        final var check = standby.startCheck();
        check.pageRead( PAGE, cid, 1, BODY );
        check.finish();

        Mockito.verifyNoInteractions( untouched );
    }

    @Test
    void nothingRunsWhileTheSettingIsOff() throws Exception {
        final DataSource untouched = Mockito.mock( DataSource.class );
        start( false, untouched );

        engine.saveText( PAGE, page( "one", BODY ) );
        index.rebuild();
        final Context context = Wiki.context().create( engine, pageManager.getPage( PAGE ) );
        engine.getPageSubsystem().pageRenamer().renamePage( context, PAGE, "BodyStateRenamed", false );
        pageManager.deletePage( "BodyStateRenamed" );

        // The two changes that fire PAGE_STORE_CHANGED whatever the setting: a removed version and an edit on disk.
        engine.saveText( PAGE, page( "one", BODY ) );
        engine.saveText( PAGE, page( "one", BODY + "\nSecond.\n" ) );
        pageManager.deleteVersion( pageManager.getPage( PAGE ) );
        Thread.sleep( 1_500 );   // past the watcher's internal-save guard
        Files.writeString( pageFile().toPath(), page( "one", "\nEdited on disk.\n" ), StandardCharsets.UTF_8 );
        await( "the watcher to notice the edit on disk",
                () -> pageManager.getPureText( pageManager.getPage( PAGE ) ).contains( "Edited on disk." ) );

        Mockito.verifyNoInteractions( untouched );
        assertTrue( rows.changedSince( 0, 10 ).isEmpty() );
    }
}
