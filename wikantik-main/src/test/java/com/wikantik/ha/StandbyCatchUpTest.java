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

        StandbyCatchUp.Deps build() {
            return new StandbyCatchUp.Deps( realProvider, watcher, ontologyQueue, structuralIndex, pageGraph,
                    chunkFingerprint, denseIndex, bm25Index, databasePolicy, groupManager, connectorConfig,
                    connectorFingerprint );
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
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( 90 );
        while ( System.nanoTime() < deadline ) {
            final boolean busy = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch( t -> t.isAlive() && BOOT_THREADS.contains( t.getName() ) );
            if ( !busy ) {
                return;
            }
            Thread.sleep( 100 );
        }
    }
}
