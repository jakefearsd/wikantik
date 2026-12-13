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
package com.wikantik.ontology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.wikantik.ontology.projection.PageRecord;
import com.wikantik.ontology.Iris;
import com.wikantik.ontology.OntologyModelManager;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.vocabulary.RDF;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OntologyRebuildCoordinatorTest {

    private static final String CANON = "01CANON00000000000000000E1";

    private OntologyRebuildCoordinator coordinator( final OntologyModelManager mgr, final boolean enabled ) {
        final List< PageRecord > pages = List.of(
                new PageRecord( CANON, "X", "X", "article", null, List.of(), null, null, null ) );
        return new OntologyRebuildCoordinator( mgr, () -> pages, enabled );
    }

    @Test
    void rebuildRunsAsyncAndMaterializesGraphs() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final OntologyRebuildStatus started = svc.triggerRebuild();
        assertEquals( "STARTING", started.state() );

        Awaitility.await().atMost( 5, TimeUnit.SECONDS )
                .until( () -> "IDLE".equals( svc.status().state() ) );
        assertTrue( mgr.namedGraphExists( Iris.page( CANON ) ), "page graph materialized after async rebuild" );
        assertEquals( 1L, svc.status().graphCount() );
    }

    @Test
    void secondTriggerWhileRunningConflicts() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        // A slow source so the first rebuild is still running when we trigger again.
        final OntologyRebuildCoordinator svc = new OntologyRebuildCoordinator( mgr,
                () -> {
                    try {
                        Thread.sleep( 300 ); // sleep kept: simulates a slow compaction so the second trigger sees RUNNING // sleep kept: simulates a slow rebuild so the second trigger sees RUNNING
                    } catch ( final InterruptedException ignored ) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of();
                },
                true );
        svc.triggerRebuild();
        assertThrows( OntologyRebuildCoordinator.ConflictException.class, svc::triggerRebuild );
        Awaitility.await().atMost( 5, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() ) );
    }

    @Test
    void disabledCoordinatorRefusesAndReportsDisabled() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, false );
        assertThrows( OntologyRebuildCoordinator.DisabledException.class, svc::triggerRebuild );
        assertFalse( svc.status().enabled() );
    }

    @Test
    void postRebuildHookRunsAfterSuccessfulRebuild() throws InterruptedException {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final CountDownLatch hookRan = new CountDownLatch( 1 );
        svc.onRebuildComplete( hookRan::countDown );
        svc.triggerRebuild();
        assertTrue( hookRan.await( 10, TimeUnit.SECONDS ), "hook should have fired within 10 s" );
    }

    @Test
    void throwingHookDoesNotPoisonRebuildOrOtherHooks() throws InterruptedException {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final CountDownLatch secondHookRan = new CountDownLatch( 1 );
        svc.onRebuildComplete( () -> { throw new IllegalStateException( "boom" ); } );
        svc.onRebuildComplete( secondHookRan::countDown );
        svc.triggerRebuild();
        assertTrue( secondHookRan.await( 10, TimeUnit.SECONDS ), "second hook should fire despite first hook throwing" );
        Awaitility.await().atMost( 10, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() ) );
        assertNull( svc.status().lastError(), "rebuild must not record an error when only a hook throws" );
    }

    /**
     * Audit row B6: while the container may not write (a standby), a finished rebuild holds its hooks back and
     * records that it did; {@code runHooksIfPending} (the promotion task) runs them once and clears the record.
     */
    @Test
    void hooksAreHeldBackWhileWritesAreNotAllowedAndRunAtPromotion() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
        svc.onRebuildComplete( ran::incrementAndGet );
        svc.setHooksMayRun( () -> false );
        svc.triggerRebuild();
        Awaitility.await().atMost( 10, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() )
                && svc.status().graphCount() >= 0 );

        assertEquals( 0, ran.get(), "no hook may run while the guard is closed" );
        assertTrue( svc.rebuiltWhileStandby() );

        svc.runHooksIfPending();
        assertEquals( 1, ran.get() );
        org.junit.jupiter.api.Assertions.assertFalse( svc.rebuiltWhileStandby() );

        svc.runHooksIfPending();
        assertEquals( 1, ran.get(), "a second promotion-task call runs nothing" );
    }

    /**
     * The B6 window: promotion opens the guard and runs its {@code ontology-hooks} task in the instant between the
     * rebuild finishing and the rebuild thread reading the guard. Modelled deterministically: when the rebuild thread
     * reads the gate, the gate first runs the promotion task (as promotion would at that instant), then answers. The
     * hooks must run exactly once whichever answer the read got: never twice (both paths), never zero times (each
     * path leaving them to the other).
     */
    @Test
    void hooksRunExactlyOnceWhenPromotionRunsJustBeforeTheGuardIsReadOpen() {
        assertEquals( 1, hookRunsWhenPromotionRacesTheRebuild( true ) );
    }

    @Test
    void hooksRunExactlyOnceWhenPromotionRunsJustAfterTheGuardIsReadClosed() {
        assertEquals( 1, hookRunsWhenPromotionRacesTheRebuild( false ) );
    }

    private int hookRunsWhenPromotionRacesTheRebuild( final boolean guardReadOpen ) {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
        svc.onRebuildComplete( ran::incrementAndGet );
        svc.setHooksMayRun( () -> {
            svc.runHooksIfPending();   // promotion's ontology-hooks task, run at this instant
            return guardReadOpen;
        } );
        svc.triggerRebuild();
        Awaitility.await().atMost( 10, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() )
                && svc.status().graphCount() >= 0 );
        // promotion runs its task once (PromotionTasks.runAll): no later call may rescue a missed run
        org.junit.jupiter.api.Assertions.assertFalse( svc.rebuiltWhileStandby() );
        return ran.get();
    }

    @Test
    void hooksRunAtOnceWhenWritesAreAllowed() throws InterruptedException {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final CountDownLatch hookRan = new CountDownLatch( 1 );
        svc.onRebuildComplete( hookRan::countDown );
        svc.triggerRebuild();
        assertTrue( hookRan.await( 10, TimeUnit.SECONDS ) );
        org.junit.jupiter.api.Assertions.assertFalse( svc.rebuiltWhileStandby() );
    }

    // ------------------------------------------------------------------ compaction

    private Model triple( final String s, final String o ) {
        final Model m = ModelFactory.createDefaultModel();
        m.add( ResourceFactory.createResource( s ), RDF.type, ResourceFactory.createResource( o ) );
        return m;
    }

    @Test
    void compactionRunsAsyncAndReportsShrunkenSize( @TempDir final Path dir ) {
        final OntologyModelManager mgr = OntologyModelManager.tdb2( dir.toString() );
        mgr.loadTBox();
        final String iri = Iris.page( "01CANON00000000000000000D1" );
        for ( int i = 0; i < 30; i++ ) {
            mgr.replaceNamedGraph( iri, triple( iri, "urn:o" + i ) );
        }
        final long before = mgr.tdb2SizeBytes();
        assertTrue( before > 0, "TDB2 store should have a nonzero footprint after churn" );

        final OntologyRebuildCoordinator svc =
                new OntologyRebuildCoordinator( mgr, List::of, true );
        final OntologyRebuildStatus started = svc.triggerCompaction();
        assertEquals( "COMPACTING", started.state() );

        Awaitility.await().atMost( 10, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() ) );

        final OntologyCompactionStatus cs = svc.compactionStatus();
        assertNull( cs.lastError() );
        assertTrue( cs.lastCompactionEpochMillis() > 0 );
        assertEquals( before, cs.lastSizeBeforeBytes() );
        assertTrue( cs.lastSizeAfterBytes() < cs.lastSizeBeforeBytes(),
                "compaction should shrink the store: before=" + cs.lastSizeBeforeBytes()
                        + " after=" + cs.lastSizeAfterBytes() );
        mgr.close();
    }

    @Test
    void secondCompactionTriggerWhileRunningConflicts( @TempDir final Path dir ) {
        final OntologyModelManager mgr = OntologyModelManager.tdb2( dir.toString() );
        mgr.loadTBox();
        mgr.preCompactTestHook = () -> {
            try {
                Thread.sleep( 300 ); // sleep kept: simulates a slow compaction so the second trigger sees RUNNING
            } catch ( final InterruptedException ignored ) {
                Thread.currentThread().interrupt();
            }
        };
        final OntologyRebuildCoordinator svc =
                new OntologyRebuildCoordinator( mgr, List::of, true );
        svc.triggerCompaction();
        assertThrows( OntologyRebuildCoordinator.ConflictException.class, svc::triggerCompaction );
        Awaitility.await().atMost( 5, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() ) );
        mgr.close();
    }

    @Test
    void compactionWhileRebuildRunningConflicts() {
        // A slow rebuild source keeps state RUNNING long enough for a compaction
        // trigger to observe the shared busy guard — mirrors secondTriggerWhileRunningConflicts.
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = new OntologyRebuildCoordinator( mgr,
                () -> {
                    try {
                        Thread.sleep( 300 ); // sleep kept: simulates a slow compaction so the second trigger sees RUNNING // sleep kept: simulates a slow rebuild so the second trigger sees RUNNING
                    } catch ( final InterruptedException ignored ) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of();
                },
                true );
        svc.triggerRebuild();
        assertThrows( OntologyRebuildCoordinator.ConflictException.class, svc::triggerCompaction );
        Awaitility.await().atMost( 5, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() ) );
    }

    @Test
    void disabledCoordinatorRefusesCompaction() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, false );
        assertThrows( OntologyRebuildCoordinator.DisabledException.class, svc::triggerCompaction );
    }

    @Test
    void compactionOnInMemoryDatasetIsANoOpButStillReportsStatus() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        svc.triggerCompaction();
        Awaitility.await().atMost( 5, TimeUnit.SECONDS ).until( () -> "IDLE".equals( svc.status().state() ) );
        final OntologyCompactionStatus cs = svc.compactionStatus();
        assertNull( cs.lastError() );
        assertEquals( 0L, cs.lastSizeBeforeBytes() );
        assertEquals( 0L, cs.lastSizeAfterBytes() );
    }

    @Test
    void compactionStatusBeforeAnyRunReportsNeverRun() {
        final OntologyModelManager mgr = OntologyModelManager.inMemory();
        mgr.loadTBox();
        final OntologyRebuildCoordinator svc = coordinator( mgr, true );
        final OntologyCompactionStatus cs = svc.compactionStatus();
        assertEquals( "IDLE", cs.state() );
        assertEquals( -1L, cs.lastCompactionEpochMillis() );
        assertEquals( -1L, cs.lastSizeBeforeBytes() );
        assertEquals( -1L, cs.lastSizeAfterBytes() );
        assertNull( cs.lastError() );
    }
}
