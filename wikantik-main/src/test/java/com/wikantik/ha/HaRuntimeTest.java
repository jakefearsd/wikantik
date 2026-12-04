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

    private AutoCloseable installed;

    @AfterEach
    void restore() throws Exception {
        HaExit.setForTests( null );
        if ( installed != null ) installed.close();
    }

    private static boolean haThreadExists() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch( t -> t.getName().equals( "wikantik-ha" ) && t.isAlive() );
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
        final WriteGuard before = WriteGuards.current();
        final HaRuntime r = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        HaRuntime.install( r );
        r.startWatching( null );
        r.stopWatching();
        assertFalse( haThreadExists() );
        assertSame( r.machine(), WriteGuards.current() );
        assertSame( r, HaRuntime.current() );
        r.restore();
        assertSame( before, WriteGuards.current() );
        assertNotSame( r, HaRuntime.current() );
    }

    @Test
    @RequiresPostgres
    void closingOutOfOrderAffectsOnlyTheClosedRuntime() throws Exception {
        final WriteGuard before = WriteGuards.current();
        final HaRuntime outerBefore = HaRuntime.current();
        final HaRuntime r1 = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        final HaRuntime r2 = HaRuntime.create( lease(), PostgresTestDb::createDataSource );
        HaRuntime.install( r1 );
        HaRuntime.install( r2 );
        r1.close();
        assertSame( r2, HaRuntime.current() );
        assertSame( r2.machine(), WriteGuards.current() );
        r2.close();
        assertSame( outerBefore, HaRuntime.current() );
        assertSame( before, WriteGuards.current() );
    }

    private static boolean catchUpThreadExists() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch( t -> t.getName().equals( "wikantik-ha-catchup" ) && t.isAlive() );
    }

    private static HaConfig fastRefresh() {
        return new HaConfig( HaMode.LEASE, "t", java.time.Duration.ofSeconds( 30 ), java.time.Duration.ofSeconds( 10 ),
                java.time.Duration.ofSeconds( 20 ), java.time.Duration.ofSeconds( 30 ), java.time.Duration.ofMillis( 20 ),
                java.time.Duration.ofSeconds( 10 ), java.time.Duration.ofMinutes( 30 ),
                java.net.URI.create( "http://127.0.0.1:1/x" ) );
    }

    /** A machine stuck in {@code role}; its ticks do nothing. */
    private static RoleMachine machineIn( final HaRole role ) {
        final RoleMachine m = org.mockito.Mockito.mock( RoleMachine.class );
        org.mockito.Mockito.when( m.role() ).thenReturn( role );
        return m;
    }

    @Test
    void aStandbyCatchesUpEveryRefreshOnItsOwnThread() throws Exception {
        final StandbyCatchUp catchUp = org.mockito.Mockito.mock( StandbyCatchUp.class );
        final List< String > threads = java.util.Collections.synchronizedList( new ArrayList<>() );
        org.mockito.Mockito.when( catchUp.runOnce() ).thenAnswer( inv -> {
            threads.add( Thread.currentThread().getName() );
            if ( threads.size() == 1 ) throw new AssertionError( "the first run fails" );
            return new StandbyCatchUp.Result( 0, 0, 0, false );
        } );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.STANDBY ) );
        r.setCatchUp( catchUp );
        assertSame( catchUp, r.catchUp().orElseThrow() );
        try {
            r.startWatching( null );
            final long end = System.nanoTime() + java.time.Duration.ofSeconds( 5 ).toNanos();
            while ( threads.size() < 3 && System.nanoTime() < end ) Thread.sleep( 10 );
            assertTrue( threads.size() >= 3, "runs, including after a failing one: " + threads.size() );
            assertTrue( threads.stream().allMatch( "wikantik-ha-catchup"::equals ), threads.toString() );
        } finally {
            r.stopWatching();
        }
        assertFalse( catchUpThreadExists(), "stopWatching stops the catch-up thread" );
        final int runs = threads.size();
        Thread.sleep( 100 );
        assertEquals( runs, threads.size(), "no run after stopWatching" );
    }

    @Test
    void onlyAStandbyCatchesUp() throws Exception {
        final StandbyCatchUp catchUp = org.mockito.Mockito.mock( StandbyCatchUp.class );
        final HaRuntime r = HaRuntime.forMachine( fastRefresh(), machineIn( HaRole.ACTIVE ) );
        r.setCatchUp( catchUp );
        try {
            r.startWatching( null );
            Thread.sleep( 200 );
            assertTrue( catchUpThreadExists() );
        } finally {
            r.stopWatching();
        }
        org.mockito.Mockito.verify( catchUp, org.mockito.Mockito.never() ).runOnce();
    }

    @Test
    void singleModeStartsNoCatchUpThread() throws Exception {
        final HaRuntime r = HaRuntime.create( new Properties(), () -> { throw new NamingException( "unused" ); } );
        r.setCatchUp( org.mockito.Mockito.mock( StandbyCatchUp.class ) );
        r.startWatching( null );
        assertFalse( catchUpThreadExists() );
        r.stopWatching();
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
                java.net.URI.create( "http://127.0.0.1:1/x" ) );
        final RoleMachine m = new RoleMachine( cfg, store, () -> true, MonotonicClock.SYSTEM, null, "t" );
        final HaRuntime r = HaRuntime.forMachine( cfg, m );
        try {
            r.startWatching( null );
            final long end = System.nanoTime() + java.time.Duration.ofSeconds( 5 ).toNanos();
            while ( reads.get() < 3 && System.nanoTime() < end ) Thread.sleep( 20 );
            assertTrue( reads.get() >= 3, "ticks after the Error: " + reads.get() );
        } finally {
            r.close();
        }
    }
}
