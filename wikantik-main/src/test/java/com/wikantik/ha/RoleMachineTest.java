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

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The role state machine on one fake time line: lease 30 s, renew 10 s, deadline 20 s, poll 5 s, hold 30 min. */
class RoleMachineTest {

    private final FakeClock clock = new FakeClock();
    private final FakeLeaseStore store = new FakeLeaseStore( clock );
    private final AtomicBoolean probeOk = new AtomicBoolean( true );
    private LogCapture events;

    @BeforeEach
    void capture() {
        events = new LogCapture( HaEvents.LOGGER_NAME, Level.INFO );
    }

    @AfterEach
    void release() {
        events.close();
    }

    @Test
    void renewsOnlyAfterAGoodProbe() {
        final RoleMachine a = activeAt0( "a" );
        probeOk.set( false );
        clock.at( 10 );
        a.activeTick();
        assertEquals( 0, store.renewCalls );
        probeOk.set( true );
        a.activeTick();
        assertEquals( 1, store.renewCalls );
    }

    @Test
    void deadlinePassesBeforeTheDatabaseExpiry() {
        final RoleMachine a = activeAt0( "a" );
        clock.at( 10 );
        a.activeTick();
        store.failing = true;
        clock.at( 20 );
        a.activeTick();
        clock.at( 29 );
        assertTrue( a.isOpen(), "inside the deadline (10 s + 20 s)" );
        clock.at( 30 );
        assertFalse( a.isOpen(), "the deadline counted from before the 10 s renew has passed" );
        assertFalse( store.peek().expired(), "while the database still holds the lease until 40 s" );
        clock.at( 41 );
        assertTrue( store.peek().expired() );
    }

    @Test
    void deadlineCountsFromBeforeASlowRenew() {
        final RoleMachine a = activeAt0( "a" );
        clock.at( 10 );
        store.renewLatency = Duration.ofSeconds( 3 );
        a.activeTick();                       // the database renewed at 10 s; the answer arrived at 13 s
        clock.at( 29 );
        assertTrue( a.isOpen() );
        clock.at( 30 );
        assertFalse( a.isOpen(), "the deadline runs from 10 s, when the renew was sent, not 13 s" );
    }

    @Test
    void pastTheDeadlineAGoodRenewReopensTheGuard() {
        final RoleMachine a = activeAt0( "a" );
        clock.at( 10 );
        a.activeTick();
        store.failing = true;
        for ( long t = 20; t <= 30; t += 10 ) {
            clock.at( t );
            a.activeTick();
        }
        assertFalse( a.isOpen() );
        clock.at( 35 );
        store.failing = false;
        clock.at( 40 );
        a.activeTick();
        assertTrue( a.isOpen(), "a renew with the same epoch reopens the guard" );
        assertEquals( 1, a.epoch() );
        assertEquals( 1, actions( "ha.deadline_passed" ).size() );
    }

