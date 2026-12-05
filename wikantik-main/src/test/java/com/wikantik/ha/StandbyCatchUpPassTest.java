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

import com.wikantik.api.core.Page;
import com.wikantik.api.pagegraph.IndexHealth;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.DatabasePolicy;
import com.wikantik.auth.authorize.DefaultGroupManager;
import com.wikantik.derived.ConnectorConfigService;
import com.wikantik.pagegraph.DefaultPageGraphService;
import com.wikantik.providers.PageDirectoryWatcher;
import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.RefreshableChunkVectorIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The catch-up's pass shapes, on stubbed collaborators (no engine, no database): the promotion's final pass, which
 * reloads the chunk indexes beside the page work and can leave the structural rebuild to the deferred persist, and
 * the periodic standby pass, which stops between areas once the container is no longer a standby.
 */
class StandbyCatchUpPassTest {

    // ---- the final pass: chunk reloads beside the page work ------------------------------------------------------

    @Test
    @Timeout( value = 30, unit = TimeUnit.SECONDS )
    void theFinalPassReloadsTheChunkIndexesWhileThePagesAreReprocessed() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        final CountDownLatch reloading = new CountDownLatch( 1 );
        when( s.dense.reload() ).thenAnswer( inv -> {
            reloading.countDown();
            return true;
        } );
        // The page waits for the dense reload to start: run one after the other, it never sees it and fails.
        when( s.watcher.processExternalChange( "A" ) ).thenAnswer( inv -> reloading.await( 5, TimeUnit.SECONDS ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        final StandbyCatchUp.Result result = catchUp.runFinal( false );

        assertEquals( 1, result.changed() );
        assertTrue( result.chunksReloaded() );
        catchUp.runOnce();
        verify( s.watcher, times( 1 ) ).processExternalChange( "A" );   // not owed: it ran beside the reload
        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
    }

    @Test
    @Timeout( value = 30, unit = TimeUnit.SECONDS )
    void theFinalPassReturnsOnlyOnceTheChunkReloadsHaveFinished() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final CountDownLatch inReload = new CountDownLatch( 1 );
        final CountDownLatch letGo = new CountDownLatch( 1 );
        when( s.bm25.reload() ).thenAnswer( inv -> {
            inReload.countDown();
            return letGo.await( 20, TimeUnit.SECONDS );
        } );
        final StandbyCatchUp catchUp = s.catchUp( null );
        final AtomicReference< StandbyCatchUp.Result > got = new AtomicReference<>();
        final Thread promotion = new Thread( () -> got.set( catchUp.runFinal( false ) ), "final-pass" );
        promotion.start();

        assertTrue( inReload.await( 10, TimeUnit.SECONDS ) );
        verify( s.groups, org.mockito.Mockito.timeout( 10_000 ) ).reload();   // the page-side work is done
        promotion.join( 300 );
        assertTrue( promotion.isAlive(), "the final pass must wait for the BM25 reload" );
        letGo.countDown();
        promotion.join( 10_000 );

        assertFalse( promotion.isAlive() );
        assertTrue( got.get().chunksReloaded() );
    }

    @Test
    void aChunkReloadThatFailsInTheFinalPassStaysOwed() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        when( s.dense.reload() ).thenReturn( false, true );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( false );
        catchUp.runOnce();
        catchUp.runOnce();

