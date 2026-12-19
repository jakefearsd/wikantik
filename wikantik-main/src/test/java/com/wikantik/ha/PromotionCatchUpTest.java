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
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.DatabasePolicy;
import com.wikantik.auth.authorize.DefaultGroupManager;
import com.wikantik.derived.ConnectorConfigService;
import com.wikantik.pagegraph.DefaultPageGraphService;
import com.wikantik.pagegraph.spine.DefaultStructuralIndexService;
import com.wikantik.providers.PageDirectoryWatcher;
import com.wikantik.search.hybrid.LuceneBm25ChunkIndex;
import com.wikantik.search.hybrid.RefreshableChunkVectorIndex;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A promotion does not repeat the work its standby has just finished (O5 step 1). The chunk indexes are compared,
 * row by row, with the listing their last SUCCESSFUL reload consumed (read before that reload read the rows): no
 * difference means no reload, a difference is applied in place, and an index whose last reload failed, or that never
 * reloaded, or whose difference is too large, reloads in full. The structural index is re-indexed in place for the
 * pages changed since the last successful rebuild, and vouched for so the deferred persist writes its rows without
 * re-parsing the corpus; when that change set is unknown the deferred persist rebuilds in full, as before.
 */
class PromotionCatchUpTest {

    private static final UUID X = UUID.fromString( "00000000-0000-0000-0000-00000000000a" );
    private static final UUID Y = UUID.fromString( "00000000-0000-0000-0000-00000000000b" );
    private static final UUID Z = UUID.fromString( "00000000-0000-0000-0000-00000000000c" );

    // ---- the chunk indexes ----------------------------------------------------------------------------------------

