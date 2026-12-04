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
package com.wikantik.auth.authorize;

import com.wikantik.TestEngine;
import com.wikantik.TestJNDIContext;
import com.wikantik.audit.AuditEventListener;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.SecurityEventTrap;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.event.WikiSecurityEvent;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A standby container's group cache follows the groups the active container writes: {@link DefaultGroupManager#reload}
 * re-reads the group database and announces only what really changed.
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class DefaultGroupManagerReloadTest {

    private static final String ADDED = "ReloadAdded";

    private DataSource ds;
    private TestEngine engine;
    private DefaultGroupManager groups;
    private JDBCGroupDatabase other;

    @BeforeAll
    void start() throws Exception {
        ds = PostgresTestDb.createDataSource();
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            org.apache.logging.log4j.LogManager.getLogger( DefaultGroupManagerReloadTest.class )
                    .debug( "java:comp/env already bound: {}", e.getMessage() );
        }
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        try {
            ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        }
        removeTestGroups();

        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.groupdatabase", JDBCGroupDatabase.class.getName() );
        engine = new TestEngine( props );
        groups = ( DefaultGroupManager ) engine.getManager( GroupManager.class );
        // The other container's view of the same group tables.
        other = new JDBCGroupDatabase();
        other.initialize( engine, new Properties() );
    }

    @AfterAll
    void stop() throws Exception {
        removeTestGroups();
        engine.stop();
        TestJNDIContext.reset();
    }

    @Test
    void reloadPicksUpAGroupAddedBehindItsBack() throws Exception {
        final SecurityEventTrap trap = new SecurityEventTrap();
        groups.addWikiEventListener( trap );
        // The audit listener as AuditWiringHelper attaches it: a reload must queue nothing for it.
        final AuditService audit = mock( AuditService.class );
        final AuditEventListener auditListener = new AuditEventListener( audit );
        groups.addWikiEventListener( auditListener );
        try {
            final Group added = new Group( ADDED, engine.getApplicationName() );
            added.add( new WikiPrincipal( "alice", WikiPrincipal.LOGIN_NAME ) );
            other.save( added, new WikiPrincipal( "admin" ) );
            assertThrows( NoSuchPrincipalException.class, () -> groups.getGroup( ADDED ),
                    "the cache does not see a group written behind its back" );

            trap.clearEvents();
            groups.reload();
            assertTrue( groups.getGroup( ADDED ).isMember( new WikiPrincipal( "alice", WikiPrincipal.LOGIN_NAME ) ) );
            assertEquals( List.of( "GROUP_ADD " + ADDED ), describe( trap ), "only the new group is announced" );

            trap.clearEvents();
            groups.reload();
            assertEquals( List.of(), describe( trap ), "a reload with nothing changed announces nothing" );

            final Group changed = new Group( ADDED, engine.getApplicationName() );
            changed.add( new WikiPrincipal( "bob", WikiPrincipal.LOGIN_NAME ) );
            other.save( changed, new WikiPrincipal( "admin" ) );
            trap.clearEvents();
            groups.reload();
            assertTrue( groups.getGroup( ADDED ).isMember( new WikiPrincipal( "bob", WikiPrincipal.LOGIN_NAME ) ) );
            assertFalse( groups.getGroup( ADDED ).isMember( new WikiPrincipal( "alice", WikiPrincipal.LOGIN_NAME ) ) );
            assertEquals( List.of( "GROUP_REMOVE " + ADDED, "GROUP_ADD " + ADDED ), describe( trap ),
                    "a changed group is announced as removed then added, as setGroup does" );

            other.delete( changed );
            trap.clearEvents();
            groups.reload();
            assertThrows( NoSuchPrincipalException.class, () -> groups.getGroup( ADDED ),
                    "a group deleted behind its back disappears" );
            assertEquals( List.of( "GROUP_REMOVE " + ADDED ), describe( trap ) );
            verify( audit, never() ).record( any() );
        } finally {
            groups.removeWikiEventListener( trap );
            groups.removeWikiEventListener( auditListener );
        }
    }

    private static List< String > describe( final SecurityEventTrap trap ) {
        return Arrays.stream( trap.events() )
                .filter( e -> e.getType() == WikiSecurityEvent.GROUP_ADD || e.getType() == WikiSecurityEvent.GROUP_REMOVE )
                .map( e -> ( e.getType() == WikiSecurityEvent.GROUP_ADD ? "GROUP_ADD " : "GROUP_REMOVE " )
                        + ( ( Group ) e.getTarget() ).getName() )
                .toList();
    }

    private void removeTestGroups() throws java.sql.SQLException {
        Jdbc.unguarded( ds ).update( "DELETE FROM group_members WHERE name = ?", ps -> ps.setString( 1, ADDED ) );
        Jdbc.unguarded( ds ).update( "DELETE FROM groups WHERE name = ?", ps -> ps.setString( 1, ADDED ) );
    }
}
