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
import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.guard.WriteGuards;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.naming.NamingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class HaRuntimeTest {

    /** A promotion listener for runtimes that never acquire the lease in the test. */
    private static final RoleListener NO_PROMOTION = new RoleListener() {
        @Override public void acquired( final long epoch, final TakeoverKind kind ) {
            throw new AssertionError( "this test never acquires the lease" );
        }
        @Override public void leaseLost() {
            // nothing to stop
        }
    };

    /** A machine listener for tests that acquire by hand and drive nothing after. */
    private static final RoleListener NO_PROMOTION_ACQUIRED = new RoleListener() {
        @Override public void acquired( final long epoch, final TakeoverKind kind ) {
            // the test releases by hand
        }
        @Override public void leaseLost() {
            // nothing to stop
        }
    };

    private AutoCloseable installed;

    /** A lease-mode runtime's restore leaves writing closed for good: put the single-mode default back. */
    @AfterEach
    void restore() throws Exception {
        HaExit.setForTests( null );
        if ( installed != null ) installed.close();
        HaRuntime.resetForTests();
    }

    /** A terminated executor's worker can still be exiting for a moment, so allow it a bounded time to finish. */
    private static boolean haThreadExists() {
        final long deadline = System.nanoTime() + 2_000_000_000L;
        while ( true ) {
            final boolean alive = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch( t -> t.getName().equals( "wikantik-ha" ) && t.isAlive() );
            if ( !alive || System.nanoTime() > deadline ) {
                return alive;
            }
            Thread.onSpinWait();
        }
    }

    private static Properties lease() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.ha.mode", "lease" );
        return p;
    }

    @Test
    void singleModeHasNoThreadAndAnOpenGuard() throws Exception {
        final HaRuntime r = HaRuntime.create( new Properties(), () -> { throw new NamingException( "unused" ); } );
        installed = HaRuntime.install( r );
        assertSame( WriteGuard.OPEN, r.guard() );
        assertEquals( HaRole.ACTIVE, r.role() );
        assertFalse( r.leaseMode() );
        assertNull( r.machine() );
        assertTrue( Ha.isActive() );
        assertTrue( Ha.mayWrite() );
        r.startWatching( null );
        assertFalse( haThreadExists() );
    }

    @Test
    @RequiresPostgres
    void leaseModeStartsStandbyWithTheGuardClosed() throws Exception {
        final HaRuntime r = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        installed = HaRuntime.install( r );
        assertFalse( WriteGuards.current().isOpen() );
        assertEquals( HaRole.STANDBY, r.role() );
        assertFalse( Ha.isActive() );
        assertFalse( Ha.mayWrite() );
        assertTrue( r.leaseMode() );
        r.close();
        assertFalse( haThreadExists() );
    }

    @Test
    @RequiresPostgres
    void theVersionOverrideReachesTheRoleMachine() throws Exception {
        final Properties p = lease();
        p.setProperty( "wikantik.ha.version", "9.9.9-e2e" );
        final HaRuntime r = HaRuntime.create( p, PostgresTestDb::createDataSource );
        installed = HaRuntime.install( r );
        assertEquals( "9.9.9-e2e", r.machine().version() );
        final HaRuntime plain = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        assertEquals( com.wikantik.api.Release.VERSTR, plain.machine().version() );
    }

    @Test
    void invalidTimingsRefuseStart() {
        final Properties p = lease();
        p.setProperty( "wikantik.ha.lease.deadlineSeconds", "40" );
        assertThrows( IllegalArgumentException.class, () -> HaRuntime.create( p, PostgresTestDb::createDataSource ) );
    }

    @Test
    void leaseModeWithoutADataSourceRefusesStart() {
        final IllegalArgumentException e = assertThrows( IllegalArgumentException.class,
                () -> HaRuntime.create( lease(), () -> { throw new NamingException( "no jndi" ); } ) );
        assertTrue( e.getMessage().contains( "wikantik.ha.mode=lease needs the database" ), e.getMessage() );
    }

    @Test
    @RequiresPostgres
    void leaseLostExitsWithCode3() throws Exception {
        final List< Integer > codes = new ArrayList<>();
        HaExit.setForTests( codes::add );
        final HaRuntime r = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        installed = HaRuntime.install( r );
        r.listener().leaseLost();
        assertEquals( List.of( 3 ), codes );
    }

    @Test
    void leaseModeNeedsAPromotionListener() {
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.STANDBY ) );
        assertThrows( NullPointerException.class, () -> r.startWatching( null ) );
        r.stopWatching();
    }

    @Test
    void startWatchingTwiceIsRefused() {
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.STANDBY ) );
        final RoleListener first = Promotion.forRuntime( r );
        try {
            r.startWatching( first );
            assertThrows( IllegalStateException.class, () -> r.startWatching( NO_PROMOTION ) );
            assertSame( first, r.promotionListener() );
        } finally {
            r.stopWatching();
        }
    }

    @Test
    void promotionTasksRunInOrderAndSurviveFailures() {
        final PromotionTasks t = new PromotionTasks();
        final List< String > ran = new ArrayList<>();
        t.register( "a", () -> ran.add( "a" ) );
        t.register( "b", () -> { throw new IllegalStateException( "boom" ); } );
        t.register( "c", () -> ran.add( "c" ) );
        t.runAll();
        assertEquals( List.of( "a", "c" ), ran );
        assertEquals( List.of( "a", "b", "c" ), t.names() );
    }

    @Test
    @RequiresPostgres
    void stopWatchingKeepsTheMachineGuardUntilRestore() throws Exception {
        final HaRuntime r = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        HaRuntime.install( r );
        r.startWatching( NO_PROMOTION );
        r.stopWatching();
        assertFalse( haThreadExists() );
        assertSame( r.machine(), WriteGuards.current() );
        assertSame( r, HaRuntime.current() );
        r.restore();
        assertFalse( WriteGuards.current().isOpen(), "lease mode never reopens writing at shutdown" );
        assertSame( r, HaRuntime.current(), "the retired runtime stays current" );
        assertEquals( HaRole.EXITING, r.role() );
    }

    @Test
    @RequiresPostgres
    void closingOutOfOrderAffectsOnlyTheClosedRuntime() throws Exception {
        final HaRuntime r1 = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        final HaRuntime r2 = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        HaRuntime.install( r1 );
        HaRuntime.install( r2 );
        r1.close();
        assertSame( r2, HaRuntime.current() );
        assertSame( r2.machine(), WriteGuards.current() );
        r2.close();
        assertSame( r2, HaRuntime.current(), "a lease-mode runtime stays current, retired" );
        assertFalse( WriteGuards.current().isOpen() );
    }

    @Test
    void stopWatchingStopsTheMachineAcquiringFirst() {
        final RoleMachine m = realMachineIn( HaRole.STANDBY );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), m );
        r.stopWatching();
        assertTrue( m.stopping(), "a standby whose engine shuts down must never take the lease" );
    }

    @Test
    void beginStoppingStopsTheMachineAcquiringAndIsANoOpInSingleMode() {
        final RoleMachine m = realMachineIn( HaRole.STANDBY );
        HaRuntime.forMachine( fastRefresh(), m ).beginStopping();
        assertTrue( m.stopping() );
        HaRuntime.current().beginStopping();   // single mode: nothing to stop
    }

    @Test
    void theActiveJobsStayOffOnceAPromotionIsHandedBack() {
        final FakeClock clock = new FakeClock();
        final FakeLeaseStore store = new FakeLeaseStore( clock );
        final RoleMachine m = new RoleMachine( fastRefresh(), store, () -> true, clock, NO_PROMOTION_ACQUIRED, "t" );
        m.standbyTick();                                 // the never-held row: acquired, PROMOTING
        assertEquals( HaRole.PROMOTING, m.role() );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), m, store );
        r.setActiveJobsAllowed( true );                  // the promotion's jobs step had already run
        r.beginStopping();                               // the SIGTERM drain request
        assertTrue( m.handedBack() );
        assertEquals( HaRole.EXITING, m.role() );
        assertTrue( store.peek().released() );
        assertFalse( r.activeJobsAllowed(), "an abandoned promotion runs no active-only job" );
        r.setActiveJobsAllowed( true );                  // a promotion step landing late changes nothing
        assertFalse( r.activeJobsAllowed() );
    }

    @Test
    void beginStoppingLeavesAnActiveContainerAndItsJobsToTheDrain() {
        final RoleMachine active = realMachineIn( HaRole.ACTIVE );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), active );
        r.setActiveJobsAllowed( true );
        r.beginStopping();
        assertFalse( active.handedBack() );
        assertEquals( HaRole.ACTIVE, active.role() );
        assertTrue( r.activeJobsAllowed() );
    }

    @Test
    void stopWatchingHandsBackAPromotionInProgress() {
        final FakeClock clock = new FakeClock();
        final FakeLeaseStore store = new FakeLeaseStore( clock );
        final RoleMachine m = new RoleMachine( fastRefresh(), store, () -> true, clock, NO_PROMOTION_ACQUIRED, "t" );
        m.standbyTick();
        HaRuntime.forMachine( fastRefresh(), m, store ).stopWatching();
        assertEquals( HaRole.EXITING, m.role(), "an engine shutting down mid-promotion never turns active" );
        assertTrue( store.peek().released() );
    }

    private static HaConfig fastRefresh() {
        return new HaConfig( HaMode.LEASE, "t", java.time.Duration.ofSeconds( 30 ), java.time.Duration.ofSeconds( 10 ),
                java.time.Duration.ofSeconds( 20 ), java.time.Duration.ofSeconds( 30 ), java.time.Duration.ofMillis( 20 ),
                java.time.Duration.ofSeconds( 10 ), java.time.Duration.ofMinutes( 30 ),
                java.net.URI.create( "http://127.0.0.1:1/x" ), java.time.Duration.ZERO );
    }

    /** A machine stuck in {@code role}; its ticks do nothing. */
    private static RoleMachine machineIn( final HaRole role ) {
        final RoleMachine m = org.mockito.Mockito.mock( RoleMachine.class );
        org.mockito.Mockito.when( m.role() ).thenReturn( role );
        // A promotion step runs while the (stubbed) role is PROMOTING, as the real machine does.
        org.mockito.Mockito.when( m.runPromotionStep( org.mockito.ArgumentMatchers.any() ) ).thenAnswer( inv -> {
            if ( m.role() != HaRole.PROMOTING ) {
                return false;
            }
            inv.< Runnable >getArgument( 0 ).run();
            return true;
        } );
        return m;
    }

    /**
     * A catch-up mock whose periodic passes record the thread they ran on and what the standby check said; the
     * first pass fails. Recording this runtime's own thread keeps the assertions apart from any other catch-up
     * thread alive in the JVM.
     */
    private static StandbyCatchUp recordingCatchUp( final List< Thread > threads, final List< Boolean > standby ) {
        final StandbyCatchUp catchUp = org.mockito.Mockito.mock( StandbyCatchUp.class );
        org.mockito.Mockito.when( catchUp.runIfStandby( org.mockito.ArgumentMatchers.any() ) ).thenAnswer( inv -> {
            threads.add( Thread.currentThread() );
            final boolean isStandby = inv.< java.util.function.BooleanSupplier >getArgument( 0 ).getAsBoolean();
            standby.add( isStandby );
            if ( threads.size() == 1 ) throw new AssertionError( "the first run fails" );
            return isStandby ? java.util.Optional.of( new StandbyCatchUp.Result( 0, 0, 0, false ) )
                    : java.util.Optional.empty();
        } );
        return catchUp;
    }

    private static void awaitPasses( final List< Thread > threads, final int passes ) throws InterruptedException {
        await().atMost( Duration.ofSeconds( 5 ) ).pollInterval( Duration.ofMillis( 5 ) ).until( () -> threads.size() >= passes );
        assertTrue( threads.size() >= passes, "runs, including after a failing one: " + threads.size() );
    }

    @Test
    void aStandbyCatchesUpEveryRefreshOnItsOwnThread() throws Exception {
        final List< Thread > threads = java.util.Collections.synchronizedList( new ArrayList<>() );
        final List< Boolean > standby = java.util.Collections.synchronizedList( new ArrayList<>() );
        final StandbyCatchUp catchUp = recordingCatchUp( threads, standby );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.STANDBY ) );
        r.setCatchUp( catchUp );
        assertSame( catchUp, r.catchUp().orElseThrow() );
        try {
            r.startWatching( NO_PROMOTION );
            awaitPasses( threads, 3 );
            assertTrue( threads.stream().allMatch( t -> "wikantik-ha-catchup".equals( t.getName() ) ),
                    threads.toString() );
            assertEquals( 1, java.util.Set.copyOf( threads ).size(), "one thread runs every pass" );
            assertTrue( standby.stream().allMatch( Boolean::booleanValue ), standby.toString() );
        } finally {
            r.stopWatching();
        }
        threads.get( 0 ).join( 1_000 ); // the executor has terminated; its worker is finishing its exit
        assertFalse( threads.get( 0 ).isAlive(), "stopWatching stops the catch-up thread" );
        org.mockito.Mockito.verify( catchUp ).requestStop();
        final int runs = threads.size();
        Thread.sleep( 100 ); // sleep kept: negative check, nothing may run after stopWatching
        assertEquals( runs, threads.size(), "no run after stopWatching" );
        org.mockito.Mockito.verify( catchUp, org.mockito.Mockito.never() ).runFinal( org.mockito.ArgumentMatchers.anyBoolean() );
        org.mockito.Mockito.verify( catchUp, org.mockito.Mockito.never() ).runOnce();
    }

    @Test
    void onlyAStandbyCatchesUp() throws Exception {
        final List< Thread > threads = java.util.Collections.synchronizedList( new ArrayList<>() );
        final List< Boolean > standby = java.util.Collections.synchronizedList( new ArrayList<>() );
        final StandbyCatchUp catchUp = recordingCatchUp( threads, standby );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.ACTIVE ) );
        r.setCatchUp( catchUp );
        try {
            r.startWatching( NO_PROMOTION );
            awaitPasses( threads, 3 );
            assertTrue( threads.get( 0 ).isAlive() );
        } finally {
            r.stopWatching();
        }
        assertFalse( standby.contains( true ), "an active container's passes are told it is not a standby" );
        org.mockito.Mockito.verify( catchUp, org.mockito.Mockito.never() ).runFinal( org.mockito.ArgumentMatchers.anyBoolean() );
        org.mockito.Mockito.verify( catchUp, org.mockito.Mockito.never() ).runOnce();
    }

    @Test
    void singleModeStartsNoCatchUpThread() throws Exception {
        final HaRuntime r = HaRuntime.create( new Properties(), () -> { throw new NamingException( "unused" ); } );
        final StandbyCatchUp catchUp = org.mockito.Mockito.mock( StandbyCatchUp.class );
        r.setCatchUp( catchUp );
        r.startWatching( null );
        Thread.sleep( 100 ); // sleep kept: negative check, no catch-up thread may start
        r.stopWatching();
        org.mockito.Mockito.verifyNoInteractions( catchUp );
    }

    @Test
    void anErrorInATickDoesNotStopTheTicking() throws Exception {
        final com.wikantik.ha.LeaseStore store = org.mockito.Mockito.mock( com.wikantik.ha.LeaseStore.class );
        final java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.when( store.read() ).thenAnswer( inv -> {
            if ( reads.incrementAndGet() == 1 ) throw new AssertionError( "boom" );
            throw new java.sql.SQLException( "down" );
        } );
        final HaConfig cfg = new HaConfig( HaMode.LEASE, "t", java.time.Duration.ofSeconds( 30 ),
                java.time.Duration.ofSeconds( 10 ), java.time.Duration.ofSeconds( 20 ), java.time.Duration.ofMillis( 30 ),
                java.time.Duration.ofSeconds( 30 ), java.time.Duration.ofSeconds( 10 ), java.time.Duration.ofMinutes( 30 ),
                java.net.URI.create( "http://127.0.0.1:1/x" ), java.time.Duration.ZERO );
        final RoleMachine m = new RoleMachine( cfg, store, () -> true, MonotonicClock.SYSTEM, null, "t" );
        final HaRuntime r = HaRuntime.forMachine( cfg, m );
        try {
            r.startWatching( NO_PROMOTION );
            await().atMost( Duration.ofSeconds( 5 ) ).pollInterval( Duration.ofMillis( 5 ) ).until( () -> reads.get() >= 3 );
            assertTrue( reads.get() >= 3, "ticks after the Error: " + reads.get() );
        } finally {
            r.close();
        }
    }

    @Test
    void restoreAfterTheLeaseIsReleasedLeavesTheGuardClosed() {
        assertTrue( WriteGuards.current().isOpen(), "the test starts with an open guard" );
        final FakeClock clock = new FakeClock();
        final RoleMachine m = new RoleMachine( fastRefresh(), new FakeLeaseStore( clock ), () -> true, clock,
                NO_PROMOTION_ACQUIRED, "t" );
        m.standbyTick();                       // an empty row: acquired at once
        assertEquals( HaRole.PROMOTING, m.role() );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), m );
        HaRuntime.install( r );
        assertTrue( m.release() );

        r.restore();

        assertFalse( WriteGuards.current().isOpen(), "a container that released the lease never writes again" );
        assertSame( r, HaRuntime.current() );
        assertEquals( HaRole.EXITING, r.role() );
    }

    @Test
    void restoreOutOfOrderAfterTheLeaseIsGoneHandsTheClosedGuardOn() {
        final HaRuntime gone = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.EXITING ) );
        final HaRuntime later = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.STANDBY ) );
        HaRuntime.install( gone );
        HaRuntime.install( later );

        gone.restore();
        later.restore();

        assertFalse( WriteGuards.current().isOpen() );
    }

    // ---- final review I-1: restore never reopens writing in lease mode ------------------------------------------

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource( value = HaRole.class, names = { "STANDBY", "ACTIVE", "DRAINING" } )
    void restoreInLeaseModeLeavesNothingWritingWhateverTheRole( final HaRole role ) {
        assertTrue( WriteGuards.current().isOpen(), "the test starts with an open guard" );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), realMachineIn( role ) );
        assertEquals( role, r.role() );
        r.setActiveJobsAllowed( role != HaRole.STANDBY );
        HaRuntime.install( r );

        r.restore();

        assertFalse( Ha.isActive(), "no active-only job may start after shutdown" );
        assertFalse( Ha.mayWrite(), "the new active may already have taken over" );
        assertThrows( com.wikantik.jdbc.guard.WriteRefusedException.class,
                () -> WriteGuards.current().check( "a leftover background write" ) );
        final HaRuntime after = HaRuntime.current();
        assertTrue( after.leaseMode(), "never the single-mode default" );
        assertEquals( HaRole.EXITING, after.role() );
        assertFalse( after.activeJobsAllowed() );
        after.setActiveJobsAllowed( true );    // a promotion step racing the shutdown
        assertFalse( Ha.isActive(), "a retired runtime never turns the active-only jobs back on" );
        assertFalse( after.guard().isOpen() );
    }

    /** A real machine (on a fake lease) brought to {@code role}: STANDBY, ACTIVE or DRAINING. */
    private static RoleMachine realMachineIn( final HaRole role ) {
        final FakeClock clock = new FakeClock();
        final RoleMachine m = new RoleMachine( fastRefresh(), new FakeLeaseStore( clock ), () -> true, clock,
                NO_PROMOTION_ACQUIRED, "t" );
        if ( role != HaRole.STANDBY ) {
            m.standbyTick();                   // an empty row: acquired at once
            m.openForWrites();
            m.markActive();
        }
        if ( role == HaRole.DRAINING ) {
            m.beginDrain();
        }
        return m;
    }

    @Test
    void restoreInLeaseModeRetiresTheMachineSoAGuardHeldElsewhereClosesToo() {
        final FakeClock clock = new FakeClock();
        final RoleMachine m = new RoleMachine( fastRefresh(), new FakeLeaseStore( clock ), () -> true, clock,
                NO_PROMOTION_ACQUIRED, "t" );
        m.standbyTick();                       // an empty row: acquired at once
        m.openForWrites();
        m.markActive();
        assertTrue( m.isOpen() );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), m );
        HaRuntime.install( r );

        r.restore();

        assertFalse( m.isOpen(), "a GuardedDataSource wrapped over the machine must refuse writes too" );
        assertEquals( HaRole.EXITING, m.role() );
    }

    @Test
    void restoreInSingleModeLeavesWritingOpenAsToday() throws Exception {
        final HaRuntime before = HaRuntime.current();
        final HaRuntime r = HaRuntime.create( new Properties(), () -> { throw new NamingException( "unused" ); } );
        HaRuntime.install( r );

        r.restore();

        assertTrue( Ha.isActive() );
        assertTrue( Ha.mayWrite() );
        assertDoesNotThrow( () -> WriteGuards.current().check( "a single-mode write" ) );
        assertSame( before, HaRuntime.current() );
    }

    @Test
    void resetForTestsReinstallsTheSingleModeDefault() {
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.STANDBY ) );
        HaRuntime.install( r );
        r.restore();

        HaRuntime.resetForTests();

        assertFalse( HaRuntime.current().leaseMode() );
        assertTrue( Ha.isActive() );
        assertTrue( Ha.mayWrite() );
    }

    // ---- final review I-3: the self-probe waits 5 s (design C3) --------------------------------------------------

    @Test
    void theSelfProbeWaitsUpToFiveSecondsForTheHealthAnswer() throws Exception {
        final com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress( "127.0.0.1", 0 ), 0 );
        server.createContext( "/api/health", exchange -> {
            try {
                Thread.sleep( 3_000 ); // sleep kept: simulates a step slower than 2 s, inside 5 s
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders( 200, -1 );
            exchange.close();
        } );
        server.start();
        try {
            final Properties p = lease();
            p.setProperty( "wikantik.ha.probeUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/api/health" );
            final HaRuntime r = HaRuntime.create( p, () -> org.mockito.Mockito.mock( javax.sql.DataSource.class ) );
            assertTrue( r.machine().probe().ok(), "a health answer after 3 s is within the 5 s probe timeout" );
        } finally {
            server.stop( 0 );
        }
    }

    // ---- lease loss and shutdown (Task 12 follow-ups) -----------------------------------------------------------

    @Test
    void leaseLostTurnsTheActiveJobsOffBeforeExiting() {
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.EXITING ) );
        r.setActiveJobsAllowed( true );
        final List< String > atExit = new ArrayList<>();
        HaExit.setForTests( code -> atExit.add( code + " jobs=" + r.activeJobsAllowed() ) );

        r.listener().leaseLost();

        assertEquals( List.of( "3 jobs=false" ), atExit );
    }

    @Test
    void stopWatchingWaitsForAnInFlightPromotionAndSkipsItsRemainingSteps() throws Exception {
        final RoleMachine m = machineIn( HaRole.PROMOTING );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), m );
        final java.util.concurrent.CountDownLatch inCatchUp = new java.util.concurrent.CountDownLatch( 1 );
        final StandbyCatchUp catchUp = org.mockito.Mockito.mock( StandbyCatchUp.class );
        org.mockito.Mockito.when( catchUp.runFinal( org.mockito.ArgumentMatchers.anyBoolean() ) ).thenAnswer( inv -> {
            inCatchUp.countDown();
            Thread.sleep( 300 ); // sleep kept: simulates a slow in-flight promotion step
            return new StandbyCatchUp.Result( 0, 0, 0, false );
        } );
        final Promotion p = new Promotion( m, catchUp, new PromotionTasks(), r, MonotonicClock.SYSTEM );
        r.startWatching( p );
        p.acquired( 4, TakeoverKind.PLANNED );
        assertTrue( inCatchUp.await( 5, java.util.concurrent.TimeUnit.SECONDS ) );

        try ( com.wikantik.testing.LogCapture log = new com.wikantik.testing.LogCapture( Promotion.class,
                org.apache.logging.log4j.Level.WARN ) ) {
            r.stopWatching();
            assertTrue( log.at( org.apache.logging.log4j.Level.WARN ).isEmpty(), "it ended within the bound" );
        }

        p.awaitFinished( java.time.Duration.ofMillis( 1 ) );   // already over: stopWatching waited for it
        org.mockito.Mockito.verify( m, org.mockito.Mockito.never() ).openForWrites();
        org.mockito.Mockito.verify( m, org.mockito.Mockito.never() ).markActive();
        assertFalse( r.activeJobsAllowed() );
    }

    @Test
    void stopWatchingGivesUpOnAStuckPromotionAfterTwoSecondsWithAWarn() throws Exception {
        final RoleMachine m = machineIn( HaRole.PROMOTING );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), m );
        final java.util.concurrent.CountDownLatch inCatchUp = new java.util.concurrent.CountDownLatch( 1 );
        final java.util.concurrent.CountDownLatch unblock = new java.util.concurrent.CountDownLatch( 1 );
        final StandbyCatchUp catchUp = org.mockito.Mockito.mock( StandbyCatchUp.class );
        org.mockito.Mockito.when( catchUp.runFinal( org.mockito.ArgumentMatchers.anyBoolean() ) ).thenAnswer( inv -> {
            inCatchUp.countDown();
            unblock.await( 30, java.util.concurrent.TimeUnit.SECONDS );
            return new StandbyCatchUp.Result( 0, 0, 0, false );
        } );
        final Promotion p = new Promotion( m, catchUp, new PromotionTasks(), r, MonotonicClock.SYSTEM );
        r.startWatching( p );
        p.acquired( 4, TakeoverKind.PLANNED );
        assertTrue( inCatchUp.await( 5, java.util.concurrent.TimeUnit.SECONDS ) );

        try ( com.wikantik.testing.LogCapture log = new com.wikantik.testing.LogCapture( Promotion.class,
                org.apache.logging.log4j.Level.WARN ) ) {
            final long start = System.nanoTime();
            r.stopWatching();
            final long ms = ( System.nanoTime() - start ) / 1_000_000L;
            assertTrue( ms >= 1_900 && ms < 3_500, "stopWatching took " + ms + " ms" );
            assertTrue( log.at( org.apache.logging.log4j.Level.WARN ).stream().anyMatch( e -> e.getMessage()
                    .getFormattedMessage().contains( "still running" ) ), log.events().toString() );
        } finally {
            unblock.countDown();
        }

        p.awaitFinished( java.time.Duration.ofSeconds( 5 ) );
        org.mockito.Mockito.verify( m, org.mockito.Mockito.never() ).openForWrites();
    }
}
