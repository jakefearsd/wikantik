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
package com.wikantik.auth;

import com.wikantik.TestEngine;
import com.wikantik.WikiSession;
import com.wikantik.WikiSessionTest;
import com.wikantik.auth.permissions.AdminPermission;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.permissions.GroupPermission;
import com.wikantik.auth.permissions.PagePermission;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.security.Permission;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An administrator whose session may not administer, against the grants of the database: whatever gave the right, it is gone. */
@RequiresPostgres
class WithheldAdministrationTest {

    /** Stands still until it is told to go on. */
    private static final class Hand extends Clock {
        private Instant now = Instant.parse( "2027-01-01T08:00:00Z" );

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone( final ZoneId zone ) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final Hand clock = new Hand();
    private TestEngine engine;
    private DefaultAuthorizationManager auth;
    private WikiSession session;

    @BeforeEach
    void setUp() throws Exception {
        PostgresTestDb.truncate( "policy_grants" );
        engine = TestEngine.build();
        auth = ( DefaultAuthorizationManager )engine.getManager( AuthorizationManager.class );
        session = ( WikiSession )WikiSessionTest.authenticatedSession( engine, Users.ADMIN, Users.ADMIN_PASS );
    }

    @AfterEach
    void tearDown() throws Exception {
        PostgresTestDb.truncate( "policy_grants" );
        engine.stop();
    }

    private void grant( final String principalType, final String principal, final String type, final String target, final String actions )
            throws Exception {
        final DataSource ds = PostgresTestDb.createDataSource();
        try( Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement( "INSERT INTO policy_grants "
                + "(principal_type, principal_name, permission_type, target, actions) VALUES (?, ?, ?, ?, ?)" ) ) {
            ps.setString( 1, principalType );
            ps.setString( 2, principal );
            ps.setString( 3, type );
            ps.setString( 4, target );
            ps.setString( 5, actions );
            ps.executeUpdate();
        }
        auth.staticPolicy().setDatabasePolicy( new DatabasePolicy( ds, "policy_grants" ) );
    }

    private boolean may( final Permission permission ) {
        return auth.isPermitted( session, permission );
    }

    private static final Permission ALL = new AllPermission( "*" );
    private static final Permission EDIT = new PagePermission( "*:SomePage", "edit" );
    private static final Permission DELETE = new PagePermission( "*:SomePage", "delete" );

    @Test
    void itLastsUntilItsHourAndNoLonger() throws Exception {
        grant( "role", "Admin", "all", "*", "*" );
        session.limitAdministration( AdministrationLimit.until( clock.instant().plus( Duration.ofHours( 10 ) ), clock ) );
        assertTrue( may( ALL ) );
        clock.now = clock.now.plus( Duration.ofHours( 10 ) ).minusMillis( 1 );
        assertTrue( may( ALL ) );
        clock.now = clock.now.plusMillis( 1 );
        assertFalse( may( ALL ) );
        session.limitAdministration( AdministrationLimit.none() );
        assertTrue( may( ALL ) );
    }

    @Test
    void endingItTakesEffectAtOnce() throws Exception {
        grant( "role", "Admin", "all", "*", "*" );
        final AdministrationLimit limit = AdministrationLimit.until( clock.instant().plusSeconds( 60 ), clock );
        session.limitAdministration( limit );
        assertTrue( may( ALL ) );
        limit.end();
        assertFalse( may( ALL ) );
    }

    /** Full rights can hang on any role, group or person, not only on the group named Admin. */
    @Test
    void fullRightsUnderAnotherNameAreWithheldToo() throws Exception {
        grant( "role", "Authenticated", "page", "*", "edit" );
        grant( "role", "Authenticated", "all", "*", "*" );
        grant( "user", Users.ADMIN, "all", "*", "*" );
        assertTrue( may( DELETE ) );
        session.limitAdministration( AdministrationLimit.withheld() );
        assertFalse( may( ALL ) );
        assertFalse( may( DELETE ), "only full rights allowed this" );
        assertTrue( may( EDIT ), "what every signed-in person may do stays" );
    }

