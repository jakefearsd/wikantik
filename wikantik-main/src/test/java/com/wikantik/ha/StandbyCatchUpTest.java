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
import com.wikantik.api.pagegraph.PageGraphNode;
import com.wikantik.api.pagegraph.PageGraphService;
import com.wikantik.api.pagegraph.PageGraphSnapshot;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.DatabasePolicy;
import com.wikantik.auth.authorize.DefaultGroupManager;
import com.wikantik.derived.ConnectorConfigService;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.pagegraph.DefaultPageGraphService;
import com.wikantik.providers.CachingProvider;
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
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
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

    private static final java.util.Set< String > BOOT_THREADS = java.util.Set.of( "structural-index-bootstrap",
            "wikantik-ontology-rebuild", "wikantik-drift-sweep" );

    private DataSource ds;
    private TestEngine engine;
    private HaRuntime runtime;
    private Path pageDir;

    @BeforeAll
    void startStandby() throws Exception {
        ds = PostgresTestDb.createDataSource();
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
        // Another container holds the lease far into the future, so this engine never leaves STANDBY.
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder='the-other-container', epoch=41, released=false, "
                + "hold=false, expires=now() + interval '1 hour', renewed=now() WHERE name='active'", ps -> { } );

        final Path root = Path.of( "target", "standby-catch-up-" + System.nanoTime() );
        pageDir = root.resolve( "pages" );
        Files.createDirectories( pageDir );
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.test.disable-clean-props", "true" );
        props.setProperty( "wikantik.fileSystemProvider.pageDir", pageDir.toString() );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", root.resolve( "attachments" ).toString() );
        props.setProperty( "wikantik.workDir", root.resolve( "work" ).toString() );
        props.setProperty( HaConfig.KEY_MODE, "lease" );
        props.setProperty( HaConfig.KEY_HOLDER_ID, "catch-up-under-test" );
        props.setProperty( HaConfig.KEY_PROBE, "http://127.0.0.1:1/api/health" ); // never probed by a standby
        // The engine's own catch-up takes its baseline at start and then waits an hour: each test drives its own.
        props.setProperty( HaConfig.KEY_REFRESH, "3600" );
        props.setProperty( CachingProvider.PROP_WATCHER_ENABLED, "false" );
        engine = new TestEngine( props );
        runtime = HaRuntime.current();
        assertSame( HaRole.STANDBY, runtime.role(), "the engine must boot as a standby" );
        awaitBootThreads();
    }

    @AfterAll
    void stopStandby() throws SQLException {
        try {
            engine.stop();
        } finally {
            Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, "
                    + "last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, "
                    + "expires=now(), renewed=now() WHERE name='active'", ps -> { } );
            TestJNDIContext.reset();
        }
    }

    @Test
    void theEngineWiresACatchUpOnItsOwnThread() {
        assertSame( runtime, HaRuntime.current(), "no other engine replaced the standby's runtime" );
        assertTrue( runtime.catchUp().isPresent(), "a lease-mode engine hands its catch-up to the runtime" );
        assertTrue( Thread.getAllStackTraces().keySet().stream()
                .anyMatch( t -> t.isAlive() && "wikantik-ha-catchup".equals( t.getName() ) ),
                "the catch-up runs on its own thread" );
    }

    @Test
    @Timeout( value = 2, unit = TimeUnit.MINUTES )
    void pageChangedOutsideIsFoundEverywhereAfterOneCatchUp() throws Exception {
        final StandbyCatchUp catchUp = new StandbyCatchUp( realDeps() );
        catchUp.runOnce();

        writePage( "CatchUpProbe", "article", "catchup-test", "The word quokkazanzibar appears only here." );
        writePage( "CatchUpHub", "hub", "catchup-test", "Start at [CatchUpProbe](CatchUpProbe)." );
        final StandbyCatchUp.Result result = catchUp.runOnce();

        assertEquals( 2, result.added(), result.toString() );
        assertEquals( 0, result.changed() + result.deleted(), result.toString() );
        Awaitility.await( "search finds the probe" ).atMost( 60, TimeUnit.SECONDS )
                .until( () -> searchHits( "quokkazanzibar" ).contains( "CatchUpProbe" ) );
        assertTrue( references().findReferrers( "CatchUpProbe" ).contains( "CatchUpHub" ) );
        final PageGraphSnapshot graph = engine.getManager( PageGraphService.class )
                .snapshot( com.wikantik.WikiSession.guestSession( engine ) ); // the pages carry no access rules
        assertTrue( edgeNames( graph ).contains( "CatchUpHub->CatchUpProbe" ), edgeNames( graph ).toString() );
        assertTrue( clusters().contains( "catchup-test" ) );
    }

    @Test
    @Timeout( value = 2, unit = TimeUnit.MINUTES )
    void deletedPageDisappears() throws Exception {
        final StandbyCatchUp catchUp = new StandbyCatchUp( realDeps() );
        catchUp.runOnce();
        writePage( "CatchUpDoomed", "hub", "catchup-doomed",
                "The word wombatcaravel appears only here, beside [CatchUpDoomTarget](CatchUpDoomTarget)." );
        assertEquals( 1, catchUp.runOnce().added() );
        Awaitility.await( "search finds the doomed page" ).atMost( 60, TimeUnit.SECONDS )
                .until( () -> searchHits( "wombatcaravel" ).contains( "CatchUpDoomed" ) );
        assertTrue( references().findReferrers( "CatchUpDoomTarget" ).contains( "CatchUpDoomed" ) );
        assertTrue( clusters().contains( "catchup-doomed" ) );

        Files.delete( pageDir.resolve( "CatchUpDoomed.md" ) );
        final StandbyCatchUp.Result result = catchUp.runOnce();

        assertEquals( 1, result.deleted(), result.toString() );
        Awaitility.await( "search forgets the doomed page" ).atMost( 60, TimeUnit.SECONDS )
                .until( () -> !searchHits( "wombatcaravel" ).contains( "CatchUpDoomed" ) );
        assertFalse( references().findReferrers( "CatchUpDoomTarget" ).contains( "CatchUpDoomed" ) );
        assertFalse( clusters().contains( "catchup-doomed" ) );
    }

    @Test
    void nothingRunsWhenNothingChanged() {
        final StructuralIndexService index = mock( StructuralIndexService.class,
                delegatesTo( engine.getManager( StructuralIndexService.class ) ) );
        final ChunkTableFingerprint steady = mock( ChunkTableFingerprint.class );
        when( steady.read() ).thenReturn( Optional.of( "steady" ) );
        final StandbyCatchUp.Deps real = realDeps();
        final StandbyCatchUp catchUp = new StandbyCatchUp( new StandbyCatchUp.Deps( real.realProvider(),
                real.watcher(), real.ontologyQueue(), index, real.pageGraph(), steady, null, null, null, null, null ) );
        catchUp.runOnce();

        assertEquals( new StandbyCatchUp.Result( 0, 0, 0, false ), catchUp.runOnce() );
        verify( index, never() ).rebuild();
    }

    @Test
    void chunkChangeReloadsTheIndexes() throws SQLException {
        final RefreshableChunkVectorIndex dense = mock( RefreshableChunkVectorIndex.class );
        when( dense.size() ).thenReturn( 5 );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        final StandbyCatchUp catchUp = new StandbyCatchUp( new StandbyCatchUp.Deps( realDeps().realProvider(),
                null, null, null, null, new ChunkTableFingerprint( ds ), dense, bm25, null, null, null ) );
        assertFalse( catchUp.runOnce().chunksReloaded(), "the first run records the fingerprint" );

        Jdbc.unguarded( ds ).update( "INSERT INTO kg_content_chunks (page_name, chunk_index, text, char_count, "
                + "token_count_estimate, content_hash) VALUES ('CatchUpChunkPage', 0, 'chunk text', 10, 3, 'h')",
                ps -> { } );
        try {
            assertTrue( catchUp.runOnce().chunksReloaded() );
            verify( dense, times( 1 ) ).reload();
            verify( bm25, times( 1 ) ).reload();
        } finally {
            Jdbc.unguarded( ds ).update( "DELETE FROM kg_content_chunks WHERE page_name = 'CatchUpChunkPage'", ps -> { } );
        }
    }

    @Test
    void firstRunReloadsAnEmptyDenseIndex() {
        final RefreshableChunkVectorIndex dense = mock( RefreshableChunkVectorIndex.class );
        when( dense.size() ).thenReturn( 0 );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        final ChunkTableFingerprint steady = mock( ChunkTableFingerprint.class );
        when( steady.read() ).thenReturn( Optional.of( "steady" ) );
        final StandbyCatchUp catchUp = new StandbyCatchUp( new StandbyCatchUp.Deps( realDeps().realProvider(),
                null, null, null, null, steady, dense, bm25, null, null, null ) );

        assertTrue( catchUp.runOnce().chunksReloaded(), "an empty dense index (its boot load failed) is reloaded" );
        assertFalse( catchUp.runOnce().chunksReloaded(), "and only once, while the chunk tables stay the same" );
        verify( dense, times( 1 ) ).reload();
        verify( bm25, times( 1 ) ).reload();
    }

    @Test
    void grantsAndGroupsRefreshEveryRun() throws Exception {
        final DatabasePolicy policy = mock( DatabasePolicy.class );
        final DefaultGroupManager groups = mock( DefaultGroupManager.class );
        final ConnectorConfigService connectors = mock( ConnectorConfigService.class );
        final StandbyCatchUp catchUp = new StandbyCatchUp( new StandbyCatchUp.Deps( realDeps().realProvider(),
                null, null, null, null, null, null, null, policy, groups, connectors ) );

        catchUp.runOnce();
        catchUp.runOnce();

        verify( policy, times( 2 ) ).refresh();
        verify( groups, times( 2 ) ).reload();
        verify( connectors, times( 2 ) ).rebuild();
    }

    @Test
    void oneFailingAreaDoesNotBlockTheOthers() throws Exception {
        final DatabasePolicy policy = mock( DatabasePolicy.class );
        doThrow( new IllegalStateException( "grants table gone" ) ).when( policy ).refresh();
        final DefaultGroupManager groups = mock( DefaultGroupManager.class );
        doThrow( new com.wikantik.auth.WikiSecurityException( "groups table gone" ) ).when( groups ).reload();
        final ConnectorConfigService connectors = mock( ConnectorConfigService.class );
        final StandbyCatchUp catchUp = new StandbyCatchUp( new StandbyCatchUp.Deps( realDeps().realProvider(),
                null, null, null, null, null, null, null, policy, groups, connectors ) );

        catchUp.runOnce();

        verify( groups ).reload();
        verify( connectors ).rebuild();
    }

    private StandbyCatchUp.Deps realDeps() {
        final CachingProvider provider = ( CachingProvider ) engine.getManager( PageManager.class ).getProvider();
        final com.wikantik.ontology.runtime.OntologyRuntime ontology =
                engine.getManager( com.wikantik.ontology.runtime.OntologyRuntime.class );
        return new StandbyCatchUp.Deps( provider.getRealProvider(), provider.externalChanges(),
                ontology == null ? null : ontology.pageSync(), engine.getManager( StructuralIndexService.class ),
                ( DefaultPageGraphService ) engine.getManager( PageGraphService.class ), new ChunkTableFingerprint( ds ),
                null, null, null, null, null );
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

    private static void awaitBootThreads() throws InterruptedException {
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
