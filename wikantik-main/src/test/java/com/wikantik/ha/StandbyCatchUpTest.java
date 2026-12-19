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

import java.time.Duration;
import static org.awaitility.Awaitility.await;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.TestJNDIContext;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.pagegraph.ClusterSummary;
import com.wikantik.api.pagegraph.IndexHealth;
import com.wikantik.api.pagegraph.PageGraphNode;
import com.wikantik.api.pagegraph.PageGraphService;
import com.wikantik.api.pagegraph.PageGraphSnapshot;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.spi.Wiki;
import com.wikantik.audit.DefaultAuditService;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.DatabasePolicy;
import com.wikantik.auth.DefaultAuthorizationManager;
import com.wikantik.auth.authorize.DefaultGroupManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.derived.ConnectorConfigService;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.guard.WriteGuards;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.ontology.runtime.OntologyPageSyncQueue;
import com.wikantik.pagegraph.DefaultPageGraphService;
import com.wikantik.providers.CachingProvider;
import com.wikantik.providers.PageDirectoryWatcher;
import com.wikantik.search.SearchManager;
import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.RefreshableChunkVectorIndex;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;

import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A warm standby follows what the active container writes: a page written into the shared page folder, a chunk
 * written into the shared tables, and the grant, group and connector rows. The engine here boots in lease mode while
 * another holder owns the lease, so it stays standby; its directory watcher is off, so only the catch-up can see a
 * page changed behind its back.
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class StandbyCatchUpTest {

    private static final Set< String > BOOT_THREADS = Set.of( "structural-index-bootstrap",
            "wikantik-ontology-rebuild", "wikantik-drift-sweep" );

    private DataSource ds;
    private TestEngine engine;
    private HaRuntime runtime;
    private Path pageDir;

    @BeforeAll
    void startStandby() throws Exception {
        ds = bindDatabase();
        holdLeaseElsewhere( ds );
        final Path root = Path.of( "target", "standby-catch-up-" + System.nanoTime() );
        pageDir = root.resolve( "pages" );
        Files.createDirectories( pageDir );
        engine = new TestEngine( standbyProps( root, "catch-up-under-test" ) );
        runtime = HaRuntime.current();
        assertSame( HaRole.STANDBY, runtime.role(), "the engine must boot as a standby" );
        awaitBootThreads();
    }

    @AfterAll
    void stopStandby() throws SQLException {
        try {
            engine.stop();
        } finally {
            HaRuntime.resetForTests();   // the standby's shutdown leaves writing closed for good
            releaseLease( ds );
            TestJNDIContext.reset();
        }
    }

    /** Binds the test database as the wiki's DataSource. */
    static DataSource bindDatabase() throws Exception {
        final DataSource ds = PostgresTestDb.createDataSource();
        TestJNDIContext.initialize();
        final InitialContext initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            org.apache.logging.log4j.LogManager.getLogger( StandbyCatchUpTest.class )
                    .debug( "java:comp/env already bound: {}", e.getMessage() );
        }
        final javax.naming.Context ctx = ( javax.naming.Context ) initCtx.lookup( "java:comp/env" );
        try {
            ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        }
        return ds;
    }

    /** Another container holds the lease far into the future, so an engine started now never leaves STANDBY. */
    static void holdLeaseElsewhere( final DataSource ds ) throws SQLException {
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder='the-other-container', epoch=41, released=false, "
                + "hold=false, expires=now() + interval '1 hour', renewed=now() WHERE name='active'", ps -> { } );
    }

    static void releaseLease( final DataSource ds ) throws SQLException {
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, "
                + "last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, "
                + "expires=now(), renewed=now() WHERE name='active'", ps -> { } );
    }

    /** A lease-mode standby with its own folders, no watcher thread, an immediate Lucene updater, and an hour's refresh. */
    static Properties standbyProps( final Path root, final String holder ) {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.test.disable-clean-props", "true" );
        props.setProperty( "wikantik.fileSystemProvider.pageDir", root.resolve( "pages" ).toString() );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", root.resolve( "attachments" ).toString() );
        props.setProperty( "wikantik.workDir", root.resolve( "work" ).toString() );
        props.setProperty( "wikantik.lucene.initialdelay", "0" );
        props.setProperty( "wikantik.lucene.indexdelay", "0" );
        props.setProperty( HaConfig.KEY_MODE, "lease" );
        props.setProperty( HaConfig.KEY_HOLDER_ID, holder );
        props.setProperty( HaConfig.KEY_PROBE, "http://127.0.0.1:1/api/health" ); // never probed by a standby
        // The engine's own catch-up runs once at start and then waits an hour: each test drives its own.
        props.setProperty( HaConfig.KEY_REFRESH, "3600" );
        props.setProperty( CachingProvider.PROP_WATCHER_ENABLED, "false" );
        return props;
    }

    @Test
    void theEngineWiresACatchUpOnItsOwnThread() {
        assertSame( runtime, HaRuntime.current(), "no other engine replaced the standby's runtime" );
        assertTrue( runtime.catchUp().isPresent(), "a lease-mode engine hands its catch-up to the runtime" );
        assertTrue( Thread.getAllStackTraces().keySet().stream()
                .anyMatch( t -> t.isAlive() && "wikantik-ha-catchup".equals( t.getName() ) ),
                "the catch-up runs on its own thread" );
        assertNotNull( cachingProvider().bootListing(), "a lease-mode provider lists the store as it starts" );
    }

    @Test
    @Timeout( value = 2, unit = TimeUnit.MINUTES )
    void pageChangedOutsideIsFoundEverywhereAfterOneCatchUp() throws Exception {
        final StandbyCatchUp catchUp = new StandbyCatchUp( realDeps().build() );
        catchUp.runOnce();
        final PageGraphService pageGraph = engine.getManager( PageGraphService.class );
        assertFalse( edgeNames( pageGraph.snapshot( guest() ) ).contains( "CatchUpHub->CatchUpProbe" ),
                "the Page Graph snapshot is cached without the edge" );

        writePage( "CatchUpProbe", "article", "catchup-test", "The word quokkazanzibar appears only here." );
        writePage( "CatchUpHub", "hub", "catchup-test", "Start at [CatchUpProbe](CatchUpProbe)." );
        final long refusals = WriteGuards.refusals();
        final int queued = auditQueued();
        final StandbyCatchUp.Result result = catchUp.runOnce();
        assertEquals( refusals, WriteGuards.refusals(), "the catch-up attempted a shared write" );

        assertEquals( 2, result.added(), result.toString() );
        assertEquals( 0, result.changed() + result.deleted(), result.toString() );
        Awaitility.await( "search finds the probe" ).atMost( 30, TimeUnit.SECONDS )
                .until( () -> searchHits( "quokkazanzibar" ).contains( "CatchUpProbe" ) );
        assertTrue( references().findReferrers( "CatchUpProbe" ).contains( "CatchUpHub" ) );
        final PageGraphSnapshot graph = pageGraph.snapshot( guest() );
        assertTrue( edgeNames( graph ).contains( "CatchUpHub->CatchUpProbe" ), edgeNames( graph ).toString() );
        assertTrue( clusters().contains( "catchup-test" ) );
        assertEquals( queued, auditQueued(), "the catch-up queued audit entries" );
        assertEquals( refusals, WriteGuards.refusals(), "the re-processing attempted a shared write" );
    }

    @Test
    @Timeout( value = 2, unit = TimeUnit.MINUTES )
    void deletedPageDisappears() throws Exception {
        final StandbyCatchUp catchUp = new StandbyCatchUp( realDeps().build() );
        catchUp.runOnce();
        writePage( "CatchUpDoomed", "hub", "catchup-doomed",
                "The word wombatcaravel appears only here, beside [CatchUpDoomTarget](CatchUpDoomTarget)." );
        assertEquals( 1, catchUp.runOnce().added() );
        Awaitility.await( "search finds the doomed page" ).atMost( 30, TimeUnit.SECONDS )
                .until( () -> searchHits( "wombatcaravel" ).contains( "CatchUpDoomed" ) );
        assertTrue( references().findReferrers( "CatchUpDoomTarget" ).contains( "CatchUpDoomed" ) );
        assertTrue( clusters().contains( "catchup-doomed" ) );

        Files.delete( pageDir.resolve( "CatchUpDoomed.md" ) );
        final long refusals = WriteGuards.refusals();
        final int queued = auditQueued();
        final StandbyCatchUp.Result result = catchUp.runOnce();

        assertEquals( 1, result.deleted(), result.toString() );
        Awaitility.await( "search forgets the doomed page" ).atMost( 30, TimeUnit.SECONDS )
                .until( () -> !searchHits( "wombatcaravel" ).contains( "CatchUpDoomed" ) );
        assertFalse( references().findReferrers( "CatchUpDoomTarget" ).contains( "CatchUpDoomed" ) );
        assertFalse( clusters().contains( "catchup-doomed" ) );
        assertEquals( queued, auditQueued(), "the catch-up queued audit entries" );
        assertEquals( refusals, WriteGuards.refusals(), "the catch-up attempted a shared write" );
    }

    @Test
    void aPageChangedBeforeTheFirstRunIsCaughtWhenSeededWithTheBootListing() throws Exception {
        final StandbyCatchUp.Deps deps = realDeps().build();
        final PageListingSnapshot bootListing = PageListingSnapshot.capture( deps.realProvider() );
        writePage( "CatchUpDuringBoot", "article", "catchup-boot", "Written while this container was booting." );

        final StandbyCatchUp.Result first = new StandbyCatchUp( deps, bootListing ).runOnce();

        assertEquals( 1, first.added(), first.toString() );
        assertTrue( clusters().contains( "catchup-boot" ) );
    }

    @Test
    void nothingRunsWhenNothingChanged() {
        final StructuralIndexService index = mock( StructuralIndexService.class,
                delegatesTo( engine.getManager( StructuralIndexService.class ) ) );
        final Builder b = realDeps();
        b.structuralIndex = index;
        b.chunkFingerprint = steadyChunks();
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce();

        assertEquals( new StandbyCatchUp.Result( 0, 0, 0, false ), catchUp.runOnce() );
        verify( index, never() ).rebuild();
    }

    @Test
    void chunkChangeReloadsTheIndexes() throws SQLException {
        final Builder b = providerOnly();
        b.chunkFingerprint = new ChunkTableFingerprint( ds );
        b.denseIndex = denseIndex( 5, true );
        b.bm25Index = bm25Index( true );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        assertTrue( catchUp.runOnce().chunksReloaded(), "the first run reloads once" );
        assertFalse( catchUp.runOnce().chunksReloaded(), "then only when the chunk tables change" );

        Jdbc.unguarded( ds ).update( "INSERT INTO kg_content_chunks (page_name, chunk_index, text, char_count, "
                + "token_count_estimate, content_hash) VALUES ('CatchUpChunkPage', 0, 'chunk text', 10, 3, 'h')",
                ps -> { } );
        try {
            assertTrue( catchUp.runOnce().chunksReloaded() );
            verify( b.denseIndex, times( 2 ) ).reload();
            verify( b.bm25Index, times( 2 ) ).reload();
        } finally {
            Jdbc.unguarded( ds ).update( "DELETE FROM kg_content_chunks WHERE page_name = 'CatchUpChunkPage'", ps -> { } );
        }
    }

    /**
     * O5 step 1 on the real tables and a real BM25 index: the promotion's final pass does not reload what the
     * standby's last pass reloaded; it applies only the chunk written since.
     */
    @Test
    void thePromotionAppliesOnlyTheChunksWrittenSinceTheLastReload() throws SQLException {
        final Builder b = providerOnly();
        b.chunkFingerprint = new ChunkTableFingerprint( ds );
        b.bm25Index = org.mockito.Mockito.spy( LuceneBm25ChunkIndex.fromDataSource( ds,
                LuceneBm25ChunkIndex.analyzerFor( "standard" ) ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        try {
            insertChunk( "PromotionChunkPage", 0, "consumed by the standby reload" );
            catchUp.runOnce();
            insertChunk( "PromotionChunkPage", 1, "written after it zebracrossing" );

            assertTrue( catchUp.runFinal( false ).chunksReloaded(), "the new chunk was applied" );

            verify( b.bm25Index, times( 1 ) ).reload();
            assertEquals( 1, b.bm25Index.topKChunks( "zebracrossing", 5 ).size(), "and is searchable" );
        } finally {
            Jdbc.unguarded( ds ).update( "DELETE FROM kg_content_chunks WHERE page_name = 'PromotionChunkPage'", ps -> { } );
        }
    }

    private void insertChunk( final String page, final int index, final String text ) throws SQLException {
        Jdbc.unguarded( ds ).update( "INSERT INTO kg_content_chunks (page_name, chunk_index, text, char_count, "
                + "token_count_estimate, content_hash) VALUES (?, ?, ?, 10, 3, ?)", ps -> {
                    ps.setString( 1, page );
                    ps.setInt( 2, index );
                    ps.setString( 3, text );
                    ps.setString( 4, "h" + index );
                } );
    }

    @Test
    void theFirstRunReloadsTheChunkIndexesOnce() {
        // Chunks written between the boot load and the first pass are in the tables but not the indexes.
        final Builder b = providerOnly();
        b.chunkFingerprint = steadyChunks();
        b.denseIndex = denseIndex( 7, true );
        b.bm25Index = bm25Index( true );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );

        assertTrue( catchUp.runOnce().chunksReloaded(), "the first run reloads the chunk indexes" );
        assertFalse( catchUp.runOnce().chunksReloaded(), "and only once, while the chunk tables stay the same" );
        verify( b.denseIndex, times( 1 ) ).reload();
        verify( b.bm25Index, times( 1 ) ).reload();
    }

    @Test
    void aSuccessfulDenseReloadSettlesEvenIfTheIndexStaysEmpty() {
        // The only embeddings are for another model (left from a model switch, or mid re-embed): the index stays
        // empty after a reload that worked, and must not be reloaded on every pass.
        final Builder b = providerOnly();
        b.chunkFingerprint = steadyChunks();
        b.denseIndex = denseIndex( 0, true );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );

        catchUp.runOnce();
        catchUp.runOnce();
        catchUp.runOnce();

        verify( b.denseIndex, times( 1 ) ).reload();
    }

    @Test
    void aFailedAreaIsRetriedOnTheNextRun() throws Exception {
        final Builder b = providerOnly();
        b.watcher = mock( PageDirectoryWatcher.class );
        when( b.watcher.processExternalChange( "CatchUpRetried" ) ).thenReturn( false, true );
        b.structuralIndex = mock( StructuralIndexService.class );
        when( b.structuralIndex.health() ).thenReturn( health( IndexHealth.Status.DEGRADED ),
                health( IndexHealth.Status.UP ) );
        b.chunkFingerprint = steadyChunks();
        b.denseIndex = mock( RefreshableChunkVectorIndex.class );
        when( b.denseIndex.size() ).thenReturn( 0, 7 );
        when( b.denseIndex.reload() ).thenReturn( false, true );
        b.connectorConfig = mock( ConnectorConfigService.class );
        doThrow( new IllegalStateException( "connector table locked" ) ).doNothing().when( b.connectorConfig ).rebuild();
        b.connectorFingerprint = mock( ConnectorConfigFingerprint.class );
        when( b.connectorFingerprint.read() ).thenReturn( Optional.of( "before" ), Optional.of( "after" ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce(); // the first run's dense reload and connector rebuild fail
        writePage( "CatchUpRetried", "article", "catchup-retried", "Its first re-processing fails." );

        catchUp.runOnce(); // both are retried; the page and the structural rebuild fail
        catchUp.runOnce(); // and are retried
        catchUp.runOnce(); // nothing is owed any more

        verify( b.watcher, times( 2 ) ).processExternalChange( "CatchUpRetried" );
        verify( b.structuralIndex, times( 2 ) ).rebuild();
        verify( b.denseIndex, times( 2 ) ).reload();
        verify( b.connectorConfig, times( 2 ) ).rebuild();
    }

    @Test
    void grantsAndGroupsRefreshEveryRun() throws Exception {
        final Builder b = providerOnly();
        b.databasePolicy = mock( DatabasePolicy.class );
        b.groupManager = mock( DefaultGroupManager.class );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );

        catchUp.runOnce();
        catchUp.runOnce();

        verify( b.databasePolicy, times( 2 ) ).refresh();
        verify( b.groupManager, times( 2 ) ).reload();
    }

    @Test
    void connectorsRebuildOnTheFirstRunAndWhenTheirSettingsChange() throws SQLException {
        final Builder b = providerOnly();
        b.connectorConfig = mock( ConnectorConfigService.class );
        b.connectorFingerprint = new ConnectorConfigFingerprint( ds );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce();
        catchUp.runOnce();
        verify( b.connectorConfig, times( 1 ) ).rebuild(); // a change made while this container booted is caught

        Jdbc.unguarded( ds ).update( "INSERT INTO connector_configs (connector_id, connector_type, config) "
                + "VALUES ('catch-up-probe', 'web', '{}')", ps -> { } );
        try {
            catchUp.runOnce();
            catchUp.runOnce();
            verify( b.connectorConfig, times( 2 ) ).rebuild();
        } finally {
            Jdbc.unguarded( ds ).update( "DELETE FROM connector_configs WHERE connector_id = 'catch-up-probe'", ps -> { } );
        }
    }

    @Test
    void oneFailingAreaDoesNotBlockTheOthers() throws Exception {
        final Builder b = providerOnly();
        b.databasePolicy = mock( DatabasePolicy.class );
        doThrow( new IllegalStateException( "grants table gone" ) ).when( b.databasePolicy ).refresh();
        b.groupManager = mock( DefaultGroupManager.class );
        doThrow( new com.wikantik.auth.WikiSecurityException( "groups table gone" ) ).when( b.groupManager ).reload();
        b.bm25Index = bm25Index( true );
        b.chunkFingerprint = mock( ChunkTableFingerprint.class );
        when( b.chunkFingerprint.read() ).thenReturn( Optional.of( "a" ), Optional.of( "b" ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce();

        catchUp.runOnce();

        verify( b.groupManager, times( 2 ) ).reload();
        verify( b.bm25Index, times( 2 ) ).reload();
    }

    @Test
    void theOntologyQueueHearsSavesAndDeletes() throws Exception {
        final Builder b = providerOnly();
        b.ontologyQueue = mock( OntologyPageSyncQueue.class );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce();

        writePage( "CatchUpOntology", "article", "catchup-ontology", "Projected into the local ontology store." );
        catchUp.runOnce();
        verify( b.ontologyQueue ).saved( "CatchUpOntology" );

        Files.delete( pageDir.resolve( "CatchUpOntology.md" ) );
        catchUp.runOnce();
        verify( b.ontologyQueue ).deleted( "CatchUpOntology" );
    }

    @Test
    void aPageThatKeepsFailingWarnsOnceThenLogsAtDebug() throws Exception {
        final Builder b = providerOnly();
        b.watcher = mock( PageDirectoryWatcher.class );
        when( b.watcher.processExternalChange( "CatchUpStuck" ) ).thenReturn( false );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce();
        writePage( "CatchUpStuck", "article", "catchup-stuck", "Its re-processing always fails." );
        try {
            final List< org.apache.logging.log4j.core.LogEvent > events = catchUpLog( () -> {
                catchUp.runOnce();
                catchUp.runOnce();
                catchUp.runOnce();
            } ).stream().filter( e -> e.getMessage().getFormattedMessage().contains( "CatchUpStuck" ) ).toList();

            verify( b.watcher, times( 3 ) ).processExternalChange( "CatchUpStuck" ); // still retried
            assertEquals( List.of( "WARN", "DEBUG", "DEBUG" ),
                    events.stream().map( e -> e.getLevel().name() ).toList(), events.toString() );
        } finally {
            Files.deleteIfExists( pageDir.resolve( "CatchUpStuck.md" ) );
        }
    }

    @Test
    @Timeout( value = 30, unit = TimeUnit.SECONDS )
    void aQueuedPassDoesNotRunOnceTheContainerIsActive() throws Exception {
        final Builder b = providerOnly();
        b.databasePolicy = mock( DatabasePolicy.class );
        final CountDownLatch inPass = new CountDownLatch( 1 );
        final CountDownLatch release = new CountDownLatch( 1 );
        doAnswer( inv -> {
            inPass.countDown();
            release.await();
            return null;
        } ).doNothing().when( b.databasePolicy ).refresh();
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        final AtomicBoolean standby = new AtomicBoolean( true );
        final AtomicReference< Optional< StandbyCatchUp.Result > > queued = new AtomicReference<>();

        final Thread promotion = new Thread( catchUp::runOnce, "promotion-pass" );
        promotion.start();
        assertTrue( inPass.await( 10, TimeUnit.SECONDS ) );
        final Thread periodic = new Thread( () -> queued.set( catchUp.runIfStandby( standby::get ) ), "periodic-pass" );
        periodic.start();
        Awaitility.await().atMost( 10, TimeUnit.SECONDS ).until( () -> periodic.getState() == Thread.State.BLOCKED );
        standby.set( false ); // promotion finished while the periodic pass waited for the lock
        release.countDown();
        promotion.join( 10_000 );
        periodic.join( 10_000 );

        assertEquals( Optional.empty(), queued.get() );
        verify( b.databasePolicy, times( 1 ) ).refresh();
    }

    @Test
    void aStoppedCatchUpRunsNothing() throws Exception {
        final Builder b = providerOnly();
        b.databasePolicy = mock( DatabasePolicy.class );
        b.watcher = mock( PageDirectoryWatcher.class );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build() );
        catchUp.runOnce();
        writePage( "CatchUpAfterStop", "article", "catchup-stop", "Written as the container stops." );

        catchUp.requestStop();
        catchUp.runOnce();

        verify( b.databasePolicy, times( 1 ) ).refresh();
        verify( b.watcher, never() ).processExternalChange( anyString() );
    }

    // ---- saved page listing (D3.7) -------------------------------------------------------------------------------

    @Test
    void firstRunDiffsAgainstSavedListing( @org.junit.jupiter.api.io.TempDir final Path workDir ) throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        PageListingSnapshot.of( List.of( stubPage( "A", 1 ), stubPage( "B", 1 ), stubPage( "C", 1 ) ) ).save( file );
        final Builder b = stubbedStore( stubPage( "A", 2 ), stubPage( "B", 1 ), stubPage( "D", 1 ) );
        // The boot listing already shows today's store; only the saved listing knows what happened while down.
        final PageListingSnapshot boot = PageListingSnapshot.of( List.of( stubPage( "A", 2 ), stubPage( "B", 1 ),
                stubPage( "D", 1 ) ) );

        final StandbyCatchUp.Result first = new StandbyCatchUp( b.build(), boot, file ).runOnce();

        assertEquals( new StandbyCatchUp.Result( 1, 1, 1, false ), first );
        verify( b.watcher ).processExternalChange( "A" );
        verify( b.watcher ).processExternalChange( "D" );
        verify( b.watcher ).processExternalDelete( "C" );
        verify( b.watcher, never() ).processExternalChange( "B" );
        verify( b.ontologyQueue ).saved( "A" );
        verify( b.ontologyQueue ).saved( "D" );
        verify( b.ontologyQueue ).deleted( "C" );
    }

    @Test
    void withNoSavedListingTheBootListingIsTheBaseline( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Builder b = stubbedStore( stubPage( "A", 2 ) );
        final PageListingSnapshot boot = PageListingSnapshot.of( List.of( stubPage( "A", 1 ) ) );

        final StandbyCatchUp.Result first = new StandbyCatchUp( b.build(), boot,
                PageListingSnapshot.savedFile( workDir ) ).runOnce();

        assertEquals( 1, first.changed() );
    }

    @Test
    void successfulPagePassSavesTheListingOnALaterRun( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 2 ), stubPage( "D", 1 ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(),
                PageListingSnapshot.of( List.of( stubPage( "A", 1 ) ) ), file );

        catchUp.runOnce();
        assertFalse( Files.exists( file ), "the run that queued the re-processing does not save: its updates may "
                + "still be queued" );

        catchUp.runOnce();
        assertEquals( PageListingSnapshot.of( List.of( stubPage( "A", 2 ), stubPage( "D", 1 ) ) ),
                PageListingSnapshot.load( file ).orElseThrow() );
    }

    @Test
    void theListingIsHeldWhileUpdatesAreStillQueued( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 2 ) );
        final java.util.concurrent.atomic.AtomicBoolean idle = new java.util.concurrent.atomic.AtomicBoolean( false );
        b.queuesIdle = idle::get;
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(),
                PageListingSnapshot.of( List.of( stubPage( "A", 1 ) ) ), file );

        catchUp.runOnce();
        catchUp.runOnce();
        catchUp.runOnce();
        assertFalse( Files.exists( file ), "queues busy: nothing saved" );

        final com.wikantik.api.core.Page a3 = stubPage( "A", 3 );
        when( b.realProvider.getAllPages() ).thenReturn( List.of( a3 ) );
        idle.set( true );
        catchUp.runOnce();

        assertEquals( PageListingSnapshot.of( List.of( stubPage( "A", 2 ) ) ),
                PageListingSnapshot.load( file ).orElseThrow(),
                "what was saved is the earlier snapshot, whose updates have flushed, not the newest one" );
    }

    @Test
    void failedPagePassSavesNothing( @org.junit.jupiter.api.io.TempDir final Path workDir ) throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 2 ) );
        when( b.watcher.processExternalChange( "A" ) ).thenReturn( false );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(),
                PageListingSnapshot.of( List.of( stubPage( "A", 1 ) ) ), file );

        catchUp.runOnce();
        catchUp.runOnce();
        assertFalse( Files.exists( file ), "an owed page means the indexes do not yet reflect the listing" );

        when( b.watcher.processExternalChange( "A" ) ).thenReturn( true );
        catchUp.runOnce();
        catchUp.runOnce();
        assertTrue( Files.exists( file ), "saved once the owed page went through" );
    }

    @Test
    void noListingFileMeansNothingIsReadOrWritten( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Builder b = stubbedStore( stubPage( "A", 2 ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(),
                PageListingSnapshot.of( List.of( stubPage( "A", 1 ) ) ) );

        assertEquals( 1, catchUp.runOnce().changed() );
        catchUp.runOnce();
        catchUp.saveCurrentListing( java.time.Duration.ofSeconds( 1 ) );

        assertTrue( PageListingSnapshot.load( PageListingSnapshot.savedFile( workDir ) ).isEmpty() );
        try ( var files = Files.list( workDir ) ) {
            assertEquals( 0, files.count(), "nothing was written under the work dir" );
        }
    }

    @Test
    void saveCurrentListingSavesNothingWhileWorkIsOwed( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 2 ) );
        when( b.watcher.processExternalChange( "A" ) ).thenReturn( false );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(),
                PageListingSnapshot.of( List.of( stubPage( "A", 1 ) ) ), file );
        catchUp.runOnce();

        catchUp.saveCurrentListing( java.time.Duration.ofSeconds( 1 ) );

        assertFalse( Files.exists( file ), "page A is still owed, so the store's listing is not what the indexes reflect" );
    }

    @Test
    void saveCurrentListingWaitsForIdleQueuesWithinItsBudget( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 2 ) );
        final java.util.concurrent.atomic.AtomicInteger checks = new java.util.concurrent.atomic.AtomicInteger();
        b.queuesIdle = () -> false;
        final StandbyCatchUp busy = new StandbyCatchUp( b.build(), null, file );
        final long t0 = System.nanoTime();
        busy.saveCurrentListing( java.time.Duration.ofMillis( 400 ) );
        final long tookMs = ( System.nanoTime() - t0 ) / 1_000_000L;
        assertFalse( Files.exists( file ), "queues never idle: nothing saved" );
        assertTrue( tookMs < 1_500, "the wait is bounded by the budget: " + tookMs + " ms" );

        b.queuesIdle = () -> checks.incrementAndGet() > 3;
        new StandbyCatchUp( b.build(), null, file ).saveCurrentListing( java.time.Duration.ofSeconds( 3 ) );
        assertTrue( Files.exists( file ), "queues idle within the budget: saved" );
    }

    @Test
    void theSavedListingIsTheOneCapturedBeforeTheOtherSlotWrote( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "P", 2 ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(), null, file );

        final java.util.function.Consumer< java.time.Duration > save = catchUp.captureListingForSave();
        final com.wikantik.api.core.Page p3 = stubPage( "P", 3 );   // the promoting slot writes after our release
        when( b.realProvider.getAllPages() ).thenReturn( List.of( p3 ) );
        save.accept( java.time.Duration.ofSeconds( 1 ) );

        assertEquals( PageListingSnapshot.of( List.of( stubPage( "P", 2 ) ) ),
                PageListingSnapshot.load( file ).orElseThrow(), "P v3 was not applied by this slot's indexes" );
    }

    @Test
    void anUnchangedListingIsNotWrittenAgain( @org.junit.jupiter.api.io.TempDir final Path workDir ) throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 1 ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(), null, file );
        catchUp.saveCurrentListing( java.time.Duration.ofSeconds( 1 ) );
        final java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis( 1_000L );
        Files.setLastModifiedTime( file, old );

        catchUp.saveCurrentListing( java.time.Duration.ofSeconds( 1 ) );

        assertEquals( old, Files.getLastModifiedTime( file ), "same listing: the file is left alone" );
    }

    @Test
    void saveCurrentListingWritesTheStoreAsItIsNow( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Builder b = stubbedStore( stubPage( "A", 3 ), stubPage( "E", 1 ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( b.build(), null, file );

        catchUp.saveCurrentListing( java.time.Duration.ofSeconds( 1 ) );

        assertEquals( PageListingSnapshot.of( List.of( stubPage( "A", 3 ), stubPage( "E", 1 ) ) ),
                PageListingSnapshot.load( file ).orElseThrow() );
    }

    @Test
    void ofSourcesLoadsTheSavedListingFromTheWorkDir( @org.junit.jupiter.api.io.TempDir final Path workDir )
            throws Exception {
        PageListingSnapshot.of( List.of( stubPage( "Ghost", 1 ) ) ).save( PageListingSnapshot.savedFile( workDir ) );
        final PageManager pages = mock( PageManager.class );
        when( pages.getProvider() ).thenReturn( cachingProvider() );

        final StandbyCatchUp catchUp = StandbyCatchUp.of( new StandbyCatchUp.Sources( pages, null, null, null, null,
                null, null, null, null, null, null ), workDir );

        assertTrue( catchUp.runOnce().deleted() >= 1, "Ghost is in the saved listing but not in the store" );
    }

    private static com.wikantik.api.core.Page stubPage( final String name, final int version ) {
        final com.wikantik.api.core.Page p = mock( com.wikantik.api.core.Page.class );
        when( p.getName() ).thenReturn( name );
        when( p.getVersion() ).thenReturn( version );
        when( p.getLastModified() ).thenReturn( new java.util.Date( 1_000L ) );
        return p;
    }

    /** A catch-up whose page store lists exactly {@code pages}, with a watcher and ontology queue that succeed. */
    private static Builder stubbedStore( final com.wikantik.api.core.Page... pages ) throws Exception {
        final Builder b = new Builder();
        b.realProvider = mock( com.wikantik.api.providers.PageProvider.class );
        when( b.realProvider.getAllPages() ).thenReturn( List.of( pages ) );
        b.watcher = mock( PageDirectoryWatcher.class );
        when( b.watcher.processExternalChange( anyString() ) ).thenReturn( true );
        when( b.watcher.processExternalDelete( anyString() ) ).thenReturn( true );
        b.ontologyQueue = mock( OntologyPageSyncQueue.class );
        return b;
    }

    /** Mutable stand-in for the twelve-part {@link StandbyCatchUp.Deps}. */
    private static final class Builder {
        com.wikantik.api.providers.PageProvider realProvider;
        PageDirectoryWatcher watcher;
        OntologyPageSyncQueue ontologyQueue;
        StructuralIndexService structuralIndex;
        DefaultPageGraphService pageGraph;
        ChunkTableFingerprint chunkFingerprint;
        RefreshableChunkVectorIndex denseIndex;
        LuceneBm25ChunkIndex bm25Index;
        DatabasePolicy databasePolicy;
        DefaultGroupManager groupManager;
        ConnectorConfigService connectorConfig;
        ConnectorConfigFingerprint connectorFingerprint;
        java.util.function.BooleanSupplier queuesIdle;

        StandbyCatchUp.Deps build() {
            return new StandbyCatchUp.Deps( realProvider, watcher, ontologyQueue, structuralIndex, pageGraph,
                    chunkFingerprint, denseIndex, bm25Index, databasePolicy, groupManager, connectorConfig,
                    connectorFingerprint, queuesIdle );
        }
    }

    private CachingProvider cachingProvider() {
        return ( CachingProvider ) engine.getManager( PageManager.class ).getProvider();
    }

    private Builder providerOnly() {
        final Builder b = new Builder();
        b.realProvider = cachingProvider().getRealProvider();
        return b;
    }

    /** The engine's own collaborators, as {@link StandbyCatchUp.Deps#of} derives them (the connectors left out). */
    private Builder realDeps() {
        final CachingProvider provider = cachingProvider();
        final com.wikantik.ontology.runtime.OntologyRuntime ontology =
                engine.getManager( com.wikantik.ontology.runtime.OntologyRuntime.class );
        final Builder b = new Builder();
        b.realProvider = provider.getRealProvider();
        b.watcher = provider.externalChanges();
        b.ontologyQueue = ontology == null ? null : ontology.pageSync();
        b.structuralIndex = engine.getManager( StructuralIndexService.class );
        b.pageGraph = ( DefaultPageGraphService ) engine.getManager( PageGraphService.class );
        b.chunkFingerprint = new ChunkTableFingerprint( ds );
        b.databasePolicy = engine.getManager( AuthorizationManager.class ) instanceof DefaultAuthorizationManager a
                ? a.getDatabasePolicy() : null;
        b.groupManager = engine.getManager( GroupManager.class ) instanceof DefaultGroupManager g ? g : null;
        return b;
    }

    private static ChunkTableFingerprint steadyChunks() {
        final ChunkTableFingerprint steady = mock( ChunkTableFingerprint.class );
        when( steady.read() ).thenReturn( Optional.of( "steady" ) );
        return steady;
    }

    private static RefreshableChunkVectorIndex denseIndex( final int size, final boolean reloads ) {
        final RefreshableChunkVectorIndex dense = mock( RefreshableChunkVectorIndex.class );
        when( dense.size() ).thenReturn( size );
        when( dense.reload() ).thenReturn( reloads );
        return dense;
    }

    private static LuceneBm25ChunkIndex bm25Index( final boolean reloads ) {
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        when( bm25.reload() ).thenReturn( reloads );
        return bm25;
    }

    private static IndexHealth health( final IndexHealth.Status status ) {
        return new IndexHealth( status, 0, 0, Instant.now(), Instant.now(), 0L, 0L );
    }

    /** Every event {@link StandbyCatchUp} logs, DEBUG included, while {@code r} runs. */
    private static List< org.apache.logging.log4j.core.LogEvent > catchUpLog( final Runnable r ) {
        final List< org.apache.logging.log4j.core.LogEvent > got =
                java.util.Collections.synchronizedList( new java.util.ArrayList<>() );
        final org.apache.logging.log4j.core.appender.AbstractAppender appender =
                new org.apache.logging.log4j.core.appender.AbstractAppender( "catchUpLog", null, null, true,
                        org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY ) {
                    @Override
                    public void append( final org.apache.logging.log4j.core.LogEvent e ) {
                        got.add( e.toImmutable() );
                    }
                };
        appender.start();
        final org.apache.logging.log4j.core.LoggerContext ctx =
                ( org.apache.logging.log4j.core.LoggerContext ) org.apache.logging.log4j.LogManager.getContext( false );
        final org.apache.logging.log4j.core.config.Configuration cfg = ctx.getConfiguration();
        final String name = StandbyCatchUp.class.getName();
        final org.apache.logging.log4j.core.config.LoggerConfig previous = cfg.getLoggers().get( name );
        final org.apache.logging.log4j.core.config.LoggerConfig own = new org.apache.logging.log4j.core.config
                .LoggerConfig( name, org.apache.logging.log4j.Level.DEBUG, false );
        own.addAppender( appender, org.apache.logging.log4j.Level.DEBUG, null );
        cfg.addLogger( name, own );
        ctx.updateLoggers();
        try {
            r.run();
        } finally {
            cfg.removeLogger( name );
            if ( previous != null ) {
                cfg.addLogger( name, previous );
            }
            ctx.updateLoggers();
            appender.stop();
        }
        return List.copyOf( got );
    }

    private int auditQueued() {
        return ( ( DefaultAuditService ) engine.getAuditService() ).queued();
    }

    private com.wikantik.api.core.Session guest() {
        return com.wikantik.WikiSession.guestSession( engine ); // the pages carry no access rules
    }

    private void writePage( final String name, final String type, final String cluster, final String body )
            throws java.io.IOException {
        final String canonicalId = ( "01JCATCHUP" + name.toUpperCase( java.util.Locale.ROOT ) + "0".repeat( 26 ) )
                .substring( 0, 26 );
        Files.writeString( pageDir.resolve( name + ".md" ), "---\ncanonical_id: " + canonicalId + "\ntype: " + type
                + "\ncluster: " + cluster + "\nsummary: A page the active container wrote while this one was standby\n"
                + "---\n# " + name + "\n\n" + body + "\n", StandardCharsets.UTF_8 );
    }

    private Set< String > searchHits( final String word ) throws Exception {
        final Context ctx = Wiki.context().create( engine, HttpMockFactory.createHttpRequest(),
                ContextEnum.PAGE_VIEW.getRequestContext() );
        final Collection< SearchResult > hits = engine.getManager( SearchManager.class ).findPages( word, ctx );
        return hits == null ? Set.of()
                : hits.stream().map( r -> r.getPage().getName() ).collect( Collectors.toSet() );
    }

    private ReferenceManager references() {
        return engine.getManager( ReferenceManager.class );
    }

    private Set< String > clusters() {
        return engine.getManager( StructuralIndexService.class ).listClusters().stream()
                .map( ClusterSummary::name ).collect( Collectors.toSet() );
    }

    private static Set< String > edgeNames( final PageGraphSnapshot graph ) {
        final Map< String, String > names = graph.nodes().stream()
                .filter( n -> n.name() != null )
                .collect( Collectors.toMap( PageGraphNode::id, PageGraphNode::name, ( a, b ) -> a ) );
        return graph.edges().stream()
                .map( e -> names.get( e.source() ) + "->" + names.get( e.target() ) )
                .collect( Collectors.toSet() );
    }

    static void awaitBootThreads() throws InterruptedException {
        await().atMost( Duration.ofSeconds( 90 ) ).pollInterval( Duration.ofMillis( 20 ) )
                .until( () -> Thread.getAllStackTraces().keySet().stream()
                        .noneMatch( t -> t.isAlive() && BOOT_THREADS.contains( t.getName() ) ) );
    }
}
