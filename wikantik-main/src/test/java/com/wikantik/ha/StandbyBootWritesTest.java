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
import com.wikantik.TestEngine;
import com.wikantik.TestJNDIContext;
import com.wikantik.api.observability.MeterRegistryHolder;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.guard.WriteGuards;
import com.wikantik.jdbc.guard.WriteRefusedException;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.testing.LogCapture;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A lease-mode engine that stays standby (another holder owns the lease) must not attempt a single shared write
 * while it boots, finishes its background start-up work, and catches up on a page changed by the other container.
 * The setup gives each start-up writer something to do: pages whose canonical ids the active container has already
 * recorded, a remember-me cookie file left in the work folder, and collaboration switched on so its
 * daemons start (the removed work flag is also still set, to show it is ignored). Each refused write is listed with the logger that reported it, so a failure names its source
 * (boot-write audit, docs/superpowers/plans/2026-12-03-blue-green-stage-c-boot-writes.md).
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class StandbyBootWritesTest {

    private static final Set< String > BOOT_THREADS = Set.of( "structural-index-bootstrap", "wikantik-ontology-rebuild",
            "wikantik-drift-sweep" );

    private DataSource ds;

    @BeforeAll
    void bindDatabase() throws Exception {
        ds = PostgresTestDb.createDataSource();
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            org.apache.logging.log4j.LogManager.getLogger( StandbyBootWritesTest.class )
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
        cleanUpDatabase();
        TestJNDIContext.reset();
    }

    private void cleanUpDatabase() throws SQLException {
        // page_verification rows go with their canonical ids (ON DELETE CASCADE).
        Jdbc.unguarded( ds ).update( "DELETE FROM page_canonical_ids WHERE canonical_id LIKE '01JSTANDBY%'", ps -> { } );
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, "
                + "last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, "
                + "expires=now(), renewed=now() WHERE name='active'", ps -> { } );
    }

    @Test
    @Timeout( value = 3, unit = TimeUnit.MINUTES )
    void standbyBootAttemptsNoSharedWrite() throws Exception {
        // Another container holds the lease far into the future, so this engine never leaves STANDBY.
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder='the-other-container', epoch=41, released=false, "
                + "hold=false, expires=now() + interval '1 hour', renewed=now() WHERE name='active'", ps -> { } );

        // The active container has already recorded the seeded pages' canonical ids, as it would have in production.
        for ( final String[] row : new String[][] { { "01JSTANDBYHUB000000000000H", "ProbeHub", "hub" },
                { "01JSTANDBYMEMBER1000000001", "MemberOne", "article" },
                { "01JSTANDBYMEMBER2000000002", "MemberTwo", "article" } } ) {
            Jdbc.unguarded( ds ).update( "INSERT INTO page_canonical_ids (canonical_id, current_slug, title, type, cluster) "
                    + "VALUES (?, ?, ?, ?, 'standby-probe') ON CONFLICT DO NOTHING", ps -> {
                        ps.setString( 1, row[ 0 ] );
                        ps.setString( 2, row[ 1 ] );
                        ps.setString( 3, row[ 1 ] );
                        ps.setString( 4, row[ 2 ] );
                    } );
        }

        final Path root = Path.of( "target", "standby-boot-writes-" + System.nanoTime() );
        final Path pageDir = root.resolve( "pages" );
        final Path workDir = root.resolve( "work" );
        seedPages( pageDir );
        // A remember-me cookie file left in the work folder by an older release: the boot imports it into the database.
        Files.createDirectories( workDir.resolve( "logincookies" ) );
        Files.writeString( workDir.resolve( "logincookies" ).resolve( "0123456789abcdef0123456789abcdef" ), "admin",
                StandardCharsets.UTF_8 );

        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.test.disable-clean-props", "true" );
        props.setProperty( com.wikantik.auth.AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        props.setProperty( "wikantik.fileSystemProvider.pageDir", pageDir.toString() );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", root.resolve( "attachments" ).toString() );
        props.setProperty( "wikantik.workDir", workDir.toString() );
        props.setProperty( HaConfig.KEY_MODE, "lease" );
        props.setProperty( HaConfig.KEY_HOLDER_ID, "standby-under-test" );
        props.setProperty( HaConfig.KEY_LEASE, "6" );
        props.setProperty( HaConfig.KEY_RENEW, "2" );
        props.setProperty( HaConfig.KEY_DEADLINE, "4" );
        props.setProperty( HaConfig.KEY_POLL, "1" );
        props.setProperty( HaConfig.KEY_PROBE, "http://127.0.0.1:1/api/health" ); // never probed by a standby
        props.setProperty( "wikantik.cache.watcherEnabled", "true" );
        props.setProperty( "wikantik.cache.watcherInterval", "1" );
        props.setProperty( "wikantik.work.enabled", "true" );
        props.setProperty( "wikantik.collab.enabled", "true" );

        final long refusalsBefore = WriteGuards.refusals();
        final List< String > sources = new ArrayList<>();
        // A real registry, so the work-meter assertion below can fail: the holder is null in wikantik-main tests.
        final MeterRegistry previousMeters = MeterRegistryHolder.get();
        final SimpleMeterRegistry meters = new SimpleMeterRegistry();
        MeterRegistryHolder.set( meters );
        try ( LogCapture log = new LogCapture( "com.wikantik", Level.DEBUG );
              AutoCloseable restoreMeters = () -> MeterRegistryHolder.set( previousMeters ) ) {
            final TestEngine engine = new TestEngine( props );
            try {
                assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must boot as a standby" );
                // wikantik.work.enabled is still set above: the removed work feature must ignore it.
                assertEquals( List.of(), meters.getMeters().stream().map( m -> m.getId().getName() )
                        .filter( n -> n.startsWith( "wikantik_work_" ) ).toList() );
                assertFalse( WriteGuards.current().isOpen(), "a standby's write guard must be closed" );
                awaitBootThreads();

                // The other container saves a page: the watcher picks it up and fires POST_SAVE_BEGIN here.
                Files.writeString( pageDir.resolve( "StandbyWatcherProbe.md" ), page( "01JSTANDBYPROBE0000000000P",
                        "article", "Written by the other container while this one is standby" )
                        + "See [MemberOne](MemberOne).\n", StandardCharsets.UTF_8 );
                Thread.sleep( 5_000 ); // sleep kept: gives the page-directory watcher time to notice the file written above and fire POST_SAVE_BEGIN on this standby, so any refused shared write shows up in the counters below (no observable completion signal)
                awaitBootThreads();
                assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must still be a standby" );
            } finally {
                engine.stop();
            }
            for ( final LogEvent e : log.events() ) {
                if ( isRefusal( e ) ) {
                    sources.add( describe( e ) );
                }
            }
        }
        final long refused = WriteGuards.refusals() - refusalsBefore;
        assertEquals( 0, refused, "a standby attempted " + refused + " shared write(s); logged sources ("
                + sources.size() + "):\n" + String.join( "\n", sources ) );
    }

    /**
     * A boot step whose write the guard refuses is logged and the boot goes on: the steps after it still wire their
     * services, and the engine finishes starting as a standby.
     */
    @Test
    @Timeout( value = 3, unit = TimeUnit.MINUTES )
    void aGuardRefusalDuringBootDoesNotStopStartUp() throws Exception {
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder='the-other-container', epoch=41, released=false, "
                + "hold=false, expires=now() + interval '1 hour', renewed=now() WHERE name='active'", ps -> { } );
        final Path root = Path.of( "target", "standby-boot-refusal-" + System.nanoTime() );
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.test.disable-clean-props", "true" );
        props.setProperty( "wikantik.fileSystemProvider.pageDir", root.resolve( "pages" ).toString() );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", root.resolve( "attachments" ).toString() );
        props.setProperty( "wikantik.workDir", root.resolve( "work" ).toString() );
        props.setProperty( HaConfig.KEY_MODE, "lease" );
        props.setProperty( HaConfig.KEY_HOLDER_ID, "standby-under-test" );
        props.setProperty( HaConfig.KEY_PROBE, "http://127.0.0.1:1/api/health" );

        final long refusalsBefore = WriteGuards.refusals();
        final TestEngine engine = com.wikantik.BootStepInjectingTestEngine.build( props, "structural-spine",
                com.wikantik.runtime.boot.BootStep.abortRestOnFailure( "test-shared-write", env ->
                        new Jdbc( env.dataSource() ).update( "INSERT INTO page_canonical_ids (canonical_id, "
                                + "current_slug, title, type) VALUES ('01JSTANDBYREFUSED000000000', 'Refused', "
                                + "'Refused', 'article')", ps -> { } ) ) );
        try {
            assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must boot as a standby" );
            assertTrue( WriteGuards.refusals() > refusalsBefore, "the injected step's write must have been refused" );
            assertNotNull( engine.getManager( com.wikantik.ontology.runtime.OntologyRebuildCoordinator.class ),
                    "the ontology step, after the refused one, must have run" );
            assertNotNull( engine.getKnowledgeSubsystem(), "the datasource boot must have finished every step" );
            awaitBootThreads();
        } finally {
            engine.stop();
            Jdbc.unguarded( ds ).update( "DELETE FROM page_canonical_ids WHERE canonical_id = '01JSTANDBYREFUSED000000000'",
                    ps -> { } );
        }
    }

    /** A small clustered corpus whose pages carry authored canonical ids, so start-up has rows it would persist. */
    private static void seedPages( final Path pageDir ) throws java.io.IOException {
        Files.createDirectories( pageDir );
        Files.writeString( pageDir.resolve( "ProbeHub.md" ), page( "01JSTANDBYHUB000000000000H", "hub",
                "The hub of the standby probe cluster" ).replace( "---\n#", "cluster: standby-probe\n---\n#" )
                + "[MemberOne](MemberOne) and [MemberTwo](MemberTwo).\n", StandardCharsets.UTF_8 );
        Files.writeString( pageDir.resolve( "MemberOne.md" ), page( "01JSTANDBYMEMBER1000000001", "article",
                "First member of the standby probe cluster" ).replace( "---\n#",
                "cluster: standby-probe\nverified_at: 2026-11-01T00:00:00Z\nverified_by: admin\n---\n#" )
                + "See [MemberTwo](MemberTwo).\n", StandardCharsets.UTF_8 );
        Files.writeString( pageDir.resolve( "MemberTwo.md" ), page( "01JSTANDBYMEMBER2000000002", "article",
                "Second member of the standby probe cluster" ).replace( "---\n#", "cluster: standby-probe\n---\n#" )
                + "Back to [ProbeHub](ProbeHub).\n", StandardCharsets.UTF_8 );
    }

    private static String page( final String canonicalId, final String type, final String summary ) {
        return "---\ncanonical_id: " + canonicalId + "\ntype: " + type + "\nsummary: " + summary
                + "\ntags: [standby]\n---\n# " + summary + "\n\nSome body text about standby containers.\n";
    }

    private static void awaitBootThreads() throws InterruptedException {
        await().atMost( Duration.ofSeconds( 90 ) ).pollInterval( Duration.ofMillis( 20 ) )
                .until( () -> Thread.getAllStackTraces().keySet().stream()
                        .noneMatch( t -> t.isAlive() && BOOT_THREADS.contains( t.getName() ) ) );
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
            if ( t.getMessage() != null && t.getMessage().contains( "read-only transaction" ) ) {
                return true;
            }
        }
        return false;
    }

    private static String describe( final LogEvent e ) {
        final StringBuilder sb = new StringBuilder();
        sb.append( e.getLevel() ).append( ' ' ).append( e.getLoggerName() ).append( " [" ).append( e.getThreadName() )
          .append( "] " ).append( e.getMessage().getFormattedMessage() );
        final Throwable t = e.getThrown();
        if ( t != null ) {
            for ( final StackTraceElement f : t.getStackTrace() ) {
                final String c = f.getClassName();
                if ( c.startsWith( "com.wikantik" ) && !c.startsWith( "com.wikantik.jdbc" ) ) {
                    sb.append( " @ " ).append( f );
                    break;
                }
            }
        }
        return sb.toString();
    }
}