    @Test
    void oneAreaOfTheAdministrationIsAdministrationToo() throws Exception {
        grant( "user", Users.ADMIN, "admin", "insights", "access" );
        final Permission insights = new AdminPermission( "*:insights", "access" );
        assertTrue( may( insights ) );
        session.limitAdministration( AdministrationLimit.withheld() );
        assertFalse( may( insights ) );
    }

    /** "Members may edit their group" must not let a reader's session hand out administration. */
    @Test
    void theAdminGroupCannotBeChanged() throws Exception {
        grant( "role", "Authenticated", "group", "*:<groupmember>", "edit" );
        grant( "role", "Authenticated", "group", "*:Writers", "edit" );
        final Permission admins = new GroupPermission( "*:Admin", "edit" );
        assertTrue( may( admins ) );
        session.limitAdministration( AdministrationLimit.withheld() );
        assertFalse( may( admins ) );
        assertTrue( may( new GroupPermission( "*:Writers", "edit" ) ) );
    }

    @Test
    void theBootstrapAdministratorIsNoException() throws Exception {
        auth.configureBootstrap( Users.ADMIN, 60L );
        assertTrue( may( ALL ) );
        session.limitAdministration( AdministrationLimit.withheld() );
        assertFalse( may( ALL ) );
        assertTrue( auth.isWithheldAdministrator( session ) );
    }

    @Test
    void itIsKnownWhoWouldAdministerOtherwise() throws Exception {
        grant( "role", "Admin", "all", "*", "*" );
        assertFalse( auth.isWithheldAdministrator( session ), "nothing is withheld" );
        session.limitAdministration( AdministrationLimit.withheld() );
        assertTrue( auth.isWithheldAdministrator( session ) );

        PostgresTestDb.truncate( "policy_grants" );
        grant( "role", "Authenticated", "page", "*", "edit" );
        assertFalse( auth.isWithheldAdministrator( session ), "this one never was an administrator" );
    }

    /** One area, "policy" or "users" say, leads to everything: who holds it is an administrator as well. */
    @Test
    void whoHoldsOneAreaCountsAsAnAdministrator() throws Exception {
        grant( "user", Users.ADMIN, "admin", "policy", "access" );
        assertTrue( auth.isAdministrator( Users.ADMIN ) );
        assertFalse( auth.isAdministrator( Users.BOB ) );
        session.limitAdministration( AdministrationLimit.withheld() );
        assertTrue( auth.isWithheldAdministrator( session ) );
    }

    /** Asked for an account nobody is signed in to, as "forgot password" does. */
    @Test
    void anAdministratorIsKnownByTheLoginNameAlone() throws Exception {
        grant( "role", "Authenticated", "page", "*", "edit" );
        assertFalse( auth.isAdministrator( Users.ADMIN ), "the group gives nothing without a grant" );
        grant( "role", "Admin", "all", "*", "*" );
        assertTrue( auth.isAdministrator( Users.ADMIN ), "a member of the group Admin" );
        assertFalse( auth.isAdministrator( Users.BOB ) );
        assertFalse( auth.isAdministrator( "nobody.at.all" ) );
        assertFalse( auth.isAdministrator( null ) );
        auth.configureBootstrap( Users.BOB, 60L );
        assertTrue( auth.isAdministrator( Users.BOB ) );
    }

    /** Only administrators may read a page that names them in its access rule. */
    @Test
    void aPageForAdministratorsIsClosed() throws Exception {
        grant( "role", "Admin", "all", "*", "*" );
        grant( "role", "All", "page", "*", "view" );
        engine.saveText( "ForAdministrators", "[{ALLOW view Admin}]\nKeys.\n" );
        try {
            final Permission view = com.wikantik.auth.permissions.PermissionFactory.getPagePermission(
                    engine.getManager( com.wikantik.api.managers.PageManager.class ).getPage( "ForAdministrators" ), "view" );
            assertTrue( may( view ) );
            session.limitAdministration( AdministrationLimit.withheld() );
            assertFalse( may( view ) );
        } finally {
            session.limitAdministration( AdministrationLimit.none() );
            engine.deleteQuietly( "ForAdministrators" );
        }
    }
}
