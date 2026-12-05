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

import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromotionTest {

    private static final Duration WAIT = Duration.ofSeconds( 10 );

    private final FakeClock clock = new FakeClock();
    private final FakeLeaseStore store = new FakeLeaseStore( clock );
    /** The machine reports to whatever this points at, so a test can hand it the promotion it builds afterwards. */
    private final AtomicReference< RoleListener > forward = new AtomicReference<>();
    private final List< Integer > exits = new CopyOnWriteArrayList<>();
    private LogCapture events;
    private LogCapture log;

    @BeforeEach
    void capture() {
        HaExit.setForTests( exits::add );
        events = new LogCapture( HaEvents.LOGGER_NAME, Level.INFO );
        log = new LogCapture( Promotion.class, Level.INFO );
    }

    @AfterEach
    void release() {
        events.close();
        log.close();
        HaExit.setForTests( null );
    }

    @Test
    void stepsRunInTheDesignOrder() throws Exception {
        final RoleMachine machine = Mockito.spy( promoting() );
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        final PromotionTasks tasks = Mockito.mock( PromotionTasks.class );
        final HaRuntime runtime = Mockito.mock( HaRuntime.class );
        final Promotion p = new Promotion( machine, catchUp, tasks, runtime, clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        final InOrder order = Mockito.inOrder( catchUp, machine, tasks, runtime );
        order.verify( catchUp ).runFinal( false );
        order.verify( machine ).openForWrites();
        order.verify( tasks ).runAll();
        order.verify( runtime ).setActiveJobsAllowed( true );
        order.verify( machine ).markActive();
        Mockito.verify( catchUp, Mockito.never() ).requestStop();
        assertEquals( HaRole.ACTIVE, machine.role() );
    }

    @Test
    void guardIsClosedDuringTheFinalCatchUp() throws Exception {
        final RoleMachine machine = promoting();
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        final List< Boolean > openDuring = new ArrayList<>();
        Mockito.when( catchUp.runFinal( Mockito.anyBoolean() ) ).thenAnswer( inv -> {
            openDuring.add( machine.isOpen() );
            return new StandbyCatchUp.Result( 0, 0, 0, false );
        } );
        final Promotion p = new Promotion( machine, catchUp, new PromotionTasks(), runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( List.of( false ), openDuring );
        assertTrue( machine.isOpen(), "the guard opens after the final catch-up" );
    }

    @Test
    void promotedEventCarriesEpochKindAndDuration() throws Exception {
        final RoleMachine machine = promoting();
        final PromotionTasks tasks = new PromotionTasks();
        tasks.register( "slow", () -> clock.advance( Duration.ofSeconds( 2 ) ) );
        final Promotion p = new Promotion( machine, null, tasks, runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        final List< LogEvent > promoted = actions( "ha.promoted" );
        assertEquals( 1, promoted.size() );
        final LogEvent e = promoted.get( 0 );
        assertEquals( "4", field( e, "ha.epoch" ) );
        assertEquals( "unplanned", field( e, "ha.takeover_kind" ) );
        assertEquals( "b", field( e, "ha.holder" ) );
        assertEquals( Long.toString( Duration.ofSeconds( 2 ).toNanos() ), field( e, "event.duration" ) );
        assertTrue( log.at( Level.WARN ).isEmpty(), "2 s is inside the target: " + messages( Level.WARN ) );
    }

    @Test
    void aPromotionOverTheTargetWarns() throws Exception {
        final RoleMachine machine = promoting();
        final PromotionTasks tasks = new PromotionTasks();
        tasks.register( "very slow", () -> clock.advance( Duration.ofMillis( 10_250 ) ) );
        final Promotion p = new Promotion( machine, null, tasks, runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( List.of( "promotion took 10250 ms (target 10 s)" ), messages( Level.WARN ) );
        assertEquals( 1, actions( "ha.promoted" ).size() );
    }

    @Test
    void aFailingDeferredTaskDoesNotStopPromotion() throws Exception {
        final RoleMachine machine = promoting();
        final HaRuntime runtime = runtime( machine );
        final PromotionTasks tasks = new PromotionTasks();
        final List< String > ran = new CopyOnWriteArrayList<>();
        tasks.register( "boom", () -> { throw new IllegalStateException( "boom" ); } );
        tasks.register( "after", () -> ran.add( "after" ) );
        final Promotion p = new Promotion( machine, null, tasks, runtime, clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( List.of( "after" ), ran );
        assertEquals( HaRole.ACTIVE, machine.role() );
        assertTrue( runtime.activeJobsAllowed() );
        assertEquals( 1, actions( "ha.promoted" ).size() );
    }

    @Test
    void aFailingCatchUpDoesNotStopPromotion() throws Exception {
        final RoleMachine machine = promoting();
        final HaRuntime runtime = runtime( machine );
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        Mockito.when( catchUp.runFinal( Mockito.anyBoolean() ) ).thenThrow( new IllegalStateException( "index unreadable" ) );
        final Promotion p = new Promotion( machine, catchUp, new PromotionTasks(), runtime, clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( HaRole.ACTIVE, machine.role() );
        assertTrue( machine.isOpen() );
        assertTrue( runtime.activeJobsAllowed() );
        final List< String > warns = messages( Level.WARN );
        assertEquals( 1, warns.size(), warns.toString() );
        assertTrue( warns.get( 0 ).contains( "final catch-up" ) && warns.get( 0 ).contains( "index unreadable" ),
                warns.get( 0 ) );
    }

    @Test
    void anErrorAfterTheGuardOpensStillFinishesPromotion() throws Exception {
        final RoleMachine machine = promoting();
        final HaRuntime runtime = runtime( machine );
        final PromotionTasks tasks = Mockito.mock( PromotionTasks.class );
        Mockito.doThrow( new AssertionError( "linkage" ) ).when( tasks ).runAll();
        final Promotion p = new Promotion( machine, null, tasks, runtime, clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( HaRole.ACTIVE, machine.role(), "a container never stays promoting while it holds the lease" );
        assertTrue( runtime.activeJobsAllowed() );
        assertTrue( machine.isOpen() );
        final List< String > errors = messages( Level.ERROR );
        assertEquals( 1, errors.size(), errors.toString() );
        assertTrue( errors.get( 0 ).contains( "deferred writes" ), errors.get( 0 ) );
        assertEquals( 1, actions( "ha.promoted" ).size() );
    }

    @Test
    void withoutACatchUpTheOtherStepsStillRun() throws Exception {
        final RoleMachine machine = promoting();
        final HaRuntime runtime = runtime( machine );
        final Promotion p = new Promotion( machine, null, new PromotionTasks(), runtime, clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( HaRole.ACTIVE, machine.role() );
        assertTrue( runtime.activeJobsAllowed() );
        assertTrue( messages( Level.WARN ).isEmpty(), messages( Level.WARN ).toString() );
    }

    @Test
    void readinessTurns200OnlyAfterMarkActive() throws Exception {
        final RoleMachine machine = promoting();
        final HaRuntime runtime = runtime( machine );
        final PromotionTasks tasks = new PromotionTasks();
        final List< HaRole > during = new CopyOnWriteArrayList<>();
        final List< Boolean > jobsDuring = new CopyOnWriteArrayList<>();
        tasks.register( "observe", () -> {
            during.add( HaRuntime.current().role() );
            jobsDuring.add( HaRuntime.current().activeJobsAllowed() );
        } );
        final Promotion p = new Promotion( machine, null, tasks, runtime, clock );
        HaRuntime.install( runtime );
        try {
            p.acquired( 4, TakeoverKind.UNPLANNED );
            p.awaitFinished( WAIT );
            assertEquals( List.of( HaRole.PROMOTING ), during );
            assertEquals( List.of( false ), jobsDuring, "jobs start after the deferred writes" );
            assertEquals( HaRole.ACTIVE, HaRuntime.current().role() );
            assertTrue( HaRuntime.current().activeJobsAllowed() );
        } finally {
            runtime.restore();
            HaRuntime.resetForTests();
        }
    }

    @Test
    void runsOffTheTickerThreadSoRenewsContinue() throws Exception {
        final RoleMachine machine = promoting();
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        final CountDownLatch inCatchUp = new CountDownLatch( 1 );
        final CountDownLatch letGo = new CountDownLatch( 1 );
        final AtomicReference< Thread > ranOn = new AtomicReference<>();
        Mockito.when( catchUp.runFinal( Mockito.anyBoolean() ) ).thenAnswer( inv -> {
            ranOn.set( Thread.currentThread() );
            inCatchUp.countDown();
            assertTrue( letGo.await( 10, TimeUnit.SECONDS ) );
            return new StandbyCatchUp.Result( 0, 0, 0, false );
        } );
        final Promotion p = new Promotion( machine, catchUp, new PromotionTasks(), runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.UNPLANNED );   // returns while the catch-up is still running
        assertTrue( inCatchUp.await( 10, TimeUnit.SECONDS ) );
        machine.activeTick();                       // the ticker renews meanwhile
        assertEquals( 1, store.renewCalls );
        assertEquals( HaRole.PROMOTING, machine.role() );
        letGo.countDown();
        p.awaitFinished( WAIT );

        assertNotNull( ranOn.get() );
        assertEquals( "wikantik-ha-promotion", ranOn.get().getName() );
        assertTrue( ranOn.get().isDaemon() );
        assertEquals( HaRole.ACTIVE, machine.role() );
    }

    @Test
    void leaseLostStopsPromotionAndDoesNotExit() throws Exception {
        final RoleMachine machine = promoting();
        final HaRuntime runtime = runtime( machine );
        final PromotionTasks tasks = new PromotionTasks();
        final List< String > ran = new CopyOnWriteArrayList<>();
        tasks.register( "lose the lease", () -> {
            store.heldBy( "a", 5 );                 // another container took it
            machine.activeTick();                   // the renew finds out; the machine reports leaseLost
            ran.add( "lose" );
        } );
        final Promotion p = new Promotion( machine, null, tasks, runtime, clock );
        forward.set( p );

        p.acquired( 4, TakeoverKind.UNPLANNED );
        p.awaitFinished( WAIT );

        assertEquals( List.of( "lose" ), ran );
        assertEquals( HaRole.EXITING, machine.role() );
        assertFalse( runtime.activeJobsAllowed(), "jobs never start on a container that lost the lease" );
        assertTrue( actions( "ha.promoted" ).isEmpty() );
        assertEquals( List.of(), exits, "only the runtime's forwarding listener exits" );
        assertTrue( messages( Level.INFO ).stream().anyMatch( m -> m.contains( "stopped" ) ), messages( Level.INFO ).toString() );
        assertTrue( messages( Level.WARN ).isEmpty(), messages( Level.WARN ).toString() );
    }

    @Test
    void aDeferredStructuralPersistReplacesTheFinalCatchUpsRebuild( @org.junit.jupiter.api.io.TempDir final Path work )
            throws Exception {
        final RoleMachine machine = promoting();
        final Pages pages = new Pages();
        final StandbyCatchUp catchUp = pages.catchUp( PageListingSnapshot.savedFile( work ) );
        final PromotionTasks tasks = new PromotionTasks();
        final List< Boolean > openDuring = new CopyOnWriteArrayList<>();
        tasks.register( PromotionTasks.STRUCTURAL_INDEX_PERSIST, () -> {
            openDuring.add( machine.isOpen() );
            pages.structural.rebuild();
        } );
        final Promotion p = new Promotion( machine, catchUp, tasks, runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.PLANNED );
        p.awaitFinished( WAIT );

        assertEquals( HaRole.ACTIVE, machine.role() );
        Mockito.verify( pages.structural, Mockito.times( 1 ) ).rebuild();   // the persist's, not the catch-up's too
        Mockito.verify( pages.watcher ).processExternalChange( "A" );
        final InOrder order = Mockito.inOrder( pages.watcher, pages.structural, pages.graph );
        order.verify( pages.watcher ).processExternalChange( "A" );
        order.verify( pages.structural ).rebuild();
        order.verify( pages.graph ).invalidateCache();
        assertEquals( List.of( true ), openDuring, "the persist runs with the guard open" );
        catchUp.captureListingForSave().accept( Duration.ofSeconds( 1 ) );
        assertTrue( java.nio.file.Files.exists( PageListingSnapshot.savedFile( work ) ),
                "nothing is owed after promotion, so a later drain saves its page listing" );
    }

    @Test
    void aFailingDeferredPersistStillLeavesTheStructureRebuilt() throws Exception {
        final RoleMachine machine = promoting();
        final Pages pages = new Pages();
        final StandbyCatchUp catchUp = pages.catchUp( null );
        final PromotionTasks tasks = new PromotionTasks();
        tasks.register( PromotionTasks.STRUCTURAL_INDEX_PERSIST, () -> {
            throw new IllegalStateException( "canonical ids table locked" );
        } );
        final Promotion p = new Promotion( machine, catchUp, tasks, runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.PLANNED );
        p.awaitFinished( WAIT );

        assertEquals( HaRole.ACTIVE, machine.role() );
        Mockito.verify( pages.structural, Mockito.times( 1 ) ).rebuild();   // by the catch-up, after the failure
        Mockito.verify( pages.graph, Mockito.times( 1 ) ).invalidateCache();
    }

    @Test
    void anErrorInTheDeferredWritesStillLeavesTheStructureRebuilt() throws Exception {
        final RoleMachine machine = promoting();
        final Pages pages = new Pages();
        final StandbyCatchUp catchUp = pages.catchUp( null );
        final PromotionTasks tasks = new PromotionTasks();
        tasks.register( PromotionTasks.STRUCTURAL_INDEX_PERSIST, () -> {
            throw new AssertionError( "linkage" );
        } );
        final Promotion p = new Promotion( machine, catchUp, tasks, runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.PLANNED );
        p.awaitFinished( WAIT );

        assertEquals( HaRole.ACTIVE, machine.role() );
        Mockito.verify( pages.structural, Mockito.times( 1 ) ).rebuild();
    }

    @Test
    void withoutADeferredPersistTheFinalCatchUpRebuildsTheStructure() throws Exception {
        final RoleMachine machine = promoting();
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        final PromotionTasks tasks = new PromotionTasks();
        tasks.register( "remember-me-import", () -> { } );
        final Promotion p = new Promotion( machine, catchUp, tasks, runtime( machine ), clock );

        p.acquired( 4, TakeoverKind.PLANNED );
        p.awaitFinished( WAIT );

        Mockito.verify( catchUp ).runFinal( false );
        Mockito.verify( catchUp, Mockito.never() ).settleDeferredStructure( Mockito.anyBoolean() );
    }

    @Test
    void theSettleStepRunsAfterTheDeferredWritesAndBeforeTheJobs() throws Exception {
        final RoleMachine machine = Mockito.spy( promoting() );
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        final PromotionTasks tasks = Mockito.spy( new PromotionTasks() );
        tasks.register( PromotionTasks.STRUCTURAL_INDEX_PERSIST, () -> { } );
        final HaRuntime runtime = Mockito.mock( HaRuntime.class );
        final Promotion p = new Promotion( machine, catchUp, tasks, runtime, clock );

        p.acquired( 4, TakeoverKind.PLANNED );
        p.awaitFinished( WAIT );

        final InOrder order = Mockito.inOrder( catchUp, machine, tasks, runtime );
        order.verify( catchUp ).runFinal( true );
        order.verify( machine ).openForWrites();
        order.verify( tasks ).runAll();
        order.verify( catchUp ).settleDeferredStructure( true );
        order.verify( runtime ).setActiveJobsAllowed( true );
        order.verify( machine ).markActive();
    }

    @Test
    void forRuntimeNeedsLeaseMode() {
        final HaRuntime single = HaRuntime.create( new java.util.Properties(), () -> {
            throw new javax.naming.NamingException( "unused" );
        } );
        assertThrows( IllegalStateException.class, () -> Promotion.forRuntime( single ) );
        final RoleMachine machine = promoting();
        final HaRuntime lease = runtime( machine );
        final StandbyCatchUp catchUp = Mockito.mock( StandbyCatchUp.class );
        lease.setCatchUp( catchUp );
        assertNotNull( Promotion.forRuntime( lease ) );
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** A real catch-up over stubs: page A moved from version 1 to 2 while this container stood by. */
    private static final class Pages {
        final com.wikantik.api.providers.PageProvider provider = Mockito.mock( com.wikantik.api.providers.PageProvider.class );
        final com.wikantik.providers.PageDirectoryWatcher watcher =
                Mockito.mock( com.wikantik.providers.PageDirectoryWatcher.class );
        final com.wikantik.api.pagegraph.StructuralIndexService structural =
                Mockito.mock( com.wikantik.api.pagegraph.StructuralIndexService.class );
        final com.wikantik.pagegraph.DefaultPageGraphService graph =
                Mockito.mock( com.wikantik.pagegraph.DefaultPageGraphService.class );

        Pages() throws Exception {
            final com.wikantik.api.core.Page current = page( 2 );
            Mockito.when( provider.getAllPages() ).thenReturn( List.of( current ) );
            Mockito.when( watcher.processExternalChange( Mockito.anyString() ) ).thenReturn( true );
            Mockito.when( structural.health() ).thenReturn( new com.wikantik.api.pagegraph.IndexHealth(
                    com.wikantik.api.pagegraph.IndexHealth.Status.UP, 1, 0, java.time.Instant.now(),
                    java.time.Instant.now(), 0L, 0L ) );
        }

        StandbyCatchUp catchUp( final Path listingFile ) {
            return new StandbyCatchUp( new StandbyCatchUp.Deps( provider, watcher, null, structural, graph, null, null,
                    null, null, null, null, null, null ), PageListingSnapshot.of( List.of( page( 1 ) ) ), listingFile );
        }

        private static com.wikantik.api.core.Page page( final int version ) {
            final com.wikantik.api.core.Page p = Mockito.mock( com.wikantik.api.core.Page.class );
            Mockito.when( p.getName() ).thenReturn( "A" );
            Mockito.when( p.getVersion() ).thenReturn( version );
            Mockito.when( p.getLastModified() ).thenReturn( new java.util.Date( 1_000L ) );
            return p;
        }
    }

    /** A machine for holder {@code b} that has just acquired the lease at epoch 4 after a holder vanished. */
    private RoleMachine promoting() {
        store.heldBy( "a", 3 );
        final RoleMachine m = new RoleMachine( config(), store, () -> true, clock, new RoleListener() {
            @Override public void acquired( final long epoch, final TakeoverKind kind ) {
                // the test drives the promotion by hand
            }
            @Override public void leaseLost() {
                final RoleListener l = forward.get();
                if ( l != null ) l.leaseLost();
            }
        }, "test" );
        for ( long t = 0; t <= 120 && m.role() == HaRole.STANDBY; t += 5 ) {
            clock.at( t );
            m.standbyTick();
        }
        assertSame( HaRole.PROMOTING, m.role() );
        assertEquals( 4, m.epoch() );
        assertFalse( m.isOpen() );
        return m;
    }

    private static HaRuntime runtime( final RoleMachine machine ) {
        return HaRuntime.forMachine( config(), machine );
    }

    private static HaConfig config() {
        return new HaConfig( HaMode.LEASE, "b", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );
    }

    private List< LogEvent > actions( final String action ) {
        return events.events().stream().filter( e -> action.equals( field( e, "event.action" ) ) ).toList();
    }

    private List< String > messages( final Level level ) {
        return log.at( level ).stream().map( e -> e.getMessage().getFormattedMessage() ).toList();
    }

    private static String field( final LogEvent e, final String key ) {
        return e.getContextData().getValue( key );
    }
}
