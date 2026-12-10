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

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DrainTest {

    private static final Duration DRAIN = Duration.ofSeconds( 5 );
    private static final long MS = 1_000_000L;

    private final List< Integer > exits = new CopyOnWriteArrayList<>();
    /** The steps as they happened, the event and the exit included. */
    private final List< String > steps = new CopyOnWriteArrayList<>();
    private final RoleMachine machine = mock( RoleMachine.class );
    private final LeaseStore store = mock( LeaseStore.class );
    private final IntSupplier inFlight = mock( IntSupplier.class );
    private final Runnable collab = mock( Runnable.class );
    private final Runnable jobsOff = mock( Runnable.class );
    private final Runnable audit = mock( Runnable.class );
    private LogCapture events;
    private LogCapture log;

    @BeforeEach
    void setUp() throws Exception {
        events = new LogCapture( HaEvents.LOGGER_NAME, Level.INFO );
        log = new LogCapture( Drain.class, Level.INFO );
        HaExit.setForTests( code -> {
            steps.add( "exit " + code + " after " + actions( "ha.stepped_down" ).size() + " stepped_down" );
            exits.add( code );
        } );
        when( machine.role() ).thenReturn( HaRole.ACTIVE );
        when( machine.holder() ).thenReturn( "a" );
        when( machine.epoch() ).thenReturn( 7L );
        when( machine.release() ).thenAnswer( inv -> steps.add( "release after "
                + actions( "ha.stepped_down" ).size() + " stepped_down" ) );
        doAnswer( inv -> steps.add( "beginDrain" ) ).when( machine ).beginDrain();
        when( store.read() ).thenReturn( row( false ) );
        when( inFlight.getAsInt() ).thenReturn( 0 );
    }

    @AfterEach
    void tearDown() {
        HaExit.setForTests( null );
        events.close();
        log.close();
    }

    @Test
    void stepDownSequenceInOrder() {
        assertSame( Drain.Outcome.DRAINED, drain( DRAIN ).stepDown( "step_down", true ) );

        final InOrder order = Mockito.inOrder( machine, inFlight, collab, jobsOff, audit );
        order.verify( machine ).beginDrain();
        order.verify( inFlight, Mockito.atLeastOnce() ).getAsInt();
        order.verify( collab ).run();
        order.verify( jobsOff ).run();
        order.verify( audit ).run();
        order.verify( machine ).release();
        assertEquals( List.of( "beginDrain", "release after 0 stepped_down", "exit 0 after 1 stepped_down" ), steps );
        assertEquals( List.of( 0 ), exits );
        final LogEvent e = actions( "ha.stepped_down" ).get( 0 );
        assertEquals( "a", field( e, "ha.holder" ) );
        assertEquals( "7", field( e, "ha.epoch" ) );
        assertEquals( "step_down", field( e, "ha.reason" ) );
    }

    @Test
    void sigtermDrainsWithoutExiting() {
        assertSame( Drain.Outcome.DRAINED, drain( DRAIN ).stepDown( "sigterm", false ) );

        verify( machine ).release();
        assertEquals( "sigterm", field( actions( "ha.stepped_down" ).get( 0 ), "ha.reason" ) );
        assertTrue( exits.isEmpty(), "Tomcat is already stopping the process" );
    }

    @Test
    void inFlightRequestsFinishFirst() {
        final long start = System.nanoTime();
        when( inFlight.getAsInt() ).thenAnswer( inv -> System.nanoTime() - start < 300 * MS ? 2 : 0 );
        final long[] releasedAt = new long[ 1 ];
        when( machine.release() ).thenAnswer( inv -> {
            releasedAt[ 0 ] = System.nanoTime();
            return true;
        } );

        assertSame( Drain.Outcome.DRAINED, drain( DRAIN ).stepDown( "step_down", true ) );

        assertTrue( releasedAt[ 0 ] - start >= 300 * MS, "released after " + ( releasedAt[ 0 ] - start ) / MS + " ms" );
        assertTrue( log.at( Level.WARN ).isEmpty(), "the requests finished in time: " + messages( Level.WARN ) );
    }

    @Test
    void drainIsBoundedByDrainSeconds() {
        when( inFlight.getAsInt() ).thenReturn( 3 );
        final long start = System.nanoTime();

        assertSame( Drain.Outcome.DRAINED, drain( Duration.ofMillis( 500 ) ).stepDown( "step_down", true ) );

        final long elapsed = System.nanoTime() - start;
        assertTrue( elapsed < 1_500 * MS, "took " + elapsed / MS + " ms" );
        assertTrue( elapsed >= 500 * MS, "took " + elapsed / MS + " ms" );
        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "3 requests" ) ), messages( Level.WARN ).toString() );
        verify( machine ).release();
        assertEquals( List.of( 0 ), exits );
    }

    // --- stage E item 7: readiness turns 503 first, writes go on through a grace, then the drain refuses them ---

    @Test
    void readinessIsWithdrawnAGraceBeforeWritesAreRefused() {
        final long[] at = new long[ 2 ];
        doAnswer( inv -> {
            at[ 0 ] = System.nanoTime();
            steps.add( "withdrawReadiness" );
            return null;
        } ).when( machine ).withdrawReadiness();
        doAnswer( inv -> {
            at[ 1 ] = System.nanoTime();
            steps.add( "beginDrain" );
            return null;
        } ).when( machine ).beginDrain();

        assertSame( Drain.Outcome.DRAINED, graceDrain( DRAIN, Duration.ofMillis( 400 ) ).stepDown( "sigterm", false ) );

        assertEquals( List.of( "withdrawReadiness", "beginDrain", "release after 0 stepped_down" ), steps );
        assertTrue( at[ 1 ] - at[ 0 ] >= 400 * MS, "writes refused " + ( at[ 1 ] - at[ 0 ] ) / MS
                + " ms after readiness turned 503, inside the 400 ms grace" );
    }

    @Test
    void theGraceCountsInsideTheDrainBound() {
        when( inFlight.getAsInt() ).thenReturn( 2 );    // writes that never finish
        final long start = System.nanoTime();

        assertSame( Drain.Outcome.DRAINED, graceDrain( Duration.ofMillis( 1_000 ), Duration.ofMillis( 600 ) )
                .stepDown( "sigterm", false ) );

        final long elapsed = ( System.nanoTime() - start ) / MS;
        assertTrue( elapsed >= 1_000 && elapsed < 3_000, "the grace plus the in-flight wait took " + elapsed
                + " ms; the drain bound is 1000 ms" );
    }

    @Test
    void aGraceLongerThanTheDrainBoundIsCappedAtIt() {
        final long start = System.nanoTime();

        assertSame( Drain.Outcome.DRAINED, graceDrain( Duration.ofMillis( 500 ), Duration.ofSeconds( 30 ) )
                .stepDown( "sigterm", false ) );

        final long elapsed = ( System.nanoTime() - start ) / MS;
        assertTrue( elapsed >= 500 && elapsed < 2_500, "took " + elapsed + " ms" );
    }

    @Test
    void aLeaseLostDuringTheGraceEndsItAndTheHandover() {
        final long start = System.nanoTime();
        // ACTIVE for the refusal check, then the renew finds the lease taken 200 ms into the grace
        when( machine.role() ).thenAnswer( inv -> System.nanoTime() - start < 200 * MS ? HaRole.ACTIVE
                : HaRole.EXITING );

        assertSame( Drain.Outcome.LEASE_LOST, graceDrain( DRAIN, Duration.ofSeconds( 3 ) ).stepDown( "sigterm", false ) );

        final long elapsed = ( System.nanoTime() - start ) / MS;
        assertTrue( elapsed < 1_500, "the grace ended when the lease was lost: " + elapsed + " ms" );
        verify( machine, never() ).release();
    }

    @Test
    void anInterruptEndsTheGraceAndIsHandedBack() throws Exception {
        final AtomicReference< Drain.Outcome > outcome = new AtomicReference<>();
        final java.util.concurrent.atomic.AtomicBoolean flag = new java.util.concurrent.atomic.AtomicBoolean();
        final Thread t = new Thread( () -> {
            outcome.set( graceDrain( DRAIN, Duration.ofSeconds( 3 ) ).stepDown( "sigterm", false ) );
            flag.set( Thread.currentThread().isInterrupted() );
        } );
        final long start = System.nanoTime();
        t.start();
        Thread.sleep( 150 ); // sleep kept: lets the drain enter its grace wait before the interrupt (no observable signal)
        t.interrupt();
        t.join( 5_000 );

        assertSame( Drain.Outcome.DRAINED, outcome.get() );
        assertTrue( ( System.nanoTime() - start ) / MS < 2_000, "the interrupt ended the grace" );
        assertTrue( flag.get(), "the interrupt is handed back at the end" );
        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "readiness grace" ) ),
                messages( Level.WARN ).toString() );
    }

    @Test
    void duringTheGraceARealMachineIsUnreadyButStillActiveAndWritable() throws Exception {
        final FakeClock clock = new FakeClock();
        final FakeLeaseStore lease = new FakeLeaseStore( clock );
        final RoleMachine active = new RoleMachine( leaseConfig(), lease, () -> true, clock,
                new RoleListener() {
                    @Override public void acquired( final long epoch, final TakeoverKind kind ) { }
                    @Override public void leaseLost() { }
                }, "2.8.17" );
        active.standbyTick();
        active.openForWrites();
        active.markActive();
        assertTrue( Readiness.of( active ).ready() );
        final Thread t = new Thread( () -> new Drain( new Drain.Deps( active, lease, DRAIN, Duration.ofMillis( 800 ),
                inFlight, collab, jobsOff, audit, () -> budget -> { }, MonotonicClock.SYSTEM ) )
                .stepDown( "sigterm", false ) );
        t.start();
        Thread.sleep( 200 ); // sleep kept: lets the drain sit in its grace period; the assertions check the state held during it

        assertEquals( HaRole.ACTIVE, active.role(), "the role filter still serves writes" );
        assertTrue( active.isOpen(), "the write guard is still open" );
        assertFalse( Readiness.of( active ).ready(), "readiness answers 503, so the proxy stops routing here" );
        t.join( 10_000 );
        assertEquals( HaRole.EXITING, active.role() );
        assertTrue( lease.peek().released() );
    }

    @Test
    void forRuntimeTakesTheReadinessGraceFromTheConfig() {
        final HaRuntime runtime = HaRuntime.forMachine( new HaConfig( HaMode.LEASE, "a", Duration.ofSeconds( 30 ),
                Duration.ofSeconds( 10 ), Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ),
                Duration.ofSeconds( 5 ), Duration.ofMinutes( 30 ), java.net.URI.create( "http://127.0.0.1:1/x" ),
                Duration.ofMillis( 300 ) ), machine );
        final long start = System.nanoTime();

        assertSame( Drain.Outcome.DRAINED, Drain.forRuntime( runtime, store, collab, audit ).stepDown( "sigterm", false ) );

        final long ms = ( System.nanoTime() - start ) / MS;
        assertTrue( ms >= 300 && ms < 2_500, "the 300 ms grace from the config: " + ms + " ms" );
        verify( machine ).withdrawReadiness();
    }

    @Test
    void holdSetRefusesBeforeDraining() throws Exception {
        when( store.read() ).thenReturn( row( true ) );

        assertSame( Drain.Outcome.HOLD_SET, drain( DRAIN ).stepDown( "step_down", true ) );

        verify( machine, never() ).beginDrain();
        verify( machine, never() ).release();
        verifyNoInteractions( collab, jobsOff, audit );
        assertTrue( exits.isEmpty() );
    }

    @Test
    void anUnreadableLeaseRowRefusesAsTheHoldIsUnknown() throws Exception {
        when( store.read() ).thenThrow( new SQLException( "down" ) );

        assertSame( Drain.Outcome.HOLD_SET, drain( DRAIN ).stepDown( "step_down", true ) );

        verify( machine, never() ).beginDrain();
        assertTrue( exits.isEmpty() );
        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "down" ) ), messages( Level.WARN ).toString() );
    }

    @Test
    void secondCallIsAlreadyDraining() {
        final Drain d = drain( DRAIN );
        assertSame( Drain.Outcome.DRAINED, d.stepDown( "step_down", true ) );

        assertSame( Drain.Outcome.ALREADY_DRAINING, d.stepDown( "sigterm", false ) );

        verify( machine, times( 1 ) ).beginDrain();
        verify( machine, times( 1 ) ).release();
        assertEquals( List.of( 0 ), exits );
    }

    @Test
    void aContainerAlreadyDrainingIsAlreadyDraining() {
        when( machine.role() ).thenReturn( HaRole.DRAINING );

        assertSame( Drain.Outcome.ALREADY_DRAINING, drain( DRAIN ).stepDown( "step_down", true ) );

        verify( machine, never() ).beginDrain();
    }

    @Test
    void standbyIsNotActive() {
        for ( final HaRole role : new HaRole[] { HaRole.STANDBY, HaRole.PROMOTING, HaRole.EXITING } ) {
            when( machine.role() ).thenReturn( role );

            assertSame( Drain.Outcome.NOT_ACTIVE, drain( DRAIN ).stepDown( "sigterm", false ), role.name() );
        }
        verify( machine, never() ).beginDrain();
        verify( machine, never() ).release();
        verifyNoInteractions( collab, jobsOff, audit );
        assertTrue( exits.isEmpty() );
    }

    @Test
    void cleanStepDownSavesTheListingAfterTheLeaseIsReleased() {
        final java.util.concurrent.atomic.AtomicReference< Duration > budget = new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer( inv -> steps.add( "audit" ) ).when( audit ).run();

        assertSame( Drain.Outcome.DRAINED, listingDrain( DRAIN, b -> {
            budget.set( b );
            steps.add( "save listing after " + actions( "ha.stepped_down" ).size() + " stepped_down" );
        } ).stepDown( "step_down", false ) );

        final int save = steps.indexOf( "save listing after 1 stepped_down" );
        assertTrue( save >= 0, "saved after the lease was released and ha.stepped_down logged: " + steps );
        assertTrue( steps.indexOf( "audit" ) < steps.indexOf( "release after 0 stepped_down" ) && save > 0, "" + steps );
        assertTrue( budget.get().compareTo( Duration.ofSeconds( 5 ) ) <= 0 && !budget.get().isNegative(),
                "the budget is at most 5 s: " + budget.get() );
    }

    @Test
    void theListingIsCapturedBeforeTheReleaseAndSavedAfterIt() {
        assertSame( Drain.Outcome.DRAINED, listingDrain( DRAIN, () -> steps.add( "capture" ),
                b -> steps.add( "save" ) ).stepDown( "step_down", false ) );

        assertEquals( List.of( "beginDrain", "capture", "release after 0 stepped_down", "save" ), steps,
                "the other slot may write once the lease is released, so the listing is taken before it" );
    }

    @Test
    void noCaptureWhenWritesWereStillInFlightAtTheBound() {
        when( inFlight.getAsInt() ).thenReturn( 1 );
        final java.util.concurrent.atomic.AtomicInteger captures = new java.util.concurrent.atomic.AtomicInteger();

        listingDrain( Duration.ofMillis( 150 ), captures::incrementAndGet, b -> { } ).stepDown( "step_down", false );

        assertEquals( 0, captures.get() );
    }

    @Test
    void theSaveBudgetNeverExceedsWhatRemainsOfTheDrainBound() {
        final java.util.concurrent.atomic.AtomicReference< Duration > budget = new java.util.concurrent.atomic.AtomicReference<>();

        listingDrain( Duration.ofSeconds( 2 ), budget::set ).stepDown( "step_down", false );

        assertTrue( budget.get().compareTo( Duration.ofSeconds( 2 ) ) <= 0, "budget " + budget.get() );
    }

    @Test
    void noSaveWhenWritesWereStillInFlightAtTheBound() {
        when( inFlight.getAsInt() ).thenReturn( 1 );
        final java.util.concurrent.atomic.AtomicInteger saves = new java.util.concurrent.atomic.AtomicInteger();

        assertSame( Drain.Outcome.DRAINED, listingDrain( Duration.ofMillis( 150 ), b -> saves.incrementAndGet() )
                .stepDown( "step_down", false ) );

        assertEquals( 0, saves.get(), "a write may still land after the bound; the older listing stays" );
    }

    @Test
    void noSaveWhenTheReleaseWasNotRecorded() {
        when( machine.release() ).thenReturn( false );
        final java.util.concurrent.atomic.AtomicInteger saves = new java.util.concurrent.atomic.AtomicInteger();

        assertSame( Drain.Outcome.LEASE_LOST, listingDrain( DRAIN, b -> saves.incrementAndGet() )
                .stepDown( "step_down", false ) );

        assertEquals( 0, saves.get() );
    }

    @Test
    void noSaveWhenTheLeaseWasGoneDuringTheDrain() {
        when( machine.role() ).thenReturn( HaRole.ACTIVE, HaRole.ACTIVE, HaRole.EXITING );
        final java.util.concurrent.atomic.AtomicInteger saves = new java.util.concurrent.atomic.AtomicInteger();

        listingDrain( DRAIN, b -> saves.incrementAndGet() ).stepDown( "step_down", false );

        assertEquals( 0, saves.get() );
    }

    @Test
    void aFailingListingSaveDoesNotStopTheHandover() {
        assertSame( Drain.Outcome.DRAINED, listingDrain( DRAIN, b -> {
            throw new IllegalStateException( "disk full" );
        } ).stepDown( "step_down", true ) );

        verify( machine ).release();
        assertEquals( List.of( HaExit.STEPPED_DOWN ), exits, "the exit still happens" );
    }

    @Test
    void singleModeBuildsNoCatchUpAndTouchesNoListingFile() {
        final com.wikantik.TestEngine engine = com.wikantik.TestEngine.build();
        try {
            assertFalse( HaRuntime.current().catchUp().isPresent(), "single mode builds no catch-up" );
            assertFalse( java.nio.file.Files.exists( PageListingSnapshot.savedFile( java.nio.file.Path.of(
                    engine.getWorkDir() ) ) ), "and no listing file" );
        } finally {
            engine.stop();
        }
    }

    @Test
    void singleModeIsSingleMode() {
        final Drain d = new Drain( new Drain.Deps( null, null, DRAIN, inFlight, collab, jobsOff, audit,
                MonotonicClock.SYSTEM ) );

        assertSame( Drain.Outcome.SINGLE_MODE, d.stepDown( "sigterm", false ) );

        verifyNoInteractions( inFlight, collab, jobsOff, audit );
        assertTrue( exits.isEmpty() );
    }

    @Test
    void aReleaseThatLostIsALostLeaseNotAStepDown() {
        when( machine.release() ).thenReturn( false );

        assertSame( Drain.Outcome.LEASE_LOST, drain( DRAIN ).stepDown( "step_down", true ) );

        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "release" ) ), messages( Level.WARN ).toString() );
        assertTrue( actions( "ha.stepped_down" ).isEmpty(), "nothing was handed over" );
        assertEquals( List.of( HaExit.LEASE_LOST ), exits, "the lease-lost exit, not a planned one" );
        final List< LogEvent > lost = actions( "ha.lease_lost" );
        assertEquals( 1, lost.size(), "exit 3 means ha.lease_lost was logged (SA-38), once" );
        assertEquals( "a", field( lost.get( 0 ), "ha.holder" ) );
        assertEquals( "7", field( lost.get( 0 ), "ha.epoch" ) );
    }

    @Test
    void aSigtermReleaseThatLostIsALostLeaseAndDoesNotExit() {
        when( machine.release() ).thenReturn( false );

        assertSame( Drain.Outcome.LEASE_LOST, drain( DRAIN ).stepDown( "sigterm", false ) );

        assertTrue( actions( "ha.stepped_down" ).isEmpty() );
        assertEquals( 1, actions( "ha.lease_lost" ).size() );
        assertTrue( exits.isEmpty(), "Tomcat is already stopping the process" );
    }

    @Test
    void aFailingStepDoesNotStopTheHandover() {
        doThrow( new IllegalStateException( "collab boom" ) ).when( collab ).run();
        doThrow( new IllegalStateException( "audit boom" ) ).when( audit ).run();

        assertSame( Drain.Outcome.DRAINED, drain( DRAIN ).stepDown( "step_down", true ) );

        verify( jobsOff ).run();
        verify( machine ).release();
        assertEquals( List.of( 0 ), exits );
        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "collab boom" ) ), messages( Level.WARN ).toString() );
        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "audit boom" ) ), messages( Level.WARN ).toString() );
    }

    // ---- fix round 1 ---------------------------------------------------------------------------------------------

    @Test
    void anErrorInAStepStillReleasesAndExits() {
        doThrow( new AssertionError( "collab error" ) ).when( collab ).run();

        assertSame( Drain.Outcome.DRAINED, drain( DRAIN ).stepDown( "step_down", true ) );

        verify( jobsOff ).run();
        verify( audit ).run();
        verify( machine ).release();
        assertEquals( 1, actions( "ha.stepped_down" ).size() );
        assertEquals( List.of( 0 ), exits );
    }

    @Test
    void anErrorOutsideTheStepsStillReleasesAndExitsThenPropagates() {
        // the role is read once by the refusal check, then again after the wait: that read throws
        when( machine.role() ).thenReturn( HaRole.ACTIVE ).thenThrow( new AssertionError( "role error" ) );

        assertThrows( AssertionError.class, () -> drain( DRAIN ).stepDown( "step_down", true ) );

        verify( machine ).release();
        assertEquals( 1, actions( "ha.stepped_down" ).size() );
        assertEquals( List.of( 0 ), exits );
    }

    @Test
    void leaseLostDuringTheWaitSkipsTheRestAndDoesNotExit() {
        final AtomicReference< HaRole > role = new AtomicReference<>( HaRole.ACTIVE );
        when( machine.role() ).thenAnswer( inv -> role.get() );
        doAnswer( inv -> {
            role.set( HaRole.DRAINING );
            return null;
        } ).when( machine ).beginDrain();
        when( inFlight.getAsInt() ).thenAnswer( inv -> {
            role.set( HaRole.EXITING );   // the ticker's renew found the lease taken
            return 0;
        } );

        assertSame( Drain.Outcome.LEASE_LOST, drain( DRAIN ).stepDown( "step_down", true ) );

        verify( machine, never() ).release();
        verifyNoInteractions( collab, jobsOff, audit );
        assertTrue( actions( "ha.stepped_down" ).isEmpty() );
        assertTrue( exits.isEmpty(), "the ticker's exit(3) owns the exit" );
    }

    @Test
    void anInterruptedWaitFinishesTheSequenceWithTheFlagClearAndReassertsIt() {
        when( inFlight.getAsInt() ).thenAnswer( inv -> {
            Thread.currentThread().interrupt();
            return 1;
        } );
        final List< Boolean > interruptedDuringAudit = new CopyOnWriteArrayList<>();
        doAnswer( inv -> interruptedDuringAudit.add( Thread.currentThread().isInterrupted() ) ).when( audit ).run();
        final long start = System.nanoTime();

        final Drain.Outcome out = drain( DRAIN ).stepDown( "sigterm", false );

        final boolean reasserted = Thread.interrupted();   // clears it for the next test
        assertSame( Drain.Outcome.DRAINED, out );
        assertTrue( System.nanoTime() - start < 2_000 * MS, "the interrupt ends the wait" );
        assertEquals( List.of( false ), interruptedDuringAudit, "the audit drain's join must not see the interrupt" );
        verify( machine ).release();
        assertTrue( reasserted, "the interrupt is handed back at the end" );
    }

    @Test
    void aSteadyStreamOfReadsDoesNotDelayTheRelease() throws Exception {
        final HaRuntime runtime = HaRuntime.forMachine( new HaConfig( HaMode.LEASE, "a", Duration.ofSeconds( 30 ),
                Duration.ofSeconds( 10 ), Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ),
                Duration.ofSeconds( 5 ), Duration.ofMinutes( 30 ), java.net.URI.create( "http://127.0.0.1:1/x" ),
                Duration.ZERO ), machine );        // no readiness grace: this is about the in-flight wait
        final Drain d = Drain.forRuntime( runtime, store, collab, audit );
        InFlightRequests.enter( false );   // a read that stays in flight the whole time
        try {
            final long start = System.nanoTime();
            assertSame( Drain.Outcome.DRAINED, d.stepDown( "step_down", false ) );
            final long ms = ( System.nanoTime() - start ) / MS;
            assertTrue( ms < 1_000, "released after " + ms + " ms" );
        } finally {
            InFlightRequests.leave( false );
        }
        InFlightRequests.enter( true );    // a write does hold the release, up to the drain bound
        final Drain again = Drain.forRuntime( runtime, store, collab, audit );
        when( machine.role() ).thenReturn( HaRole.ACTIVE );
        try {
            final Thread t = new Thread( () -> {
                try {
                    Thread.sleep( 300 ); // sleep kept: simulates an in-flight write that finishes after 300 ms
                } catch ( final InterruptedException e ) {
                    Thread.currentThread().interrupt();
                }
                InFlightRequests.leave( true );
            } );
            final long start = System.nanoTime();
            t.start();
            assertSame( Drain.Outcome.DRAINED, again.stepDown( "step_down", false ) );
            assertTrue( System.nanoTime() - start >= 300 * MS );
            t.join();
        } finally {
            if ( InFlightRequests.writes() > 0 ) {
                InFlightRequests.leave( true );
            }
        }
    }

    @Test
    void refusalChecksWithoutStarting() throws Exception {
        final Drain d = drain( DRAIN );
        assertTrue( d.refusal().isEmpty(), "an active container without a hold would drain" );
        when( store.read() ).thenReturn( row( true ) );
        assertEquals( java.util.Optional.of( Drain.Outcome.HOLD_SET ), d.refusal() );
        when( machine.role() ).thenReturn( HaRole.STANDBY );
        assertEquals( java.util.Optional.of( Drain.Outcome.NOT_ACTIVE ), d.refusal() );
        assertEquals( java.util.Optional.of( Drain.Outcome.SINGLE_MODE ), new Drain( new Drain.Deps( null, null, DRAIN,
                inFlight, collab, jobsOff, audit, MonotonicClock.SYSTEM ) ).refusal() );
        verify( machine, never() ).beginDrain();
        verifyNoInteractions( collab, jobsOff, audit );

        when( machine.role() ).thenReturn( HaRole.ACTIVE );
        when( store.read() ).thenReturn( row( false ) );
        assertSame( Drain.Outcome.DRAINED, d.stepDown( "step_down", false ) );
        assertEquals( java.util.Optional.of( Drain.Outcome.ALREADY_DRAINING ), d.refusal() );
    }

    @Test
    void forRuntimeReadsTheRuntime() throws Exception {
        final HaRuntime single = HaRuntime.create( new Properties(), () -> {
            throw new javax.naming.NamingException( "unused" );
        } );
        assertSame( Drain.Outcome.SINGLE_MODE, Drain.forRuntime( single, collab, audit ).stepDown( "sigterm", false ) );
        assertFalse( single.drain().isPresent() );
        final Drain d = Drain.forRuntime( single, collab, audit );
        single.setDrain( d );
        assertSame( d, single.drain().orElseThrow() );
    }

    @Test
    void theEngineWiresTheDrain() {
        final com.wikantik.TestEngine engine = com.wikantik.TestEngine.build();
        try {
            final Drain d = HaRuntime.current().drain().orElseThrow();
            assertSame( Drain.Outcome.SINGLE_MODE, d.stepDown( "sigterm", false ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void aSlowListingCaptureIsWarnedAsLengtheningTheWritePause() {
        final java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        final Drain d = new Drain( new Drain.Deps( machine, store, DRAIN, Duration.ZERO, inFlight, collab, jobsOff,
                audit, () -> b -> { }, () -> now.addAndGet( 3_000 * MS ) ) );

        d.stepDown( "step_down", false );

        assertTrue( messages( Level.WARN ).stream().anyMatch( m -> m.contains( "lengthened the write pause" ) ),
                () -> "WARN lines: " + messages( Level.WARN ) );
    }

    @Test
    void aFailureBeforeTheStepsStillReleasesTheFinishedLatch() throws Exception {
        when( machine.holder() ).thenThrow( new IllegalStateException( "boom" ) );
        final Drain d = drain( DRAIN );

        assertThrows( IllegalStateException.class, () -> d.stepDown( "step_down", false ) );

        assertTrue( d.awaitFinished( Duration.ofMillis( 500 ) ) );
    }

    @Test
    void awaitFinishedIsTrueAtOnceWhenNoDrainStarted() throws Exception {
        assertTrue( drain( DRAIN ).awaitFinished( Duration.ofMillis( 10 ) ) );
    }

    @Test
    void awaitFinishedWaitsForTheDrainInProgressAndGivesUpAtTheBound() throws Exception {
        final java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch( 1 );
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch( 1 );
        doAnswer( inv -> {
            inside.countDown();
            go.await();
            return null;
        } ).when( audit ).run();
        final Drain d = drain( DRAIN );
        final Thread t = new Thread( () -> d.stepDown( "step_down", false ) );
        t.start();
        assertTrue( inside.await( 5, java.util.concurrent.TimeUnit.SECONDS ) );

        assertFalse( d.awaitFinished( Duration.ofMillis( 100 ) ), "still draining: gives up at the bound" );
        go.countDown();
        assertTrue( d.awaitFinished( Duration.ofSeconds( 5 ) ), "released once the drain finished" );
        t.join( 5000 );
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    // --- the SIGTERM path with a real machine: stopping first, then the drain (HaDrainServlet's order) ---

    private static HaConfig leaseConfig() {
        return new HaConfig( HaMode.LEASE, "a", Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), java.net.URI.create( "http://127.0.0.1:8080/api/health" ), Duration.ZERO );
    }

    @Test
    void anActiveContainerThatBeganStoppingStillDrainsAndKeepsItsOwnVersion() {
        final FakeClock clock = new FakeClock();
        final FakeLeaseStore lease = new FakeLeaseStore( clock );
        lease.holderVersion = "2.8.16";                  // the row's version before this container took it
        final RoleMachine active = new RoleMachine( leaseConfig(), lease, () -> true, clock,
                new RoleListener() {
                    @Override public void acquired( final long epoch, final TakeoverKind kind ) { }
                    @Override public void leaseLost() { }
                }, "2.8.17" );
        active.standbyTick();
        active.openForWrites();
        active.markActive();
        active.stopAcquiring();                          // the servlet stops acquiring before it drains
        assertFalse( active.handedBack() );
        assertSame( Drain.Outcome.DRAINED, new Drain( new Drain.Deps( active, lease, DRAIN, inFlight, collab, jobsOff,
                audit, MonotonicClock.SYSTEM ) ).stepDown( "sigterm", false ) );
        final LeaseRow row = lease.peek();
        assertTrue( row.released() );
        assertEquals( "2.8.17", row.holderVersion(), "a drained active hands over under its own version" );
        assertEquals( HaRole.EXITING, active.role() );
    }

    @Test
    void aPromotionHandedBackOnStopIsNotDrainedAgain() {
        final FakeClock clock = new FakeClock();
        final FakeLeaseStore lease = new FakeLeaseStore( clock );
        lease.holderVersion = "2.8.17";
        final RoleMachine promoting = new RoleMachine( leaseConfig(), lease, () -> true, clock,
                new RoleListener() {
                    @Override public void acquired( final long epoch, final TakeoverKind kind ) { }
                    @Override public void leaseLost() { }
                }, "2.8.16" );
        promoting.standbyTick();
        promoting.stopAcquiring();
        assertTrue( promoting.handedBack() );
        assertSame( Drain.Outcome.NOT_ACTIVE, new Drain( new Drain.Deps( promoting, lease, DRAIN, inFlight, collab,
                jobsOff, audit, MonotonicClock.SYSTEM ) ).stepDown( "sigterm", false ) );
        assertEquals( "2.8.17", lease.peek().holderVersion() );
        verifyNoInteractions( collab, jobsOff, audit );
    }

    private Drain graceDrain( final Duration bound, final Duration grace ) {
        return new Drain( new Drain.Deps( machine, store, bound, grace, inFlight, collab, jobsOff, audit,
                () -> budget -> { }, MonotonicClock.SYSTEM ) );
    }

    private Drain drain( final Duration bound ) {
        return new Drain( new Drain.Deps( machine, store, bound, inFlight, collab, jobsOff, audit,
                MonotonicClock.SYSTEM ) );
    }

    private Drain listingDrain( final Duration bound, final java.util.function.Consumer< Duration > saver ) {
        return listingDrain( bound, () -> { }, saver );
    }

    private Drain listingDrain( final Duration bound, final Runnable capture,
                                final java.util.function.Consumer< Duration > saver ) {
        return new Drain( new Drain.Deps( machine, store, bound, Duration.ZERO, inFlight, collab, jobsOff, audit,
                () -> {
                    capture.run();
                    return saver;
                }, MonotonicClock.SYSTEM ) );
    }

    private static LeaseRow row( final boolean hold ) {
        final Instant now = Instant.parse( "2026-12-04T00:00:00Z" );
        return new LeaseRow( "a", 7, now.plusSeconds( 30 ), now, false, "test", null, null, hold, false, null, false );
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
