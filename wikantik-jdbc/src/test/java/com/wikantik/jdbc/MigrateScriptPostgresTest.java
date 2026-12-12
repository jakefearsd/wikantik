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
package com.wikantik.jdbc;

import java.time.Duration;
import static org.awaitility.Awaitility.await;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.Container.ExecResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real {@code bin/db/migrate.sh} with the shared container's own bash and psql, against a
 * database created and dropped here ({@code migrate_script_test}); the shared schema is never touched.
 * Each test copies the script beside its own fixture {@code migrations/} directory.
 */
@RequiresPostgres
class MigrateScriptPostgresTest {

    private static final String DB = "migrate_script_test";
    /** The fixture's second migration. Only a test that needs a migration in flight makes it slow ({@link #slowV002}). */
    private static final String V002_FAST = "CREATE TABLE IF NOT EXISTS slow_once(id int); INSERT INTO slow_once VALUES (1);\n";
    private static final String V002_SLOW = "SELECT pg_sleep(3); " + V002_FAST;

    private static final Path BIN_DB = Path.of( "..", "bin", "db" ).toAbsolutePath().normalize();
    private static ExecutorService pool;

    private Path host;
    private String dir;

    @BeforeAll
    static void createDatabase() throws SQLException {
        pool = Executors.newCachedThreadPool();
        try ( Connection c = admin(); Statement st = c.createStatement() ) {
            st.execute( "DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)" );
            st.execute( "CREATE DATABASE " + DB );
        }
    }

    @AfterAll
    static void dropDatabase() throws SQLException {
        pool.shutdownNow();
        try ( Connection c = admin(); Statement st = c.createStatement() ) {
            st.execute( "DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)" );
        }
    }

    @BeforeEach
    void freshDatabaseAndFixture() throws Exception {
        try ( Connection c = admin(); Statement st = c.createStatement() ) {
            st.execute( "DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)" );
            st.execute( "CREATE DATABASE " + DB );
        }
        host = Files.createTempDirectory( "migrate-fixture" );
        Files.createDirectories( host.resolve( "migrations" ) );
        Files.copy( BIN_DB.resolve( "migrate.sh" ), host.resolve( "migrate.sh" ) );
        Files.copy( BIN_DB.resolve( "migrations/V001__schema_migrations.sql" ),
            host.resolve( "migrations/V001__schema_migrations.sql" ) );
        Files.writeString( host.resolve( "migrations/V002__slow.sql" ), V002_FAST );
        dir = "/tmp/" + UUID.randomUUID();
    }

    @AfterEach
    void cleanUp() throws Exception {
        PostgresTestDb.execInContainer( "rm", "-rf", dir );
    }

    private void publish() {
        PostgresTestDb.copyToContainer( host, dir );
    }

    /** Makes V002 sleep for 3 s, so a test can act while a migration is running. Call before {@link #publish}. */
    private void slowV002() throws Exception {
        Files.writeString( host.resolve( "migrations/V002__slow.sql" ), V002_SLOW );
    }

    /** A private connection to the shared database, used only to create and drop the test database. */
    private static Connection admin() throws SQLException {
        final PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl( PostgresTestDb.getJdbcUrl() );
        ds.setUser( PostgresTestDb.getUsername() );
        ds.setPassword( PostgresTestDb.getPassword() );
        return ds.getConnection();
    }

    private Connection connect() throws SQLException {
        final PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl( PostgresTestDb.getJdbcUrl().replaceFirst( "/[^/?]+(\\?|$)", "/" + DB + "$1" ) );
        ds.setUser( PostgresTestDb.getUsername() );
        ds.setPassword( PostgresTestDb.getPassword() );
        return ds.getConnection();
    }

    private ExecResult run( final String timeout, final String... args ) throws Exception {
        final List<String> cmd = new ArrayList<>( List.of( "timeout", "90", "env",
            "DB_NAME=" + DB, "DB_APP_USER=" + PostgresTestDb.getUsername(), "PGUSER=" + PostgresTestDb.getUsername(),
            "PGPASSWORD=" + PostgresTestDb.getPassword(), "PGHOST=localhost" ) );
        if ( timeout != null ) {
            cmd.add( "MIGRATE_LOCK_TIMEOUT=" + timeout );
        }
        cmd.addAll( List.of( "bash", dir + "/migrate.sh" ) );
        cmd.addAll( List.of( args ) );
        return PostgresTestDb.execInContainer( cmd.toArray( new String[ 0 ] ) );
    }

