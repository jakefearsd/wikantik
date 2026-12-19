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
import com.sun.net.httpserver.HttpServer;
import com.wikantik.TestEngine;
import com.wikantik.TestJNDIContext;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.ontology.runtime.OntologyRebuildCoordinator;
import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boot-time one-shots that write shared state (boot-write audit rows B1, B2, B3/B4, B6) are deferred on a standby:
 * each is registered as a promotion task, and runs once promotion has opened the write guard, before the active-only
 * jobs start. In single mode nothing is deferred and the boot persists as it always has.
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class DeferredBootWritesTest {

    private static final Set< String > BOOT_THREADS = Set.of( "structural-index-bootstrap", "wikantik-ontology-rebuild",
            "wikantik-drift-sweep" );
    private static final String HUB = "01JDEFERHUB0000000000000HH";
    private static final String MEMBER_ONE = "01JDEFERMEMBER100000000001";
    private static final String MEMBER_TWO = "01JDEFERMEMBER200000000002";
    private static final String IMPORT_LOGIN = "deferred-import-user";

    private DataSource ds;

    @BeforeAll
    void bindDatabase() throws Exception {
        ds = PostgresTestDb.createDataSource();
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            org.apache.logging.log4j.LogManager.getLogger( DeferredBootWritesTest.class )
                    .debug( "java:comp/env already bound: {}", e.getMessage() );
        }
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        try {
            ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        }
    }

    @AfterEach
    void cleanUpDatabase() throws SQLException {
        HaExit.setForTests( null );
        HaRuntime.resetForTests();   // a lease-mode engine's shutdown leaves writing closed for good
        // page_verification rows go with their canonical ids (ON DELETE CASCADE).
        Jdbc.unguarded( ds ).update( "DELETE FROM page_canonical_ids WHERE canonical_id LIKE '01JDEFER%'", ps -> { } );
        Jdbc.unguarded( ds ).update( "DELETE FROM login_token WHERE login_name = ?", ps -> ps.setString( 1, IMPORT_LOGIN ) );
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, "
                + "last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, "
                + "expires=now(), renewed=now() WHERE name='active'", ps -> { } );
    }

    @AfterAll
    void unbindDatabase() {
        TestJNDIContext.reset();
    }

    @Test
    @Timeout( value = 3, unit = TimeUnit.MINUTES )
    void standbyRegistersTheDeferredWritesInOrder() throws Exception {
        holdLeaseElsewhere();
        final Path root = root( "order" );
        final Properties props = standbyProps( root, "http://127.0.0.1:1/api/health" );
        // Hybrid retrieval on (against an embedding server that is never called at boot), so the embedding
        // reconcile is wired.
        props.setProperty( "wikantik.search.hybrid.enabled", "true" );
        props.setProperty( "wikantik.search.embedding.base-url", "http://127.0.0.1:1" );
        props.setProperty( "wikantik.search.embedding.model", "bge-m3" );
        props.setProperty( "wikantik.search.dense.backend", "inmemory" );

        final TestEngine engine = new TestEngine( props );
        try {
            assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must boot as a standby" );
            // Registration follows the boot-step order: login-tokens, structural-spine, hybrid-retrieval, ontology.
            assertEquals( List.of( "remember-me-import", "structural-index-persist", "embedding-reconcile",
                    "ontology-hooks" ), HaRuntime.current().promotionTasks().names() );
            awaitBootThreads();
        } finally {
            engine.stop();
        }
    }

    @Test
    @Timeout( value = 3, unit = TimeUnit.MINUTES )
    void aStandbyThatWinsTheLeaseIsPromotedWithItsDeferredWritesDone() throws Exception {
        HaExit.setForTests( code -> { } );
        holdLeaseElsewhere();
        final HttpServer probe = healthyProbe();
        final Path root = root( "promote" );
        seedPages( root.resolve( "pages" ) );
        final Path cookies = root.resolve( "work" ).resolve( "logincookies" );
        Files.createDirectories( cookies );
        final Path cookie = cookies.resolve( "fedcba9876543210fedcba9876543210" );
        Files.writeString( cookie, IMPORT_LOGIN, StandardCharsets.UTF_8 );
        final Properties props = standbyProps( root,
                "http://127.0.0.1:" + probe.getAddress().getPort() + "/api/health" );

        try ( LogCapture log = new LogCapture( "com.wikantik", Level.DEBUG ) ) {
            final TestEngine engine = new TestEngine( props );
            try {
                assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must boot as a standby" );
                awaitBootThreads();
                assertEquals( 0, canonicalIds(), "a standby must not persist canonical ids at boot" );
                assertEquals( 0, verifications(), "nor verification rows" );
                assertTrue( Files.exists( cookie ), "a standby must not import the remember-me files at boot" );
                final OntologyRebuildCoordinator ontology = engine.getManager( OntologyRebuildCoordinator.class );
                assertTrue( ontology.rebuiltWhileStandby(), "the standby's start-up rebuild held its hooks back" );

                // The engine's own Promotion drives it once the lease is free. A task registered after the boot's
                // runs last, so it sees what every deferred write saw: the guard open, the jobs not yet started.
                final List< Boolean > writableDuring = new CopyOnWriteArrayList<>();
                final List< Boolean > activeDuring = new CopyOnWriteArrayList<>();
                HaRuntime.current().promotionTasks().register( "observe", () -> {
                    writableDuring.add( Ha.mayWrite() );
                    activeDuring.add( Ha.isActive() );
                } );
                final int logged = log.events().size();
                Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET released=true WHERE name='active'", ps -> { } );
                awaitRole( HaRole.ACTIVE );
                // Promotion marks the role ACTIVE first and logs ha.promoted right after, on its own thread.
                await().atMost( Duration.ofSeconds( 10 ) ).pollDelay( Duration.ZERO ).pollInterval( Duration.ofMillis( 5 ) )
                        .until( () -> log.events().stream().skip( logged )
                                .anyMatch( e -> "ha.promoted".equals( e.getContextData().getValue( "event.action" ) ) ) );

                assertEquals( List.of( true ), writableDuring,
                        "promotion opened the write guard before the deferred writes" );
                assertEquals( List.of( false ), activeDuring, "the active-only jobs start after the deferred writes" );
                assertTrue( Ha.mayWrite() );
                assertTrue( Ha.isActive(), "the promoted container runs the active-only jobs" );
                assertEquals( 3, canonicalIds(), "the deferred structural rebuild persists the authored ids" );
                assertEquals( 3, verifications(), "and their verification rows (audit row B4)" );
                assertFalse( Files.exists( cookie ), "the deferred import consumed the remember-me file" );
                assertEquals( 1, importedTokens(), "and recorded its token" );
                assertFalse( ontology.rebuiltWhileStandby(), "the held-back hooks ran" );
                // One snapshot: events() copies, and two calls can differ in length while the engine still logs.
                final List< LogEvent > all = log.events();
                final List< LogEvent > during = all.subList( logged, all.size() );
                assertTrue( during.stream()
                        .anyMatch( e -> "ha.promoted".equals( e.getContextData().getValue( "event.action" ) ) ),
                        "promotion logged ha.promoted" );
                // The standby's structural index already reflected the store, so promotion wrote its rows from the
                // projection instead of re-parsing the corpus a second time (O5 step 1).
                assertTrue( during.stream().anyMatch( e -> e.getMessage().getFormattedMessage()
                        .startsWith( "Structural index persisted from the vouched projection" ) ),
                        "promotion persisted the vouched projection" );
                assertTrue( during.stream().noneMatch( e -> e.getMessage().getFormattedMessage()
                        .startsWith( "Structural index: no vouched projection" ) ), "and did not rebuild in full" );
                assertTrue( during.stream().noneMatch( DeferredBootWritesTest::isRefusal ),
                        "no deferred write may be refused: " + during.stream().filter( DeferredBootWritesTest::isRefusal )
                                .map( e -> e.getMessage().getFormattedMessage() ).toList() );
            } finally {
                engine.stop();
                probe.stop( 0 );
            }
        }
    }

    @Test
    @Timeout( value = 3, unit = TimeUnit.MINUTES )
    void singleModeRegistersNothingAndPersistsAtBoot() throws Exception {
        final Path root = root( "single" );
        seedPages( root.resolve( "pages" ) );
        final Properties props = baseProps( root );
        final TestEngine engine = new TestEngine( props );
        try {
            assertFalse( HaRuntime.current().leaseMode() );
            assertEquals( List.of(), HaRuntime.current().promotionTasks().names() );
            awaitBootThreads();
            assertEquals( 3, canonicalIds(), "single mode persists the authored ids at boot" );
            assertEquals( 3, verifications() );
        } finally {
            engine.stop();
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private void holdLeaseElsewhere() throws SQLException {
        Jdbc.unguarded( ds ).update( "UPDATE ha_lease SET holder='the-other-container', epoch=41, released=false, "
                + "hold=false, expires=now() + interval '1 hour', renewed=now() WHERE name='active'", ps -> { } );
    }

    private static Path root( final String what ) {
        return Path.of( "target", "deferred-boot-writes-" + what + "-" + System.nanoTime() );
    }

    private static Properties baseProps( final Path root ) {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.test.disable-clean-props", "true" );
        props.setProperty( "wikantik.fileSystemProvider.pageDir", root.resolve( "pages" ).toString() );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", root.resolve( "attachments" ).toString() );
        props.setProperty( "wikantik.workDir", root.resolve( "work" ).toString() );
        return props;
    }

    private static Properties standbyProps( final Path root, final String probeUrl ) {
        final Properties props = baseProps( root );
        props.setProperty( HaConfig.KEY_MODE, "lease" );
        props.setProperty( HaConfig.KEY_HOLDER_ID, "deferred-under-test" );
        props.setProperty( HaConfig.KEY_LEASE, "6" );
        props.setProperty( HaConfig.KEY_RENEW, "2" );
        props.setProperty( HaConfig.KEY_DEADLINE, "4" );
        props.setProperty( HaConfig.KEY_POLL, "1" );
        props.setProperty( HaConfig.KEY_PROBE, probeUrl );
        return props;
    }

    /** The self-probe target: answers 200, so the promoted container renews its lease. */
    private static HttpServer healthyProbe() throws java.io.IOException {
        final HttpServer server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
        server.createContext( "/api/health", exchange -> {
            exchange.sendResponseHeaders( 200, -1 );
            exchange.close();
        } );
        server.start();
        return server;
    }

    private static void seedPages( final Path pageDir ) throws java.io.IOException {
        Files.createDirectories( pageDir );
        Files.writeString( pageDir.resolve( "DeferHub.md" ), page( HUB, "hub", "cluster: deferred-probe\n" )
                + "[DeferOne](DeferOne) and [DeferTwo](DeferTwo).\n", StandardCharsets.UTF_8 );
        Files.writeString( pageDir.resolve( "DeferOne.md" ), page( MEMBER_ONE, "article", "cluster: deferred-probe\n"
                + "verified_at: 2026-11-01T00:00:00Z\nverified_by: admin\n" ), StandardCharsets.UTF_8 );
        Files.writeString( pageDir.resolve( "DeferTwo.md" ), page( MEMBER_TWO, "article", "cluster: deferred-probe\n" ),
                StandardCharsets.UTF_8 );
    }

    private static String page( final String canonicalId, final String type, final String extra ) {
        return "---\ncanonical_id: " + canonicalId + "\ntype: " + type + "\nsummary: A page of the deferred-write probe"
                + "\n" + extra + "---\n# Deferred write probe\n\nBody text.\n";
    }

    private long canonicalIds() throws SQLException {
        return count( "SELECT count(*) FROM page_canonical_ids WHERE canonical_id LIKE '01JDEFER%'" );
    }

    private long verifications() throws SQLException {
        return count( "SELECT count(*) FROM page_verification WHERE canonical_id LIKE '01JDEFER%'" );
    }

    private long importedTokens() throws SQLException {
        return Jdbc.unguarded( ds ).queryOne( "SELECT count(*) FROM login_token WHERE login_name = ?",
                ps -> ps.setString( 1, IMPORT_LOGIN ), rs -> rs.getLong( 1 ) ).orElse( 0L );
    }

    private long count( final String sql ) throws SQLException {
        return Jdbc.unguarded( ds ).queryOne( sql, ps -> { }, rs -> rs.getLong( 1 ) ).orElse( 0L );
    }

    private static void awaitBootThreads() throws InterruptedException {
        await().atMost( Duration.ofSeconds( 90 ) ).pollInterval( Duration.ofMillis( 20 ) )
                .until( () -> Thread.getAllStackTraces().keySet().stream()
                        .noneMatch( t -> t.isAlive() && BOOT_THREADS.contains( t.getName() ) ) );
    }

    private static void awaitRole( final HaRole role ) throws InterruptedException {
        await().atMost( Duration.ofSeconds( 60 ) ).pollInterval( Duration.ofMillis( 20 ) )
                .until( () -> HaRuntime.current().role() == role );
        assertSame( role, HaRuntime.current().role(), "the standby must acquire the released lease and be promoted" );
    }

    private static boolean isRefusal( final LogEvent e ) {
        final String msg = e.getMessage().getFormattedMessage().toLowerCase( Locale.ROOT );
        if ( msg.contains( "write refused" ) || msg.contains( "read-only transaction" ) || msg.contains( "25006" ) ) {
            return true;
        }
        for ( Throwable t = e.getThrown(); t != null; t = t.getCause() ) {
            if ( t instanceof SQLException s && com.wikantik.jdbc.guard.WriteRefusedException.SQL_STATE.equals( s.getSQLState() ) ) {
                return true;
            }
        }
        return false;
    }
}
