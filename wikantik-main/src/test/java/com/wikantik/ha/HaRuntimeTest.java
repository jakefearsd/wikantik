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
}