    /**
     * Reaps the orphans of a killed script inside the container. PID 1 there is the postmaster: an orphaned psql
     * adopted by it and exiting non-zero (2, after the test terminates its backend) is logged by PG18 as an
     * "untracked child process" crash, and the server reinitialises, so the next run cannot connect. Run under this,
     * the orphans are adopted by perl instead, which waits for every one before it exits. The image has perl but no
     * tini. {@code syscall(157, 36, 1, …)} is prctl(PR_SET_CHILD_SUBREAPER, 1) on x86_64: 157 is __NR_prctl
     * (asm/unistd_64.h), 36 is PR_SET_CHILD_SUBREAPER (linux/prctl.h).
     */
    private static final String SUBREAPER = "syscall(157, 36, 1, 0, 0, 0) == 0 or die \"prctl: $!\";"
        + " my $p = fork; defined $p or die \"fork: $!\"; if ( !$p ) { exec @ARGV or die \"exec: $!\" }"
        + " 1 while wait != -1;";

    /**
     * Like {@link #run} but writes the script's pid first so a test can kill it, and runs it under {@link #SUBREAPER},
     * so the call returns only once the script and every process it left behind have exited.
     */
    private ExecResult runKillable( final String timeout ) throws Exception {
        return PostgresTestDb.execInContainer( "env",
            "DB_NAME=" + DB, "DB_APP_USER=" + PostgresTestDb.getUsername(), "PGUSER=" + PostgresTestDb.getUsername(),
            "PGPASSWORD=" + PostgresTestDb.getPassword(), "PGHOST=localhost", "MIGRATE_LOCK_TIMEOUT=" + timeout,
            "perl", "-e", SUBREAPER,
            "bash", "-c", "echo $$ > " + dir + "/pid; exec bash " + dir + "/migrate.sh" );
    }

    private Future<ExecResult> runAsync( final String timeout ) {
        final Callable<ExecResult> job = () -> run( timeout );
        return pool.submit( job );
    }