        verify( s.dense, times( 2 ) ).reload();   // owed after the failure, settled by the retry
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.watcher, times( 1 ) ).processExternalChange( "A" );
    }

    @Test
    void aChunkAreaThatThrowsInTheFinalPassIsSurfacedOnceThePagesRan() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        when( s.fingerprint.read() ).thenThrow( new IllegalStateException( "chunk tables unreadable" ) )
                .thenReturn( Optional.of( "steady" ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        final IllegalStateException e = assertThrows( IllegalStateException.class, () -> catchUp.runFinal( false ) );

        assertEquals( "chunk tables unreadable", e.getMessage() );
        verify( s.watcher, times( 1 ) ).processExternalChange( "A" );
        verify( s.groups, times( 1 ) ).reload();
        verify( s.dense, never() ).reload();
        assertTrue( catchUp.runOnce().chunksReloaded(), "the chunk reloads stay owed" );
        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
    }

    @Test
    void aPageAreaThatThrowsInTheFinalPassIsSurfacedOnceTheChunksJoined() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        org.mockito.Mockito.doThrow( new AssertionError( "linkage" ) ).doNothing().when( s.policy ).refresh();
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        final AssertionError e = assertThrows( AssertionError.class, () -> catchUp.runFinal( false ) );

        assertEquals( "linkage", e.getMessage() );
        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
        assertFalse( catchUp.runOnce().chunksReloaded(), "the chunk reloads settled despite the page-side throw" );
    }

    @Test
    void aPageThatFailsInTheFinalPassStaysOwed() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        when( s.watcher.processExternalChange( "A" ) ).thenReturn( false, true );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( false );
        catchUp.runOnce();

        verify( s.watcher, times( 2 ) ).processExternalChange( "A" );
        verify( s.dense, times( 1 ) ).reload();
    }

    @Test
    void whenTheChunkThreadCannotStartTheFinalPassReloadsInline() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.chunkThreadsForTests( r -> new Thread( r ) {
            @Override
            public void start() {
                throw new OutOfMemoryError( "unable to create native thread" );
            }
        } );

        try ( com.wikantik.testing.LogCapture log = new com.wikantik.testing.LogCapture( Alongside.class,
                org.apache.logging.log4j.Level.WARN ) ) {
            final StandbyCatchUp.Result result = catchUp.runFinal( false );

            assertTrue( result.chunksReloaded() );
            assertEquals( 1, result.changed() );
            assertEquals( 1, log.at( org.apache.logging.log4j.Level.WARN ).size(), log.events().toString() );
        }
        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.watcher, times( 1 ) ).processExternalChange( "A" );
        assertFalse( catchUp.runOnce().chunksReloaded(), "nothing owed: the inline reloads settled" );
    }

    // ---- the final pass: the structural rebuild left to the deferred persist -------------------------------------

    @Test
    void aDeferredRebuildReplacesTheFinalPasssOwnAndALaterDrainStillSavesItsListing( @TempDir final Path workDir )
            throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Stubs s = new Stubs( page( "A", 2 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), file );

        catchUp.runFinal( true );
        verify( s.structural, never() ).rebuild();
        catchUp.captureListingForSave().accept( Duration.ofSeconds( 1 ) );
        assertFalse( Files.exists( file ), "the structural rebuild is owed until the deferred persist has run" );

        s.structural.rebuild();                       // the deferred structural-index-persist task
        catchUp.settleDeferredStructure( true );
        catchUp.captureListingForSave().accept( Duration.ofSeconds( 1 ) );

        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.graph, times( 1 ) ).invalidateCache();
        final InOrder order = inOrder( s.structural, s.graph );
        order.verify( s.structural ).rebuild();
        order.verify( s.graph ).invalidateCache();
        assertEquals( PageListingSnapshot.of( List.of( page( "A", 2 ) ) ), PageListingSnapshot.load( file ).orElseThrow(),
                "the drain saves the listing the indexes reflect" );
    }

    @Test
    void aFailedDeferredPersistLeavesTheRebuildToTheCatchUp() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runFinal( true );

        catchUp.settleDeferredStructure( false );     // the persist task threw

        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.graph, times( 1 ) ).invalidateCache();
        catchUp.runOnce();
        verify( s.structural, times( 1 ) ).rebuild();  // nothing owed any more
    }

    @Test
    void aDeferredPersistThatLeftTheIndexDegradedIsRebuiltAgain() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        when( s.structural.health() ).thenReturn( health( IndexHealth.Status.DEGRADED ), health( IndexHealth.Status.UP ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runFinal( true );

        catchUp.settleDeferredStructure( true );       // it ran, but could not list the pages

        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.graph, times( 1 ) ).invalidateCache();
    }

    @Test
    void aFailedRebuildAfterAFailedPersistStaysOwed( @TempDir final Path workDir ) throws Exception {
        final Path file = PageListingSnapshot.savedFile( workDir );
        final Stubs s = new Stubs( page( "A", 2 ) );
        when( s.structural.health() ).thenReturn( health( IndexHealth.Status.DEGRADED ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), file );
        catchUp.runFinal( true );

        catchUp.settleDeferredStructure( false );
        catchUp.captureListingForSave().accept( Duration.ofSeconds( 1 ) );

        verify( s.graph, never() ).invalidateCache();
        assertFalse( Files.exists( file ), "a structural index that never rebuilt is not saved as current" );
    }

    @Test
    void withNothingOwedSettlingTheDeferredStructureDoesNothing() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runFinal( true );

        catchUp.settleDeferredStructure( false );

        verify( s.structural, never() ).rebuild();
    }

    @Test
    void withoutADeferredRebuildTheFinalPassRebuildsTheStructureItself() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( false );

        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.graph, times( 1 ) ).invalidateCache();
    }

    // ---- the periodic pass stops between areas once the container left STANDBY ------------------------------------

    @Test
    void aStandbyPassStopsBetweenAreasOnceTheRoleChanges() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final AtomicBoolean standby = new AtomicBoolean( true );
        doAnswer( inv -> {
            standby.set( false );                       // an acquire lands while the grants refresh
            return null;
        } ).doNothing().when( s.policy ).refresh();
        final StandbyCatchUp catchUp = s.catchUp( null );

        assertTrue( catchUp.runIfStandby( standby::get ).isPresent() );
        verify( s.groups, never() ).reload();
        verify( s.connectors, never() ).rebuild();

        catchUp.runFinal( false );                      // the promotion's pass does what was skipped
        verify( s.groups, times( 1 ) ).reload();
        verify( s.connectors, times( 1 ) ).rebuild();
    }

    @Test
    void theSkippedPagesStayOwedForTheFinalPass() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ), page( "B", 2 ) );
        final AtomicBoolean standby = new AtomicBoolean( true );
        when( s.watcher.processExternalChange( "A" ) ).thenAnswer( inv -> {
            standby.set( false );
            return true;
        } );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), page( "B", 1 ) );

        catchUp.runIfStandby( standby::get );
        verify( s.watcher, never() ).processExternalChange( "B" );
        verify( s.structural, never() ).rebuild();
        verify( s.dense, never() ).reload();

        catchUp.runFinal( false );
        verify( s.watcher, times( 1 ) ).processExternalChange( "A" );
        verify( s.watcher, times( 1 ) ).processExternalChange( "B" );
        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.dense, times( 1 ) ).reload();
    }

    @Test
    void aPageSkippedByAHaltedPassIsNotCountedAsFailing() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ), page( "B", 2 ) );
        final AtomicBoolean standby = new AtomicBoolean( true );
        when( s.watcher.processExternalChange( "A" ) ).thenAnswer( inv -> {
            standby.set( false );
            return true;
        } );
        when( s.watcher.processExternalChange( "B" ) ).thenReturn( false );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), page( "B", 1 ) );
        catchUp.runIfStandby( standby::get );          // B skipped, never tried

        try ( com.wikantik.testing.LogCapture log = new com.wikantik.testing.LogCapture( StandbyCatchUp.class,
                org.apache.logging.log4j.Level.DEBUG ) ) {
            catchUp.runFinal( false );                  // B's first real failure

            final List< String > levels = log.events().stream()
                    .filter( e -> e.getMessage().getFormattedMessage().contains( "page re-processing of B" ) )
                    .map( e -> e.getLevel().name() ).toList();
            assertEquals( List.of( "WARN" ), levels, "a first failure warns: the skip was not a failure" );
        }
    }

    @Test
    void aStandbyPassThatStaysStandbyRunsEveryArea() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( null );

        catchUp.runIfStandby( () -> true );

        verify( s.policy ).refresh();
        verify( s.groups ).reload();
        verify( s.connectors ).rebuild();
        verify( s.dense ).reload();
    }

    @Test
    void theStandbyCheckOfOnePassDoesNotStopTheNext() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( null );
        catchUp.runIfStandby( () -> true );
        final AtomicBoolean standby = new AtomicBoolean( true );
        doAnswer( inv -> {
            standby.set( false );
            return null;
        } ).when( s.policy ).refresh();
        catchUp.runIfStandby( standby::get );

        catchUp.runOnce();                              // a later pass is not stopped by the earlier one's check

        verify( s.groups, times( 2 ) ).reload();
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Every collaborator stubbed to succeed; the page store lists {@code pages}. */
    private static final class Stubs {
        final PageProvider provider = mock( PageProvider.class );
        final PageDirectoryWatcher watcher = mock( PageDirectoryWatcher.class );
        final StructuralIndexService structural = mock( StructuralIndexService.class );
        final DefaultPageGraphService graph = mock( DefaultPageGraphService.class );
        final ChunkTableFingerprint fingerprint = mock( ChunkTableFingerprint.class );
        final RefreshableChunkVectorIndex dense = mock( RefreshableChunkVectorIndex.class );
        final LuceneBm25ChunkIndex bm25 = mock( LuceneBm25ChunkIndex.class );
        final DatabasePolicy policy = mock( DatabasePolicy.class );
        final DefaultGroupManager groups = mock( DefaultGroupManager.class );
        final ConnectorConfigService connectors = mock( ConnectorConfigService.class );
        final ConnectorConfigFingerprint connectorFingerprint = mock( ConnectorConfigFingerprint.class );

        Stubs( final Page... pages ) throws Exception {
            when( provider.getAllPages() ).thenReturn( List.of( pages ) );
            when( watcher.processExternalChange( anyString() ) ).thenReturn( true );
            when( watcher.processExternalDelete( anyString() ) ).thenReturn( true );
            when( structural.health() ).thenReturn( health( IndexHealth.Status.UP ) );
            when( fingerprint.read() ).thenReturn( Optional.of( "steady" ) );
            when( dense.reload() ).thenReturn( true );
            when( bm25.reload() ).thenReturn( true );
            when( connectorFingerprint.read() ).thenReturn( Optional.of( "steady" ) );
        }

        StandbyCatchUp catchUp( final Page... baseline ) {
            return catchUp( baseline == null ? null : listing( baseline ), null );
        }

        StandbyCatchUp catchUp( final Page baseline, final Path listingFile ) {
            return catchUp( listing( baseline ), listingFile );
        }

        private StandbyCatchUp catchUp( final PageListingSnapshot baseline, final Path listingFile ) {
            return new StandbyCatchUp( new StandbyCatchUp.Deps( provider, watcher, null, structural, graph, fingerprint,
                    dense, bm25, policy, groups, connectors, connectorFingerprint, null ), baseline, listingFile );
        }

        private static PageListingSnapshot listing( final Page... pages ) {
            final List< Page > all = new ArrayList<>();
            for ( final Page p : pages ) {
                if ( p != null ) all.add( p );
            }
            return all.isEmpty() ? null : PageListingSnapshot.of( all );
        }
    }

    private static Page page( final String name, final int version ) {
        final Page p = mock( Page.class );
        when( p.getName() ).thenReturn( name );
        when( p.getVersion() ).thenReturn( version );
        when( p.getLastModified() ).thenReturn( new Date( 1_000L ) );
        return p;
    }

    private static IndexHealth health( final IndexHealth.Status status ) {
        return new IndexHealth( status, 0, 0, Instant.now(), Instant.now(), 0L, 0L );
    }
}