    @Test
    void aPromotionWhoseLastCatchUpConsumedTheCurrentTablesDoesNotReloadAgain() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final ChunkTableListing tables = listing( X, 1L, Y, 1L );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( tables ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();                               // the standby's reload, consuming {@code tables}

        catchUp.runFinal( true );

        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.dense ).applyDelta( Set.of() );        // nothing changed: only the sweep for vanished chunks
        verify( s.bm25 ).applyDelta( Set.of() );
    }

    @Test
    void aPromotionAfterAChangeItHasNotConsumedAppliesThatChangeWithoutAReload() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L, Y, 1L ) ),
                Optional.of( listing( X, 1L, Y, 2L, Z, 1L ) ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();

        assertTrue( catchUp.runFinal( true ).chunksReloaded(), "the indexes were brought current" );

        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.dense ).applyDelta( Set.of( Y, Z ) );
        verify( s.bm25 ).applyDelta( Set.of( Y, Z ) );
    }

    @Test
    void aPromotionAfterAFailedCatchUpReloadsThatIndexInFull() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ) );
        when( s.dense.reload() ).thenReturn( false, true );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();                               // the dense reload fails; the BM25 one succeeds

        catchUp.runFinal( true );

        verify( s.dense, times( 2 ) ).reload();
        verify( s.dense, never() ).applyDelta( anyCollection() );
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.bm25 ).applyDelta( Set.of() );
    }

    @Test
    void aPromotionAfterAReloadThatThrewReloadsThatIndexInFull() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ) );
        when( s.bm25.reload() ).thenThrow( new IllegalStateException( "index writer broke" ) ).thenReturn( true );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();

        catchUp.runFinal( true );

        verify( s.bm25, times( 2 ) ).reload();
        verify( s.bm25, never() ).applyDelta( anyCollection() );
        verify( s.dense ).applyDelta( Set.of() );
    }

    @Test
    void aPromotionMidPassCatchesEachIndexUpFromWhatItLastConsumed() throws Exception {
        // The handover of 2026-12-18 (C1): the standby's pass reloaded the dense index, the lease was acquired before
        // it reached BM25, and writes landed meanwhile. Each index catches up from its own last successful reload.
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.read() ).thenReturn( Optional.of( "f0" ), Optional.of( "f1" ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ),
                Optional.of( listing( X, 2L ) ), Optional.of( listing( X, 2L, Y, 1L ) ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();                               // both consume {X:1}
        final AtomicBoolean standby = new AtomicBoolean( true );
        when( s.dense.reload() ).thenAnswer( inv -> {
            standby.set( false );                        // the lease is acquired during the dense reload
            return true;
        } );
        catchUp.runIfStandby( standby::get );            // dense consumes {X:2}; BM25 is not reached

        catchUp.runFinal( true );

        verify( s.dense, times( 2 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.dense ).applyDelta( Set.of( Y ) );
        verify( s.bm25 ).applyDelta( Set.of( X, Y ) );
    }

    @Test
    void aDifferenceThatCannotBeAppliedFallsBackToAFullReload() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ),
                Optional.of( listing( X, 2L ) ) );
        when( s.dense.applyDelta( anyCollection() ) ).thenReturn( false );
        when( s.bm25.applyDelta( anyCollection() ) ).thenThrow( new IllegalStateException( "no searcher" ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();

        catchUp.runFinal( true );

        verify( s.dense, times( 2 ) ).reload();
        verify( s.bm25, times( 2 ) ).reload();
    }

    @Test
    void aDifferenceTooLargeToApplyReloadsInFull() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final Map< UUID, Long > many = new HashMap<>();
        for ( int i = 0; i <= SharedTablesCatchUp.MAX_DELTA; i++ ) {
            many.put( UUID.randomUUID(), 1L );
        }
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ),
                Optional.of( ChunkTableListing.of( many ) ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();

        catchUp.runFinal( true );

        verify( s.dense, times( 2 ) ).reload();
        verify( s.dense, never() ).applyDelta( anyCollection() );
    }

    @Test
    void aPromotionThatCannotListTheTablesReloadsInFull() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ), Optional.empty() );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();

        catchUp.runFinal( true );

        verify( s.dense, times( 2 ) ).reload();
        verify( s.bm25, times( 2 ) ).reload();
        verify( s.dense, never() ).applyDelta( anyCollection() );
    }

    @Test
    void aReloadWithoutAListingLeavesTheIndexUnaccountedForAtPromotion() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.empty(), Optional.of( listing( X, 1L ) ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();                               // reloaded, but nothing says what it consumed

        catchUp.runFinal( true );

        verify( s.dense, times( 2 ) ).reload();
        verify( s.bm25, times( 2 ) ).reload();
    }

    @Test
    void aPromotionBeforeAnyCatchUpReloadsInFull() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( true );

        verify( s.dense, times( 1 ) ).reload();
        verify( s.bm25, times( 1 ) ).reload();
        verify( s.dense, never() ).applyDelta( anyCollection() );
    }

    @Test
    void aPeriodicPassAfterThePromotionsCatchUpOwesNothing() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.fingerprint.listing() ).thenReturn( Optional.of( listing( X, 1L ) ),
                Optional.of( listing( X, 2L ) ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runOnce();
        catchUp.runFinal( true );

        assertFalse( catchUp.runOnce().chunksReloaded() );
        verify( s.dense, times( 1 ) ).reload();
    }

    // ---- the structural index ---------------------------------------------------------------------------------------

    @Test
    void thePromotionReindexesOnlyThePagesChangedSinceTheLastPassAndVouchesForTheIndex() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ), page( "B", 1 ), page( "C", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), page( "B", 1 ), page( "D", 1 ) );

        catchUp.runFinal( true );

        verify( s.structural ).refreshPage( "A" );
        verify( s.structural ).refreshPage( "C" );
        verify( s.structural, never() ).refreshPage( "B" );
        verify( s.structural ).dropPage( "D" );
        verify( s.structural ).vouchProjection();
        verify( s.structural, never() ).rebuild();
        catchUp.settleDeferredStructure( true );         // the deferred persist ran
        verify( s.graph ).invalidateCache();
        verify( s.structural, never() ).rebuild();
    }

    @Test
    void withNoPageChangedThePromotionVouchesWithoutReindexing() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( true );

        verify( s.structural, never() ).refreshPage( anyString() );
        verify( s.structural ).vouchProjection();
    }

    @Test
    void thePromotionCoversEveryPageChangedSinceTheLastSuccessfulRebuild() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ), page( "B", 1 ), page( "C", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), page( "B", 1 ), page( "C", 1 ) );
        catchUp.runOnce();                               // A changed: rebuilt in full, so A is settled
        final List< Page > bChanged = List.of( page( "A", 2 ), page( "B", 2 ), page( "C", 1 ) );
        when( s.provider.getAllPages() ).thenReturn( bChanged );
        when( s.structural.health() ).thenReturn( health( IndexHealth.Status.DEGRADED ) );
        catchUp.runOnce();                               // B changed: the rebuild fails, so B stays owed
        when( s.structural.health() ).thenReturn( health( IndexHealth.Status.UP ) );
        final List< Page > cChanged = List.of( page( "A", 2 ), page( "B", 2 ), page( "C", 2 ) );
        when( s.provider.getAllPages() ).thenReturn( cChanged );

        catchUp.runFinal( true );                        // C changed too

        verify( s.structural, never() ).refreshPage( "A" );
        verify( s.structural ).refreshPage( "B" );
        verify( s.structural ).refreshPage( "C" );
        verify( s.structural ).vouchProjection();
    }

    @Test
    void withoutAPageBaselineThePromotionLeavesTheFullRebuildToThePersist() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        final StandbyCatchUp catchUp = s.catchUp( ( Page ) null );

        catchUp.runFinal( true );

        verify( s.structural, never() ).vouchProjection();
    }

    @Test
    void whenThePromotionCannotListThePagesItLeavesTheFullRebuildToThePersist() throws Exception {
        final Stubs s = new Stubs( page( "A", 1 ) );
        when( s.provider.getAllPages() ).thenThrow( new com.wikantik.api.exceptions.ProviderException( "store down" ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( true );

        verify( s.structural, never() ).vouchProjection();
    }

    @Test
    void aPageThatFailsToReindexLeavesTheFullRebuildToThePersist() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ), page( "B", 2 ) );
        when( s.structural.refreshPage( "A" ) ).thenReturn( false );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), page( "B", 1 ) );

        catchUp.runFinal( true );

        verify( s.structural, never() ).vouchProjection();
    }

    /** B5: a page whose external change could not be processed is still owed, so the index is not vouched for. */
    @Test
    void aPageWhoseExternalChangeFailedLeavesTheFullRebuildToThePersist() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ), page( "B", 2 ) );
        when( s.watcher.processExternalChange( "A" ) ).thenThrow( new IllegalStateException( "provider read failed" ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ), page( "B", 1 ) );

        catchUp.runFinal( true );

        verify( s.structural, never() ).vouchProjection();
    }

    @Test
    void tooManyChangedPagesLeaveTheFullRebuildToThePersist() throws Exception {
        final List< Page > before = new ArrayList<>();
        final List< Page > after = new ArrayList<>();
        for ( int i = 0; i <= StructureCatchUp.MAX_PAGES_IN_PLACE; i++ ) {
            before.add( page( "P" + i, 1 ) );
            after.add( page( "P" + i, 2 ) );
        }
        final Stubs s = new Stubs( after.toArray( new Page[ 0 ] ) );
        final StandbyCatchUp catchUp = s.catchUp( before.toArray( new Page[ 0 ] ) );

        catchUp.runFinal( true );

        verify( s.structural, never() ).refreshPage( anyString() );
        verify( s.structural, never() ).vouchProjection();
    }

    @Test
    void aFailedPersistAfterAVouchIsSettledByAFullRebuild() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );
        catchUp.runFinal( true );

        catchUp.settleDeferredStructure( false );        // the deferred persist threw

        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.graph ).invalidateCache();
    }

    @Test
    void withoutADeferredPersistTheFinalPassStillRebuildsInFull() throws Exception {
        final Stubs s = new Stubs( page( "A", 2 ) );
        final StandbyCatchUp catchUp = s.catchUp( page( "A", 1 ) );

        catchUp.runFinal( false );

        verify( s.structural, times( 1 ) ).rebuild();
        verify( s.structural, never() ).vouchProjection();
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private static ChunkTableListing listing( final Object... idsAndSignatures ) {
        final Map< UUID, Long > m = new HashMap<>();
        for ( int i = 0; i < idsAndSignatures.length; i += 2 ) {
            m.put( ( UUID ) idsAndSignatures[ i ], ( Long ) idsAndSignatures[ i + 1 ] );
        }
        return ChunkTableListing.of( m );
    }

    /** Every collaborator stubbed to succeed, with a real-type structural index; the store lists {@code pages}. */
    private static final class Stubs {
        final PageProvider provider = mock( PageProvider.class );
        final PageDirectoryWatcher watcher = mock( PageDirectoryWatcher.class );
        final DefaultStructuralIndexService structural = mock( DefaultStructuralIndexService.class );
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
            when( structural.refreshPage( anyString() ) ).thenReturn( true );
            when( structural.dropPage( anyString() ) ).thenReturn( true );
            when( structural.vouchProjection() ).thenReturn( true );
            when( fingerprint.read() ).thenReturn( Optional.of( "steady" ) );
            when( dense.reload() ).thenReturn( true );
            when( bm25.reload() ).thenReturn( true );
            when( dense.applyDelta( any() ) ).thenReturn( true );
            when( bm25.applyDelta( any() ) ).thenReturn( true );
            when( connectorFingerprint.read() ).thenReturn( Optional.of( "steady" ) );
        }

        StandbyCatchUp catchUp( final Page... baseline ) {
            final List< Page > all = new ArrayList<>();
            for ( final Page p : baseline ) {
                if ( p != null ) all.add( p );
            }
            return new StandbyCatchUp( new StandbyCatchUp.Deps( provider, watcher, null, structural, graph, fingerprint,
                    dense, bm25, policy, groups, connectors, connectorFingerprint, null ),
                    all.isEmpty() ? null : PageListingSnapshot.of( all ), null );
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