    private String scalar( final String sql ) throws SQLException {
        try ( Connection c = connect(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery( sql ) ) {
            return rs.next() ? rs.getString( 1 ) : null;
        }
    }

    private void waitFor( final String sql ) throws Exception {
        await( "condition never held: " + sql ).atMost( Duration.ofSeconds( 20 ) ).pollDelay( java.time.Duration.ZERO ).pollInterval( Duration.ofMillis( 100 ) )
                .until( () -> "t".equals( scalar( "SELECT (" + sql + ")::text" ).substring( 0, 1 ) ) );
    }

    private static final String MIGRATION_SLEEPING = "EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname='" + DB
        + "' AND pid <> pg_backend_pid() AND query LIKE '%pg_sleep%')";
    private static final String LOCK_SESSION = "application_name = 'wikantik-migrate-lock' AND datname = '" + DB + "'";

    private void terminateLockSession() throws SQLException {
        scalar( "SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE " + LOCK_SESSION );
    }

    @Test
    void twoRunnersApplyEachMigrationOnce() throws Exception {
        slowV002();
        publish();
        final Future<ExecResult> a = runAsync( "60" );
        final Future<ExecResult> b = runAsync( "60" );
        final ExecResult ra = a.get( 90, TimeUnit.SECONDS );
        final ExecResult rb = b.get( 90, TimeUnit.SECONDS );
        assertEquals( 0, ra.getExitCode(), ra.getStderr() + ra.getStdout() );
        assertEquals( 0, rb.getExitCode(), rb.getStderr() + rb.getStdout() );
        assertEquals( "1", scalar( "SELECT count(*) FROM slow_once" ) );
    }

    @Test
    void aSecondRunnerGivesUpAfterTheTimeout() throws Exception {
        publish();
        try ( Connection c = connect(); Statement st = c.createStatement() ) {
            st.execute( "SELECT pg_advisory_lock(hashtext('wikantik.migrate'))" );
            final long t0 = System.nanoTime();
            final ExecResult r = run( "2" );
            final long seconds = TimeUnit.NANOSECONDS.toSeconds( System.nanoTime() - t0 );
            assertNotEquals( 0, r.getExitCode() );
            assertTrue( seconds < 15, "took " + seconds + " s" );
            assertTrue( r.getStderr().contains( "could not get the migration lock within 2 s" ), r.getStderr() );
        }
    }

    @Test
    void aKilledRunnerReleasesTheLock() throws Exception {
        slowV002();
        publish();
        final Future<ExecResult> victim = pool.submit( () -> runKillable( "60" ) );
        waitFor( MIGRATION_SLEEPING );
        PostgresTestDb.execInContainer( "sh", "-c", "kill -KILL $(cat " + dir + "/pid)" );
        // the migration the dead script started is a separate process; end it as the machine would on a kill. Before
        // the wait: the subreaper returns only once that orphaned psql has exited.
        scalar( "SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE datname='" + DB
            + "' AND pid <> pg_backend_pid() AND query LIKE '%pg_sleep%'" );
        victim.get( 30, TimeUnit.SECONDS );
        final ExecResult next = run( "30" );
        assertEquals( 0, next.getExitCode(), next.getStderr() + next.getStdout() );
    }

    @Test
    void losingTheLockSessionWhileWaitingFails() throws Exception {
        publish();
        try ( Connection c = connect(); Statement st = c.createStatement() ) {
            st.execute( "SELECT pg_advisory_lock(hashtext('wikantik.migrate'))" );
            final Future<ExecResult> waiter = runAsync( "60" );
            waitFor( "EXISTS (SELECT 1 FROM pg_stat_activity WHERE " + LOCK_SESSION + " AND wait_event_type = 'Lock')" );
            final long t0 = System.nanoTime();
            terminateLockSession();
            final ExecResult r = waiter.get( 15, TimeUnit.SECONDS );
            assertNotEquals( 0, r.getExitCode() );
            assertTrue( TimeUnit.NANOSECONDS.toSeconds( System.nanoTime() - t0 ) < 15 );
        }
    }

    @Test
    void losingTheLockSessionBetweenMigrationsStops() throws Exception {
        Files.writeString( host.resolve( "migrations/V003__after.sql" ), "CREATE TABLE after_table(id int);\n" );
        slowV002();
        publish();
        final Future<ExecResult> runner = runAsync( "60" );
        waitFor( MIGRATION_SLEEPING );
        terminateLockSession();
        final ExecResult r = runner.get( 30, TimeUnit.SECONDS );
        assertNotEquals( 0, r.getExitCode(), r.getStdout() );
        assertEquals( "f", scalar( "SELECT to_regclass('public.after_table') IS NOT NULL" ) );
    }

    @Test
    void aFailedMigrationLeavesNoRowAndNoChange() throws Exception {
        Files.writeString( host.resolve( "migrations/V003__bad.sql" ),
            "CREATE TABLE bad_table(id int);\nSELECT 1/0;\n" );
        publish();
        final ExecResult r = run( "60" );
        assertNotEquals( 0, r.getExitCode() );
        assertEquals( "f", scalar( "SELECT to_regclass('public.bad_table') IS NOT NULL" ) );
        assertEquals( "0", scalar( "SELECT count(*) FROM schema_migrations WHERE version = 'V003__bad'" ) );
    }

    @Test
    void theVersionRowCommitsWithTheMigration() throws Exception {
        publish();
        assertEquals( 0, run( "60" ).getExitCode() );
        try ( Connection c = connect(); Statement st = c.createStatement() ) {
            st.execute( "CREATE FUNCTION refuse_row() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "RAISE EXCEPTION 'no rows'; END $$" );
            st.execute( "CREATE TRIGGER refuse BEFORE INSERT ON schema_migrations "
                + "FOR EACH ROW EXECUTE FUNCTION refuse_row()" );
        }
        Files.writeString( host.resolve( "migrations/V003__row.sql" ), "CREATE TABLE row_table(id int);\n" );
        PostgresTestDb.copyToContainer( host.resolve( "migrations/V003__row.sql" ), dir + "/migrations/V003__row.sql" );
        final ExecResult r = run( "60" );
        assertNotEquals( 0, r.getExitCode() );
        assertEquals( "f", scalar( "SELECT to_regclass('public.row_table') IS NOT NULL" ) );
    }

    @Test
    void checkAndPendingChangeNothing() throws Exception {
        publish();
        assertEquals( 3, run( null, "--check" ).getExitCode() );
        final ExecResult pending = run( null, "--pending" );
        assertEquals( 0, pending.getExitCode(), pending.getStderr() );
        assertEquals( "V001__schema_migrations\nV002__slow", pending.getStdout().strip() );
        assertEquals( "f", scalar( "SELECT to_regclass('public.schema_migrations') IS NOT NULL" ) );

        assertEquals( 0, run( "60" ).getExitCode() );
        assertEquals( 0, run( null, "--check" ).getExitCode() );
        assertEquals( "", run( null, "--pending" ).getStdout().strip() );

        try ( Connection c = connect(); Statement st = c.createStatement() ) {
            st.execute( "INSERT INTO schema_migrations (version) VALUES ('V999__future')" );
        }
        assertEquals( 0, run( null, "--check" ).getExitCode() );
    }

    /** Runs the script as a role that may connect and create, but (until granted) not read schema_migrations. */
    private ExecResult runAs( final String role, final String... args ) throws Exception {
        final List<String> cmd = new ArrayList<>( List.of( "timeout", "90", "env",
            "DB_NAME=" + DB, "DB_APP_USER=" + PostgresTestDb.getUsername(), "PGUSER=" + role,
            "PGPASSWORD=" + role, "PGHOST=localhost", "MIGRATE_LOCK_TIMEOUT=30", "bash", dir + "/migrate.sh" ) );
        cmd.addAll( List.of( args ) );
        return PostgresTestDb.execInContainer( cmd.toArray( new String[ 0 ] ) );
    }

    @Test
    void anUnreadableTrackerIsAFailureNotNothingApplied() throws Exception {
        publish();
        assertEquals( 0, run( "60" ).getExitCode() );
        final String role = "mig_noread_" + UUID.randomUUID().toString().substring( 0, 8 );
        try ( Connection c = connect(); Statement st = c.createStatement() ) {
            st.execute( "CREATE ROLE " + role + " LOGIN PASSWORD '" + role + "'" );
            st.execute( "GRANT CREATE ON SCHEMA public TO " + role );
        }
        try {
            for ( final String mode : new String[] { "--pending", "--check" } ) {
                final ExecResult r = runAs( role, mode );
                assertEquals( 1, r.getExitCode(), mode + ": " + r.getStdout() + r.getStderr() );
                assertEquals( "", r.getStdout().strip(), mode );
                assertTrue( r.getStderr().contains( "schema_migrations" ), r.getStderr() );
            }
            final ExecResult apply = runAs( role );
            assertEquals( 1, apply.getExitCode(), apply.getStdout() + apply.getStderr() );
            assertFalse( apply.getStdout().contains( "V00" ), "started again: " + apply.getStdout() );
            assertEquals( "1", scalar( "SELECT count(*) FROM slow_once" ) );
        } finally {
            try ( Connection c = connect(); Statement st = c.createStatement() ) {
                st.execute( "DROP OWNED BY " + role );
                st.execute( "DROP ROLE " + role );
            }
        }
    }

    /** A psql in front of the real one that fails, or answers nonsense, for the "is there a tracker" question. */
    private ExecResult runWithTrackerRead( final String stub, final String... args ) throws Exception {
        final String script = "mkdir -p " + dir + "/fake && real=$(command -v psql) && printf '#!/bin/bash\\n"
            + "case \"$*\" in *to_regclass*) " + stub + " ;; esac\\nexec %s \"$@\"\\n' \"$real\" > " + dir + "/fake/psql"
            + " && chmod 755 " + dir + "/fake/psql && PATH=" + dir + "/fake:$PATH exec bash " + dir + "/migrate.sh \"$@\"";
        final List<String> cmd = new ArrayList<>( List.of( "timeout", "90", "env",
            "DB_NAME=" + DB, "DB_APP_USER=" + PostgresTestDb.getUsername(), "PGUSER=" + PostgresTestDb.getUsername(),
            "PGPASSWORD=" + PostgresTestDb.getPassword(), "PGHOST=localhost", "MIGRATE_LOCK_TIMEOUT=30",
            "bash", "-c", script, "migrate" ) );
        cmd.addAll( List.of( args ) );
        return PostgresTestDb.execInContainer( cmd.toArray( new String[ 0 ] ) );
    }

    @Test
    void aFailedTrackerReadAppliesNothing() throws Exception {
        publish();
        assertEquals( 0, run( "60" ).getExitCode() );
        for ( final String stub : new String[] { "exit 2", "exit 0" } ) {
            final ExecResult apply = runWithTrackerRead( stub );
            assertEquals( 1, apply.getExitCode(), stub + ": " + apply.getStdout() + apply.getStderr() );
            assertFalse( apply.getStdout().contains( "V00" ), "started again: " + apply.getStdout() );
            assertEquals( "1", scalar( "SELECT count(*) FROM slow_once" ) );
            for ( final String mode : new String[] { "--pending", "--check" } ) {
                final ExecResult r = runWithTrackerRead( stub, mode );
                assertEquals( 1, r.getExitCode(), stub + " " + mode + ": " + r.getStdout() + r.getStderr() );
                assertEquals( "", r.getStdout().strip() );
            }
        }
    }

    @Test
    void releasingTheLockKeepsStderr() throws Exception {
        publish();
        final ExecResult r = PostgresTestDb.execInContainer( "bash", "-c",
            "eval \"$(sed -n '/^release_lock()/,/^}/p' " + dir + "/migrate.sh)\"; sleep 30 & lock_pid=$!; "
                + "exec {lock_in}>/dev/null; release_lock; echo still-here >&2" );
        assertTrue( r.getStderr().contains( "still-here" ), "stderr was silenced: " + r.getStderr() );
    }

    @Test
    void aBadTimeoutIsRefused() throws Exception {
        publish();
        for ( final String bad : new String[] { "abc", "" } ) {
            final ExecResult r = run( bad );
            assertEquals( 2, r.getExitCode(), r.getStdout() );
            assertTrue( r.getStderr().contains( "MIGRATE_LOCK_TIMEOUT" ), r.getStderr() );
        }
        assertFalse( scalar( "SELECT to_regclass('public.schema_migrations') IS NOT NULL" ).startsWith( "t" ) );
    }
}
