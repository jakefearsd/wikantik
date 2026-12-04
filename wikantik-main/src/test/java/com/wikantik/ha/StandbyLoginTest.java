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

import com.wikantik.TestEngine;
import com.wikantik.TestJNDIContext;
import com.wikantik.api.core.Session;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.guard.WriteGuards;
import com.wikantik.jdbc.guard.WriteRefusedException;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.testing.LogCapture;
import com.wikantik.util.CryptoUtil;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review Focus 1: an operator signs in on the standby (to reach {@code /admin/ha}). The sign-in succeeds; the
 * last-login stamp, a shared write, is skipped rather than refused (boot-write audit row L2).
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class StandbyLoginTest {

    private static final String LOGIN = "testbot";
    private static final String PASSWORD = "standby-login-password-1";
    private static final Timestamp EARLIER = Timestamp.valueOf( "2020-01-01 00:00:00" );

    private DataSource ds;

    @BeforeAll
    void bindDatabase() throws Exception {
        ds = PostgresTestDb.createDataSource();
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            org.apache.logging.log4j.LogManager.getLogger( StandbyLoginTest.class )
                    .debug( "java:comp/env already bound: {}", e.getMessage() );
        }
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        try {
            ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        }
    }

    /** A lease-mode engine's shutdown leaves writing closed for good: put the single-mode default back. */
    @org.junit.jupiter.api.AfterEach
    void resetHa() {
        HaRuntime.resetForTests();
    }

    @AfterAll
    void unbindDatabase() throws SQLException {
        deleteUser();
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, "
                + "last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, "
                + "expires=now(), renewed=now() WHERE name='active'", ps -> { } );
        TestJNDIContext.reset();
    }

    private void deleteUser() throws SQLException {
        Jdbc.unguarded( ds ).update( "DELETE FROM users WHERE login_name = ?", ps -> ps.setString( 1, LOGIN ) );
    }

    @Test
    @Timeout( value = 3, unit = TimeUnit.MINUTES )
    void standbyLoginSucceedsWithoutLastLoginWrite() throws Exception {
        deleteUser();
        final String hash = CryptoUtil.getSaltedPassword( PASSWORD.getBytes( StandardCharsets.UTF_8 ), "{SHA-256}" );
        Jdbc.unguarded( ds ).update( "INSERT INTO users (uid, email, full_name, login_name, password, wiki_name, "
                + "created, modified, last_login) VALUES ('-4242424242', 'testbot@example.test', 'Standby Testbot', ?, ?, "
                + "'StandbyTestbot', now(), now(), ?)", ps -> {
                    ps.setString( 1, LOGIN );
                    ps.setString( 2, hash );
                    ps.setTimestamp( 3, EARLIER );
                } );
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder='the-other-container', epoch=41, released=false, "
                + "hold=false, expires=now() + interval '1 hour', renewed=now() WHERE name='active'", ps -> { } );

        final Path root = Path.of( "target", "standby-login-" + System.nanoTime() );
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.test.disable-clean-props", "true" );
        props.setProperty( com.wikantik.auth.AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        props.setProperty( "wikantik.userdatabase", "com.wikantik.auth.user.JDBCUserDatabase" );
        props.setProperty( "wikantik.fileSystemProvider.pageDir", root.resolve( "pages" ).toString() );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", root.resolve( "attachments" ).toString() );
        props.setProperty( "wikantik.workDir", root.resolve( "work" ).toString() );
        props.setProperty( HaConfig.KEY_MODE, "lease" );
        props.setProperty( HaConfig.KEY_HOLDER_ID, "standby-login-under-test" );
        props.setProperty( HaConfig.KEY_PROBE, "http://127.0.0.1:1/api/health" );

        try ( LogCapture log = new LogCapture( "com.wikantik", Level.DEBUG ) ) {
            final TestEngine engine = new TestEngine( props );
            try {
                assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must boot as a standby" );
                assertFalse( WriteGuards.current().isOpen(), "a standby's write guard must be closed" );
                final long refusalsBefore = WriteGuards.refusals();
                final int logged = log.events().size();

                // Signed in as the form and Basic-auth paths do (WikiSessionTest's helpers boot a second engine).
                final jakarta.servlet.http.HttpServletRequest request = com.wikantik.HttpMockFactory.createHttpRequest();
                final Session session = com.wikantik.WikiSession.getWikiSession( engine, request );
                final boolean signedIn = engine.getManager( com.wikantik.auth.AuthenticationManager.class )
                        .login( session, request, LOGIN, PASSWORD );

                assertTrue( signedIn && session.isAuthenticated(), "the sign-in on the standby must succeed" );
                assertEquals( EARLIER, lastLogin(), "the standby must not stamp users.last_login" );
                assertEquals( 0, WriteGuards.refusals() - refusalsBefore, "the sign-in attempted a shared write" );
                assertTrue( log.events().subList( logged, log.events().size() ).stream()
                        .noneMatch( StandbyLoginTest::isRefusal ), "a refusal was logged during the sign-in" );
            } finally {
                engine.stop();
            }
        }
    }

    private Timestamp lastLogin() throws SQLException {
        return Jdbc.unguarded( ds ).queryOne( "SELECT last_login FROM users WHERE login_name = ?",
                ps -> ps.setString( 1, LOGIN ), rs -> rs.getTimestamp( 1 ) ).orElseThrow();
    }

    private static boolean isRefusal( final LogEvent e ) {
        final String msg = e.getMessage().getFormattedMessage().toLowerCase( Locale.ROOT );
        if ( msg.contains( "write refused" ) || msg.contains( "read-only transaction" ) || msg.contains( "25006" ) ) {
            return true;
        }
        for ( Throwable t = e.getThrown(); t != null; t = t.getCause() ) {
            if ( t instanceof SQLException s && WriteRefusedException.SQL_STATE.equals( s.getSQLState() ) ) {
                return true;
            }
        }
        return false;
    }
}