    @Test
    void exitsOnlyWhenTheLeaseIsTaken() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        a.openForWrites();
        a.markActive();
        store.failing = true;
        for ( long t = 10; t <= 120; t += 10 ) {
            clock.at( t );
            a.activeTick();
        }
        assertEquals( 0, rec.lost, "an unreachable database never counts as a lost lease" );
        assertEquals( 1, actions( "ha.deadline_passed" ).size(), "logged once per outage, not once per tick" );
        assertEquals( HaRole.ACTIVE, a.role() );
        store.failing = false;
        store.heldBy( "b", 2 );
        clock.at( 130 );
        a.activeTick();
        assertEquals( 1, rec.lost );
        assertEquals( HaRole.EXITING, a.role() );
        assertFalse( a.isOpen() );
        assertEquals( 1, actions( "ha.lease_lost" ).size() );
        clock.at( 140 );
        a.activeTick();
        assertEquals( 1, rec.lost, "an exiting machine does not renew again" );
    }

    @Test
    void eachOutageLogsTheDeadlineOnce() {
        final RoleMachine a = activeAt0( "a" );
        store.failing = true;
        for ( long t = 10; t <= 50; t += 10 ) {
            clock.at( t );
            a.activeTick();
        }
        store.failing = false;
        clock.at( 60 );
        a.activeTick();
        assertTrue( a.isOpen() );
        store.failing = true;
        for ( long t = 70; t <= 110; t += 10 ) {
            clock.at( t );
            a.activeTick();
        }
        assertEquals( 2, actions( "ha.deadline_passed" ).size() );
    }

    @Test
    void renewLandingPastItsDeadlineLogsTheDeadline() {
        final RoleMachine a = activeAt0( "a" );
        clock.at( 10 );
        store.renewLatency = Duration.ofSeconds( 25 );
        a.activeTick();                       // sent at 10 s, answered at 35 s: the new deadline (30 s) has passed
        assertFalse( a.isOpen() );
        assertEquals( 1, actions( "ha.deadline_passed" ).size() );
        store.renewLatency = Duration.ZERO;
        clock.at( 40 );
        a.activeTick();
        assertTrue( a.isOpen() );
        assertEquals( 1, actions( "ha.deadline_passed" ).size() );
    }

    @Test
    void releaseDuringARenewIsNotALostLease() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        a.openForWrites();
        a.markActive();
        a.beginDrain();
        store.duringRenew = () -> {
            store.duringRenew = () -> { };
            assertTrue( a.release() );        // the drain thread's release commits while the renew is in flight
        };
        clock.at( 10 );
        a.activeTick();
        assertEquals( 0, rec.lost, "a planned release must not exit as a lost lease" );
        assertTrue( actions( "ha.lease_lost" ).isEmpty() );
        assertEquals( HaRole.EXITING, a.role() );
        assertFalse( a.isOpen() );
    }

    @Test
    void lostAcquireAcknowledgementIsReleasedAndRetakenAsPlanned() {
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        store.loseNextAcquireAck = true;
        b.standbyTick();                      // the update committed, the caller saw an SQLException
        assertEquals( HaRole.STANDBY, b.role() );
        assertEquals( "b", store.peek().holder() );
        for ( long t = 5; t <= 10; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( List.of( "2:PLANNED" ), rec.acquired, "released the stranded epoch 1, so retaken at once" );
        assertEquals( HaRole.PROMOTING, b.role() );
        assertEquals( null, store.lastUnplannedTakeover, "no unplanned takeover to arm the hold window" );
    }

    @Test
    void aStrandedReleaseThatFindsNoRowIsNotTakenAsDone() throws Exception {
        final LeaseStore mocked = org.mockito.Mockito.mock( LeaseStore.class );
        final java.time.Instant t = java.time.Instant.parse( "2026-12-03T00:00:00Z" );
        org.mockito.Mockito.when( mocked.read() ).thenReturn( new LeaseRow( "b", 3, t.plusSeconds( 30 ), t, false, "v",
                t, TakeoverKind.UNPLANNED, false, false, null ) );
        org.mockito.Mockito.when( mocked.release( "b", 3 ) ).thenReturn( false );
        final RoleMachine b = new RoleMachine( config( "b" ), mocked, probeOk::get, clock, new Recorder(), "v" );
        try ( LogCapture log = new LogCapture( RoleMachine.class, Level.INFO ) ) {
            b.standbyTick();

            org.mockito.Mockito.verify( mocked ).release( "b", 3 );
            assertTrue( messages( log, Level.WARN ).stream().anyMatch( m -> m.contains( "was not released" ) ),
                    messages( log, Level.WARN ).toString() );
            assertTrue( messages( log, Level.INFO ).stream().noneMatch( m -> m.contains( "Released the stranded" ) ),
                    messages( log, Level.INFO ).toString() );
        }
        assertEquals( HaRole.STANDBY, b.role() );
    }

    @Test
    void aStrandedReleaseThatCommitsIsLoggedAsDone() throws Exception {
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        store.loseNextAcquireAck = true;
        b.standbyTick();                      // the update committed, the caller saw an SQLException
        try ( LogCapture log = new LogCapture( RoleMachine.class, Level.INFO ) ) {
            clock.at( 5 );
            b.standbyTick();

            assertTrue( store.peek().released() );
            assertTrue( messages( log, Level.INFO ).stream().anyMatch( m -> m.contains( "Released the stranded" ) ),
                    messages( log, Level.INFO ).toString() );
        }
    }

    @Test
    void releaseOnAStandbyIsANoOp() {
        store.heldBy( "other", 4 );
        final RoleMachine b = machine( "b", new Recorder() );
        assertFalse( b.release() );
        assertEquals( HaRole.STANDBY, b.role() );
        assertEquals( "other", store.peek().holder() );
    }

    @Test
    void failedReadResetsTheWindow() {
        store.heldBy( "other", 1 );
        clock.at( 31 );                       // expired at 30 on the database clock, never renewed again
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        long t = 31;
        for ( ; t <= 56; t += 5 ) {           // 25 s of good reads
            clock.at( t );
            b.standbyTick();
        }
        store.failing = true;
        clock.at( t );
        b.standbyTick();                      // one failed read at 61
        store.failing = false;
        final long restart = t + 5;
        for ( t = restart; t <= restart + 25; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( 0, store.acquireCalls, "25 s + a failure + 25 s is not a full window" );
        clock.at( restart + 30 );
        b.standbyTick();
        assertEquals( 1, store.acquireCalls );
        assertEquals( HaRole.PROMOTING, b.role() );
        assertEquals( List.of( "2:UNPLANNED" ), rec.acquired );
    }

    @Test
    void databaseOutageOf60sCausesNoSwitch() {
        final RoleMachine a = activeAt0( "a" );
        final Recorder recB = new Recorder();
        final RoleMachine b = machine( "b", recB );
        store.failing = true;
        long reopenedAt = -1;
        for ( long t = 0; t <= 120; t += 5 ) {
            clock.at( t );
            if ( t == 60 ) store.failing = false;
            b.standbyTick();
            if ( t > 0 && t % 10 == 0 ) a.activeTick();
            if ( t == 25 ) assertFalse( a.isOpen(), "the guard is closed during the outage" );
            if ( t >= 60 && reopenedAt < 0 && a.isOpen() ) reopenedAt = t;
        }
        assertEquals( 1, a.epoch() );
        assertEquals( "a", store.peek().holder() );
        assertEquals( 1, store.peek().epoch() );
        assertEquals( HaRole.STANDBY, b.role() );
        assertTrue( recB.acquired.isEmpty() );
        assertTrue( reopenedAt >= 60 && reopenedAt <= 70, "reopened at " + reopenedAt );
        assertTrue( a.isOpen() );
    }

    @Test
    void releasedLeaseIsTakenAtOnce() {
        store.heldBy( "other", 3 );
        store.released = true;
        store.holder = null;
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        b.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired );
        assertEquals( 4, b.epoch() );
        assertEquals( HaRole.PROMOTING, b.role() );
        assertFalse( b.isOpen(), "the guard stays closed until promotion opens it" );
    }

    @Test
    void neverHeldLeaseIsTakenAtOnce() {
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        b.standbyTick();
        assertEquals( List.of( "1:PLANNED" ), rec.acquired );
        assertEquals( "b", store.peek().holder() );
    }

    @Test
    void holdBlocksAndLogsOncePerMinute() {
        store.heldBy( "other", 5 );
        store.hold = true;
        final RoleMachine b = machine( "b", new Recorder() );
        for ( long t = 31; t <= 31 + 130; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        final List< LogEvent > suppressed = actions( "ha.failover_suppressed" );
        assertEquals( 3, suppressed.size() );
        suppressed.forEach( e -> assertEquals( "hold_set", field( e, "ha.reason" ) ) );
        assertEquals( "5", field( suppressed.get( 0 ), "ha.epoch" ) );
        assertEquals( 0, store.acquireCalls );
        assertEquals( HaRole.STANDBY, b.role() );
    }

    @Test
    void suppressedAcquireLogsHoldWindow() {
        store.heldBy( "other", 2 );
        store.lastUnplannedTakeover = store.now();   // the previous unplanned takeover was just now
        final RoleMachine b = machine( "b", new Recorder() );
        for ( long t = 31; t <= 31 + 50; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        final List< LogEvent > suppressed = actions( "ha.failover_suppressed" );
        assertEquals( 1, suppressed.size(), "the hold it set is not logged again inside the minute" );
        assertEquals( "hold_window", field( suppressed.get( 0 ), "ha.reason" ) );
        assertEquals( HaRole.STANDBY, b.role() );
        assertTrue( store.peek().hold() );
        assertEquals( 2, store.peek().epoch() );
    }

    @Test
    void probeFailingAtStartOnlyDelaysTheRenew() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        probeOk.set( false );
        clock.at( 10 );
        a.activeTick();
        assertEquals( 0, store.renewCalls );
        a.openForWrites();
        probeOk.set( true );
        clock.at( 20 );
        a.activeTick();
        assertEquals( 1, store.renewCalls );
        assertEquals( store.now(), store.peek().renewed(), "renewed at 20 s" );
        assertEquals( 0, rec.lost );
        assertTrue( a.isOpen() );
        clock.at( 39 );
        assertTrue( a.isOpen(), "the deadline now runs from the 20 s renew" );
    }

    @Test
    void lostLeaseDuringPromotionKeepsTheGuardClosed() {
        final RoleMachine a = machine( "a", new Recorder() );
        a.standbyTick();
        store.heldBy( "b", 2 );
        clock.at( 10 );
        a.activeTick();
        a.openForWrites();
        a.markActive();
        assertEquals( HaRole.EXITING, a.role() );
        assertFalse( a.isOpen() );
    }

    @Test
    void releaseClosesTheGuardAndHandsTheLeaseBack() {
        final RoleMachine a = activeAt0( "a" );
        a.beginDrain();
        assertEquals( HaRole.DRAINING, a.role() );
        assertTrue( a.isOpen(), "in-flight work may still finish while draining" );
        assertTrue( a.release() );
        assertFalse( a.isOpen() );
        assertEquals( HaRole.EXITING, a.role() );
        assertTrue( store.peek().released() );
    }

    @Test
    void failedReleaseStillClosesTheGuard() {
        final RoleMachine a = activeAt0( "a" );
        a.beginDrain();
        store.failing = true;
        assertFalse( a.release() );
        assertFalse( a.isOpen() );
        assertEquals( HaRole.EXITING, a.role() );
    }

    @Test
    void describeNamesRoleEpochAndDeadline() {
        final RoleMachine a = activeAt0( "a" );
        assertEquals( "role=active epoch=1 writable=true deadline=ok", a.describe() );
        clock.at( 20 );
        assertEquals( "role=active epoch=1 writable=true deadline=passed", a.describe() );
        final RoleMachine b = machine( "b", new Recorder() );
        assertEquals( "role=standby epoch=0 writable=false deadline=passed", b.describe() );
    }

    @Test
    void nanosSinceRenewCountsFromBeforeTheLastRenew() {
        final RoleMachine b = machine( "b", new Recorder() );
        assertEquals( -1, b.nanosSinceRenew(), "never held" );
        final RoleMachine a = activeAt0( "a" );
        clock.at( 7 );
        assertEquals( Duration.ofSeconds( 7 ).toNanos(), a.nanosSinceRenew() );
        clock.at( 10 );
        a.activeTick();
        clock.at( 12 );
        assertEquals( Duration.ofSeconds( 2 ).toNanos(), a.nanosSinceRenew() );
    }

    @Test
    void ticksOutsideTheirRoleDoNothing() {
        final RoleMachine b = machine( "b", new Recorder() );
        b.activeTick();
        assertEquals( 0, store.renewCalls );
        final RoleMachine a = activeAt0( "a" );
        final int reads = store.readCalls;
        a.standbyTick();
        assertEquals( reads, store.readCalls );
    }

    @Test
    void throwingProbeCountsAsAFailedProbe() {
        final RoleMachine a = new RoleMachine( config( "a" ), store, () -> {
            throw new IllegalStateException( "probe exploded" );
        }, clock, new Recorder(), "test" );
        a.standbyTick();
        clock.at( 10 );
        a.activeTick();
        assertEquals( 0, store.renewCalls );
    }

    // --- stage D: hung active, reboot preference, hold and promotions ---

    @Test
    void hungActivePastDeadlineFindsLeaseTakenAndExits() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        a.openForWrites();
        a.markActive();
        probeOk.set( false );
        store.heldBy( "b", 2 );
        clock.at( 25 );
        a.activeTick();
        assertEquals( HaRole.EXITING, a.role() );
        assertEquals( 1, rec.lost );
        assertEquals( 1, actions( "ha.lease_lost" ).size() );
    }

    @Test
    void hungActiveWithHigherEpochSameHolderExits() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        a.openForWrites();
        a.markActive();
        probeOk.set( false );
        store.heldBy( "a", 2 );
        clock.at( 25 );
        a.activeTick();
        assertEquals( HaRole.EXITING, a.role() );
        assertEquals( 1, rec.lost );
    }

    @Test
    void hungActiveStillHoldingDoesNothing() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        a.openForWrites();
        a.markActive();
        probeOk.set( false );
        clock.at( 25 );
        final int reads = store.readCalls;
        a.activeTick();
        assertEquals( reads + 1, store.readCalls, "past the deadline the row is read" );
        assertEquals( HaRole.ACTIVE, a.role() );
        assertEquals( 0, rec.lost );
    }

    @Test
    void hungActiveReadFailureDoesNothing() {
        final Recorder rec = new Recorder();
        final RoleMachine a = machine( "a", rec );
        a.standbyTick();
        a.openForWrites();
        a.markActive();
        probeOk.set( false );
        store.heldBy( "b", 2 );
        store.failing = true;
        clock.at( 25 );
        a.activeTick();
        assertEquals( HaRole.ACTIVE, a.role() );
        assertEquals( 0, rec.lost );
    }

    @Test
    void failedProbeBeforeDeadlineDoesNotReadTheRow() {
        final RoleMachine a = activeAt0( "a" );
        probeOk.set( false );
        store.heldBy( "b", 2 );
        clock.at( 10 );
        final int reads = store.readCalls;
        a.activeTick();
        assertEquals( reads, store.readCalls );
        assertEquals( HaRole.ACTIVE, a.role() );
    }

    @Test
    void youngStandbyWithDifferentVersionWaitsOneMoreLease() {
        store.heldBy( "other", 1 );
        store.holderVersion = "2.8.17";
        clock.at( 31 );                       // expired at 30
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        for ( long t = 31; t <= 90; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( 0, store.acquireCalls, "one lease period is not enough for a young machine on another version" );
        clock.at( 91 );
        b.standbyTick();
        assertEquals( 1, store.acquireCalls );
        assertEquals( List.of( "2:UNPLANNED" ), rec.acquired );
    }

    @Test
    void youngStandbySameVersionTakesAtOnce() {
        store.heldBy( "other", 1 );
        store.holderVersion = "2.8.18";
        clock.at( 31 );
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        for ( long t = 31; t <= 61; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( List.of( "2:UNPLANNED" ), rec.acquired );
    }

    @Test
    void oldStandbyDifferentVersionTakesAtOnce() {
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        clock.at( 301 );                      // past YOUNG
        store.heldBy( "other", 1 );
        store.holderVersion = "2.8.17";
        clock.at( 332 );
        for ( long t = 332; t <= 362; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( 1, store.acquireCalls );
        assertEquals( HaRole.PROMOTING, b.role() );
        assertEquals( List.of( "2:UNPLANNED" ), rec.acquired );
    }

    @Test
    void missingHolderVersionTakesAtOnce() {
        store.heldBy( "other", 1 );
        store.holderVersion = null;
        clock.at( 31 );
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        for ( long t = 31; t <= 61; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( List.of( "2:UNPLANNED" ), rec.acquired );
    }

    @Test
    void releasedRowIsTakenAtOnceEvenWhenYoungAndDifferent() {
        store.heldBy( "other", 3 );
        store.holderVersion = "2.8.17";
        store.released = true;
        store.holder = null;
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        b.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired );
    }

    // --- a clean host reboot is not a failback (I-3) ---

    @Test
    void aStoppingStandbyNeverTakesAReleasedLease() {
        store.heldBy( "other", 3 );
        assertTrue( releaseNow( "other", 3 ) );
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        b.stopAcquiring();
        b.standbyTick();
        assertEquals( 0, store.acquireCalls, "a container that is stopping never acquires" );
        assertEquals( HaRole.STANDBY, b.role() );
        assertTrue( rec.acquired.isEmpty() );
        assertTrue( b.stopping() );
    }

    @Test
    void aStoppingStandbyNeverTakesAnExpiredLease() {
        store.heldBy( "other", 1 );
        final RoleMachine b = machine( "b", new Recorder() );
        for ( long t = 31; t <= 100; t += 5 ) {
            clock.at( t );
            if ( t == 61 ) {
                b.stopAcquiring();
            }
            b.standbyTick();
        }
        assertEquals( 0, store.acquireCalls );
        assertEquals( HaRole.STANDBY, b.role() );
    }

    @Test
    void anAcquireThatCommitsAfterTheStopBeganIsHandedBack() {
        store.heldBy( "other", 3 );
        assertTrue( releaseNow( "other", 3 ) );
        final Recorder rec = new Recorder();
        final RoleMachine b = machine( "b", rec );
        store.duringAcquire = b::stopAcquiring;   // SIGTERM lands while the acquire is on the wire
        b.standbyTick();
        assertEquals( 1, store.acquireCalls );
        assertTrue( rec.acquired.isEmpty(), "a stopping container does not promote" );
        assertEquals( HaRole.STANDBY, b.role() );
        assertTrue( store.peek().released(), "the lease it took is released again at once" );
        assertEquals( null, store.peek().holder() );
        assertEquals( 0, b.promotions( TakeoverKind.PLANNED ) );
    }

    @Test
    void youngStandbyWithDifferentVersionWaitsOneLeaseForARowReleasedBeforeItStarted() {
        store.heldBy( "other", 3 );
        store.holderVersion = "2.8.17";
        assertTrue( releaseNow( "other", 3 ) );   // the old active's SIGTERM drain at t = 0 (a clean reboot)
        clock.at( 40 );                           // both slots boot again
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        for ( long t = 40; t < 70; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertEquals( 0, store.acquireCalls, "the version last active gets one lease period to take it first" );
        clock.at( 70 );
        b.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired );
    }

    @Test
    void youngStandbyWithTheLastActiveVersionTakesARowReleasedBeforeItStartedAtOnce() {
        store.heldBy( "other", 3 );
        store.holderVersion = "2.8.17";
        assertTrue( releaseNow( "other", 3 ) );
        clock.at( 40 );
        final Recorder rec = new Recorder();
        final RoleMachine a = versioned( "a", rec, "2.8.17" );
        a.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired );
    }

    @Test
    void theVersionLastActiveWinsTheRebootRaceEvenWhenItPollsSecond() {
        store.heldBy( "other", 3 );
        store.holderVersion = "2.8.17";
        assertTrue( releaseNow( "other", 3 ) );
        clock.at( 40 );
        final Recorder newer = new Recorder();
        final Recorder last = new Recorder();
        final RoleMachine b = versioned( "b", newer, "2.8.18" );
        final RoleMachine a = versioned( "a", last, "2.8.17" );
        b.standbyTick();                          // polls first, but waits
        a.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), last.acquired );
        for ( long t = 45; t <= 100; t += 5 ) {
            clock.at( t );
            b.standbyTick();
        }
        assertTrue( newer.acquired.isEmpty(), "no failback to the version that lost the last handover" );
    }

    @Test
    void plannedHandoverReleasedAfterTheFirstReadIsTakenAtOnceWhenYoungAndDifferent() {
        store.heldBy( "other", 3 );
        store.holderVersion = "2.8.17";
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );   // the new release, booted as the standby
        b.standbyTick();                                         // first read: the lease is held
        clock.at( 5 );
        assertTrue( releaseNow( "other", 3 ) );                  // the old active's drain hands it over
        b.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired, "a planned handover is never slowed down" );
    }

    @Test
    void oldStandbyTakesARowReleasedBeforeItStartedAtOnce() {
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        clock.at( 301 );                                         // past YOUNG
        store.heldBy( "other", 3 );
        store.holderVersion = "2.8.17";
        assertTrue( releaseNow( "other", 3 ) );
        clock.at( 302 );
        b.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired );
    }

    @Test
    void releasedRowWithoutAHolderVersionIsTakenAtOnceWhenYoung() {
        store.heldBy( "other", 3 );
        store.holderVersion = null;
        assertTrue( releaseNow( "other", 3 ) );
        clock.at( 40 );
        final Recorder rec = new Recorder();
        final RoleMachine b = versioned( "b", rec, "2.8.18" );
        b.standbyTick();
        assertEquals( List.of( "4:PLANNED" ), rec.acquired );
    }

    @Test
    void lastSeenHoldFollowsStandbyReads() {
        final RoleMachine b = machine( "b", new Recorder() );
        assertFalse( b.lastSeenHold() );
        store.heldBy( "other", 1 );
        store.hold = true;
        b.standbyTick();
        assertTrue( b.lastSeenHold() );
        store.hold = false;
        clock.at( 5 );
        b.standbyTick();
        assertFalse( b.lastSeenHold() );
    }

    @Test
    void promotionsCountByKind() {
        final RoleMachine b = machine( "b", new Recorder() );
        assertEquals( 0, b.promotions( TakeoverKind.PLANNED ) );
        assertEquals( 0, b.promotions( TakeoverKind.UNPLANNED ) );
        b.standbyTick();                      // never-held row: planned
        assertEquals( 1, b.promotions( TakeoverKind.PLANNED ) );
        assertEquals( 0, b.promotions( TakeoverKind.UNPLANNED ) );

        store.heldBy( "other", 5 );
        clock.at( 100 );
        final RoleMachine c = machine( "c", new Recorder() );
        for ( long t = 100; t <= 130; t += 5 ) {
            clock.at( t );
            c.standbyTick();
        }
        assertEquals( 1, c.promotions( TakeoverKind.UNPLANNED ) );
        assertEquals( 0, c.promotions( TakeoverKind.PLANNED ) );
    }

    // --- helpers ---

    /** A machine that acquired the never-held lease at t = 0 and finished promotion. */
    private RoleMachine activeAt0( final String holder ) {
        final RoleMachine m = machine( holder, new Recorder() );
        m.standbyTick();
        m.openForWrites();
        m.markActive();
        return m;
    }

    private RoleMachine machine( final String holder, final RoleListener listener ) {
        return new RoleMachine( config( holder ), store, probeOk::get, clock, listener, "test" );
    }

    private RoleMachine versioned( final String holder, final RoleListener listener, final String version ) {
        return new RoleMachine( config( holder ), store, probeOk::get, clock, listener, version );
    }

    private boolean releaseNow( final String holder, final long epoch ) {
        try {
            return store.release( holder, epoch );
        } catch ( final java.sql.SQLException e ) {
            throw new IllegalStateException( e );
        }
    }

    private static HaConfig config( final String holder ) {
        return new HaConfig( HaMode.LEASE, holder, Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ), Duration.ofSeconds( 10 ),
                Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ) );
    }

    private List< LogEvent > actions( final String action ) {
        return events.events().stream().filter( e -> action.equals( field( e, "event.action" ) ) ).toList();
    }

    private static List< String > messages( final LogCapture log, final Level level ) {
        return log.at( level ).stream().map( e -> e.getMessage().getFormattedMessage() ).toList();
    }

    private static String field( final LogEvent e, final String key ) {
        return e.getContextData().getValue( key );
    }

    private static final class Recorder implements RoleListener {
        final List< String > acquired = new ArrayList<>();
        int lost;

        @Override
        public void acquired( final long epoch, final TakeoverKind kind ) {
            acquired.add( epoch + ":" + kind );
        }

        @Override
        public void leaseLost() {
            lost++;
        }
    }
}
