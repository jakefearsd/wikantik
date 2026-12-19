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
package com.wikantik.its.ha;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.postgresql.ds.PGSimpleDataSource;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.BooleanSupplier;

import static com.wikantik.its.ha.TwoNodeHarness.BLUE;
import static com.wikantik.its.ha.TwoNodeHarness.GREEN;
import static com.wikantik.its.ha.TwoNodeHarness.other;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lease mode end to end: two nodes on one database and one page folder (spec C1-C10, "End to end"). The tests run in
 * order on one pair of nodes; a node that exits is restarted by the test itself, standing in for compose. Each test
 * starts with a fresh hold window, so only test 7 makes two unplanned takeovers inside one.
 */
@TestMethodOrder( MethodOrderer.OrderAnnotation.class )
class LeaseFailoverIT {

    /** The nodes' lease lifetime, as it-ha-cascade.properties sets it (the spec default 30 s, halved). */
    private static final Duration LEASE = leaseFromCascade();
    /** Kill of the active to the standby ready: lease expiry plus a poll (1 s) plus promotion, 15 s in all. */
    private static final Duration UNPLANNED = LEASE.plusSeconds( 15 );
    /** Step-down, SIGTERM or a cleared hold to the other node ready. */
    private static final Duration PLANNED = Duration.ofSeconds( 15 );
    /** How long a suppressed takeover is watched not to happen: well past the time an allowed one takes. */
    private static final Duration SUPPRESSED = UNPLANNED.plusSeconds( 15 );
    /** Test 1: both nodes up and in their roles. */
    private static final Duration FIRST_BOOT = Duration.ofSeconds( 60 );
    /** Patience for a restarted node to boot into standby, and for a timed wait to show how long it really took. */
    private static final Duration PATIENCE = Duration.ofSeconds( 180 );

    private static final Gson GSON = new Gson();
    private static TwoNodeHarness ha;

    @BeforeAll
    static void startBothNodes() throws Exception {
        ha = TwoNodeHarness.fromSystemProperties();
        ha.start( BLUE );
        awaitWithin( FIRST_BOOT, () -> ha.readyStatus( BLUE ) == 200, "blue, started alone, ready (200)" );
        ha.start( GREEN );
    }

    @AfterAll
    static void stopBothNodes() {
        if ( ha != null ) {
            ha.close();
        }
    }

    /** A test-fixture write on the IT database: a fresh hold window for every test. App code is untouched. */
    @BeforeEach
    void resetHoldWindow() throws Exception {
        db().update( "UPDATE ha_lease SET hold = false, last_unplanned_takeover = NULL WHERE name = 'active'",
                SqlBinder.NONE );
    }

    /** The IT database, for test-fixture reads and writes of the lease row. */
    private static Jdbc db() {
        final PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames( new String[] { "localhost" } );
        ds.setPortNumbers( new int[] { Integer.parseInt( System.getProperty( "it.db.port" ) ) } );
        ds.setDatabaseName( System.getProperty( "it.db.name" ) );
        ds.setUser( System.getProperty( "it.db.user" ) );
        ds.setPassword( System.getProperty( "it.db.password" ) );
        return Jdbc.unguarded( ds );
    }

    @Test
    @Order( 1 )
    void firstNodeBecomesActiveSecondStaysStandby() throws Exception {
        awaitWithin( FIRST_BOOT, () -> ha.readyStatus( BLUE ) == 200 && isStandby( GREEN ),
                "blue ready (200) and green standby (503) within " + FIRST_BOOT.toSeconds() + " s" );

        final HttpResponse< String > main = ha.get( GREEN, "/wiki/Main" );
        assertEquals( 503, main.statusCode(), "the standby refuses page requests: " + main.body() );
        assertEquals( "5", main.headers().firstValue( "Retry-After" ).orElse( null ), "Retry-After on the standby's 503" );
    }

    @Test
    @Order( 2 )
    void pageSavedOnActiveIsFoundOnStandbyAfterCatchUp() throws Exception {
        final String active = awaitPair();
        final String standby = other( active );
        final String word = "haprobe" + letters( 10 );
        final long standbyLog = ha.logSize( standby );

        final HttpResponse< String > page = ha.send( active, "PUT", "/api/pages/HaProbePage", GSON.toJson( Map.of(
                "content", "---\ncluster: ha-probe\nsummary: The page the lease-mode IT saves on the active node\n---\n"
                        + "# Ha probe\n\nThe word " + word + " marks this page.\n",
                "changeNote", "LeaseFailoverIT" ) ) );
        assertEquals( 200, page.statusCode(), "save HaProbePage on " + active + ": " + page.body() );
        final HttpResponse< String > hub = ha.send( active, "PUT", "/api/pages/HaProbeHub", GSON.toJson( Map.of(
                "content", "---\ntype: hub\ncluster: ha-probe\nsummary: The hub of the lease-mode IT's probe cluster\n---\n"
                        + "# Ha probe hub\n\nSee [HaProbePage]().\n",
                "changeNote", "LeaseFailoverIT" ) ) );
        assertEquals( 200, hub.statusCode(), "save HaProbeHub on " + active + ": " + hub.body() );

        awaitCatchUpSaw( standby, standbyLog, 2 ); // the standby's catch-up has diffed both pages in

        ha.kill( active );
        awaitReady( standby );

        final HttpResponse< String > read = ha.get( standby, "/api/pages/HaProbePage" );
        assertEquals( 200, read.statusCode(), "HaProbePage on the new active " + standby + ": " + read.body() );
        final HttpResponse< String > search = ha.get( standby, "/api/search?q=" + word );
        assertEquals( 200, search.statusCode(), "search on " + standby + ": " + search.body() );
        assertTrue( search.body().contains( "HaProbePage" ), "search for " + word + " finds HaProbePage: " + search.body() );
        final HttpResponse< String > clusters = ha.get( standby, "/api/structure/clusters" );
        assertEquals( 200, clusters.statusCode(), "clusters on " + standby + ": " + clusters.body() );
        assertTrue( clusters.body().contains( "\"ha-probe\"" ), "the ha-probe cluster is listed: " + clusters.body() );

        ha.start( active );
    }

    @Test
    @Order( 3 )
    void killingTheActiveMakesTheStandbyReadyWithinTheLeasePlus15s() throws Exception {
        final String active = awaitPair();
        final String standby = other( active );

        final long t0 = System.nanoTime();
        ha.kill( active );
        final Duration took = awaitReady( standby, t0 );
        assertTrue( took.compareTo( UNPLANNED ) <= 0,
                standby + " ready " + took.toMillis() + " ms after the kill of " + active + "; bound " + UNPLANNED );
        assertEquals( "unplanned", lease( standby ).get( "takeoverKind" ).getAsString() );

        ha.start( active );
    }

    @Test
    @Order( 4 )
    void stepDownHandsOverInUnder15s() throws Exception {
        final String active = awaitPair();
        final String standby = other( active );

        final long t0 = System.nanoTime();
        final HttpResponse< String > step = ha.post( active, "/admin/ha/step-down" );
        assertEquals( 202, step.statusCode(), "step-down on " + active + ": " + step.body() );
        final Duration took = awaitReady( standby, t0 );
        assertTrue( took.compareTo( PLANNED ) <= 0,
                standby + " ready " + took.toMillis() + " ms after the step-down of " + active + "; bound " + PLANNED );
        assertEquals( 0, ha.awaitExit( active, Duration.ofSeconds( 60 ) ), active + " exits 0 after a step-down" );

        ha.start( active );
        awaitStandby( active );
    }

    @Test
    @Order( 5 )
    void sigtermHandsOverInUnder15s() throws Exception {
        final String active = awaitPair();
        final String standby = other( active );

        final long t0 = System.nanoTime();
        ha.term( active );
        final Duration took = awaitReady( standby, t0 );
        assertTrue( took.compareTo( PLANNED ) <= 0,
                standby + " ready " + took.toMillis() + " ms after SIGTERM to " + active + "; bound " + PLANNED );
        assertEquals( "planned", lease( standby ).get( "takeoverKind" ).getAsString() );

        ha.awaitExit( active, Duration.ofSeconds( 60 ) );
        ha.start( active );
    }

    @Test
    @Order( 6 )
    void aRestartedStandbyCatchesUpOnPagesChangedWhileItWasDown() throws Exception {
        final String active = awaitPair();
        final String standby = other( active );
        final String oldWord = "hadownold" + letters( 10 );
        final String newWord = "hadownnew" + letters( 10 );
        final String goneWord = "hadowngone" + letters( 10 );

        final long standbyLog = ha.logSize( standby );
        savePage( active, "HaDownChanged", "The word " + oldWord + " marks this page." );
        savePage( active, "HaDownDeleted", "The word " + goneWord + " marks this page." );
        // The standby's catch-up has diffed both pages in; the SIGTERM below then saves its page listing (its drain
        // waits for the catch-up's lock, so a pass still re-processing them finishes first).
        awaitCatchUpSaw( standby, standbyLog, 2 );

        ha.term( standby );
        ha.awaitExit( standby, Duration.ofSeconds( 60 ) );

        // While the standby is down: one page changes, another goes.
        savePage( active, "HaDownChanged", "The word " + newWord + " marks this page now." );
        final HttpResponse< String > gone = ha.send( active, "DELETE", "/api/pages/HaDownDeleted", null );
        assertEquals( 200, gone.statusCode(), "delete HaDownDeleted on " + active + ": " + gone.body() );

        ha.start( standby );
        awaitStandby( standby );

        // The restarted standby promotes: its first catch-up diffs against the listing it saved before it stopped.
        final HttpResponse< String > step = ha.post( active, "/admin/ha/step-down" );
        assertEquals( 202, step.statusCode(), "step-down on " + active + ": " + step.body() );
        awaitReady( standby );

        final HttpResponse< String > changed = ha.get( standby, "/api/search?q=" + newWord );
        assertEquals( 200, changed.statusCode(), "search on " + standby + ": " + changed.body() );
        assertTrue( changed.body().contains( "HaDownChanged" ),
                "search for " + newWord + " finds HaDownChanged: " + changed.body() );
        final HttpResponse< String > deleted = ha.get( standby, "/api/search?q=" + goneWord );
        assertEquals( 200, deleted.statusCode(), "search on " + standby + ": " + deleted.body() );
        assertTrue( !deleted.body().contains( "HaDownDeleted" ),
                "search for " + goneWord + " no longer lists HaDownDeleted: " + deleted.body() );

        ha.awaitExit( active, Duration.ofSeconds( 60 ) );
        ha.start( active );
    }

    @Test
    @Order( 7 )
    void secondUnplannedKillInsideTheHoldWindowDoesNotSwitch() throws Exception {
        final String first = awaitPair();
        final String second = other( first );

        // Unplanned takeover #1: allowed.
        final long t0 = System.nanoTime();
        ha.kill( first );
        final Duration took = awaitReady( second, t0 );
        assertTrue( took.compareTo( UNPLANNED ) <= 0,
                second + " ready " + took.toMillis() + " ms after the kill of " + first + "; bound " + UNPLANNED );
        ha.start( first );
        awaitStandby( first );

        // Unplanned takeover #2, inside the hold window: suppressed, the hold is set, nobody is active.
        final long offset = ha.logSize( first );
        ha.kill( second );
        Thread.sleep( SUPPRESSED.toMillis() );
        assertTrue( isStandby( first ), first + " is still standby " + SUPPRESSED.toSeconds() + " s after the second kill" );
        assertTrue( lease( first ).get( "hold" ).getAsBoolean(), "the hold is set on the lease row" );
        assertTrue( ha.logSince( first, offset ).contains( "ha.failover_suppressed" ),
                first + "'s log names ha.failover_suppressed (" + ha.log( first ) + ")" );

        // Clearing the hold also resets the window: the survivor takes over.
        final long t1 = System.nanoTime();
        final HttpResponse< String > clear = ha.send( first, "DELETE", "/admin/ha/hold", null );
        assertEquals( 200, clear.statusCode(), "clear the hold on " + first + ": " + clear.body() );
        final Duration cleared = awaitReady( first, t1 );
        assertTrue( cleared.compareTo( PLANNED ) <= 0,
                first + " ready " + cleared.toMillis() + " ms after the hold was cleared; bound " + PLANNED );
    }

    /**
     * A whole-host hard restart inside an armed hold window: both JVMs SIGKILLed and Postgres restarted (its container,
     * as a reboot restarts it), then the last active node started at once, with no wait for the lease to expire (its
     * first read may still see the lease valid). The row was last renewed before this Postgres started, so the takeover
     * is not suppressed and does not restamp the window. It leaves one node running; test 9 starts the other.
     */
    @Test
    @Order( 8 )
    void aHardRestartOfTheWholeStackInsideTheHoldWindowIsNotSuppressed() throws Exception {
        final String active = awaitActive();
        for ( final String node : TwoNodeHarness.NODES ) {
            if ( ha.isAlive( node ) ) {
                ha.kill( node );
            }
        }
        // An unplanned takeover just armed the window (a test-fixture write, as resetHoldWindow's).
        final java.sql.Timestamp armed = db().queryOne( "UPDATE ha_lease SET last_unplanned_takeover = now() "
                + "WHERE name = 'active' RETURNING last_unplanned_takeover", SqlBinder.NONE, rs -> rs.getTimestamp( 1 ) )
                .orElseThrow();
        restartPostgres();
        assertTrue( db().queryOne( "SELECT NOT released AND renewed < pg_postmaster_start_time() FROM ha_lease "
                + "WHERE name = 'active'", SqlBinder.NONE, rs -> rs.getBoolean( 1 ) ).orElse( false ),
                "the lease " + active + " held is unreleased and was last renewed before Postgres restarted" );

        final long t0 = System.nanoTime();
        ha.start( active );
        awaitReady( active, t0 );
        final JsonObject lease = lease( active );
        assertTrue( !lease.get( "hold" ).getAsBoolean(), "a stack restart is never suppressed: " + lease );
        assertEquals( "unplanned", lease.get( "takeoverKind" ).getAsString() );
        assertEquals( armed, db().queryOne( "SELECT last_unplanned_takeover FROM ha_lease WHERE name = 'active'",
                SqlBinder.NONE, rs -> rs.getTimestamp( 1 ) ).orElse( null ), "the window is not restamped" );
    }

    /**
     * O5 step 1 end to end: changes the standby has not consumed when the active steps down reach the new active
     * through the promotion's own catch-up, which applies them in place rather than reloading the chunk indexes and
     * rebuilding the structural index. The standby is restarted with catch-up passes an hour apart, so its boot-time
     * pass is the last before the promotion and the writes below reach it only through the promotion.
     */
    @Test
    @Order( 9 )
    void aPromotionRightAfterAWriteServesItWithoutRepeatingTheStandbysReload() throws Exception {
        final String active = awaitActive();             // test 8 leaves the other node down
        final String standby = other( active );
        if ( ha.isAlive( standby ) ) {
            ha.term( standby );
            ha.awaitExit( standby, Duration.ofSeconds( 60 ) );
        }
        final long bootLog = ha.logSize( standby );
        ha.start( standby, Map.of( "wikantik.ha.standby.refreshSeconds", "3600" ) );
        awaitStandby( standby );
        awaitLog( standby, bootLog, "Structural index rebuilt: " );
        awaitLog( standby, bootLog, "Standby catch-up: chunk indexes reloaded (dense still owed: false, "
                + "BM25 still owed: false)" );

        final String word = "hapromo" + letters( 10 );
        final String cluster = "ha-promo-" + letters( 6 );
        final String canonicalId = "01J" + crockford( 23 );
        final long standbyLog = ha.logSize( standby );
        final HttpResponse< String > page = ha.send( active, "PUT", "/api/pages/HaPromoPage", GSON.toJson( Map.of(
                "content", "---\ncanonical_id: " + canonicalId + "\ncluster: " + cluster
                        + "\nsummary: The page the lease-mode IT saves just before a step-down\n---\n"
                        + "# Ha promo\n\nThe word " + word + " marks this page.\n",
                "changeNote", "LeaseFailoverIT" ) ) );
        assertEquals( 200, page.statusCode(), "save HaPromoPage on " + active + ": " + page.body() );
        final HttpResponse< String > hub = ha.send( active, "PUT", "/api/pages/HaPromoHub", GSON.toJson( Map.of(
                "content", "---\ntype: hub\ncluster: " + cluster + "\nsummary: The hub of the IT's promotion cluster\n"
                        + "---\n# Ha promo hub\n\nSee [HaPromoPage]().\n",
                "changeNote", "LeaseFailoverIT" ) ) );
        assertEquals( 200, hub.statusCode(), "save HaPromoHub on " + active + ": " + hub.body() );
        awaitWithin( CATCH_UP, () -> chunksOf( "HaPromoPage" ) > 0, "HaPromoPage's chunks written on " + active );

        final HttpResponse< String > step = ha.post( active, "/admin/ha/step-down" );
        assertEquals( 202, step.statusCode(), "step-down on " + active + ": " + step.body() );
        awaitReady( standby );

        final HttpResponse< String > search = ha.get( standby, "/api/search?q=" + word );
        assertEquals( 200, search.statusCode(), "search on " + standby + ": " + search.body() );
        assertTrue( search.body().contains( "HaPromoPage" ), "search for " + word + " finds HaPromoPage: " + search.body() );
        final HttpResponse< String > bundle = ha.get( standby, "/api/bundle?q=" + word );
        assertEquals( 200, bundle.statusCode(), "bundle on " + standby + ": " + bundle.body() );
        assertTrue( bundle.body().contains( "HaPromoPage" ),
                "the chunk-backed bundle for " + word + " cites HaPromoPage: " + bundle.body() );
        final HttpResponse< String > clusters = ha.get( standby, "/api/structure/clusters" );
        assertEquals( 200, clusters.statusCode(), "clusters on " + standby + ": " + clusters.body() );
        assertTrue( clusters.body().contains( "\"" + cluster + "\"" ), "the " + cluster + " cluster is listed: "
                + clusters.body() );
        final HttpResponse< String > byId = ha.get( standby, "/api/pages/by-id/" + canonicalId );
        assertEquals( 200, byId.statusCode(), "canonical id " + canonicalId + " on " + standby + ": " + byId.body() );
        assertTrue( byId.body().contains( "\"HaPromoPage\"" ), "it resolves to HaPromoPage: " + byId.body() );

        // ... and it got there by the new path, not by repeating the reload and the rebuild.
        final String promotion = ha.logSince( standby, standbyLog );
        assertTrue( count( promotion, "Promotion: the BM25 chunk index is current after applying (\\d+) changed chunk" ) > 0,
                "the promotion applied the new chunks to BM25 in place:\n" + promotion );
        assertTrue( count( promotion, "Promotion: the structural index is current after re-indexing (\\d+) page" ) > 0,
                "the promotion re-indexed the new pages in place:\n" + promotion );
        assertTrue( promotion.contains( "Structural index persisted from the vouched projection" ),
                "the deferred persist wrote from the projection:\n" + promotion );
        assertTrue( !promotion.contains( "Promotion: reloading the BM25 chunk index in full" ),
                "BM25 was not reloaded in full:\n" + promotion );

        ha.awaitExit( active, Duration.ofSeconds( 60 ) );
        ha.start( active );
        awaitStandby( active );
    }

    /** The number the first match of {@code regex} captured, or -1 when the log has no match. */
    private static int count( final String log, final String regex ) {
        final java.util.regex.Matcher m = java.util.regex.Pattern.compile( regex ).matcher( log );
        return m.find() ? Integer.parseInt( m.group( 1 ) ) : -1;
    }

    /** Waits until the node's log, from {@code offset} on, contains {@code text}. */
    private static void awaitLog( final String node, final long offset, final String text ) throws InterruptedException {
        awaitWithin( PATIENCE, () -> {
            try {
                return ha.logSince( node, offset ).contains( text );
            } catch ( final java.io.IOException e ) {
                throw new java.io.UncheckedIOException( "cannot read " + node + "'s log", e );
            }
        }, node + "'s log to show \"" + text + "\"" );
    }

    /** A test-fixture read: the chunk rows the active wrote for {@code page}. */
    private static int chunksOf( final String page ) {
        try {
            return db().queryOne( "SELECT count(*) FROM kg_content_chunks WHERE page_name = ?",
                    ps -> ps.setString( 1, page ), rs -> rs.getInt( 1 ) ).orElse( 0 );
        } catch ( final java.sql.SQLException e ) {
            throw new IllegalStateException( "cannot count the chunks of " + page + ": " + e.getMessage(), e );
        }
    }

    /** Random Crockford base-32 characters, as a ULID's tail. */
    private static String crockford( final int n ) {
        final String alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        final Random r = new Random();
        final StringBuilder sb = new StringBuilder( n );
        for ( int i = 0; i < n; i++ ) {
            sb.append( alphabet.charAt( r.nextInt( alphabet.length() ) ) );
        }
        return sb.toString();
    }

    /** {@code docker restart} of the IT's Postgres container, then waits until it answers again. */
    private static void restartPostgres() throws Exception {
        final String container = System.getProperty( "it.db.container" );
        assertNotNull( container, "it.db.container is set by the module's failsafe configuration" );
        final Process p = new ProcessBuilder( "docker", "restart", container ).redirectErrorStream( true )
                .redirectOutput( ProcessBuilder.Redirect.DISCARD ).start();
        assertTrue( p.waitFor( 90, java.util.concurrent.TimeUnit.SECONDS ), "docker restart " + container + " finished" );
        assertEquals( 0, p.exitValue(), "docker restart " + container );
        awaitWithin( Duration.ofSeconds( 60 ), () -> {
            try {
                return db().queryOne( "SELECT 1", SqlBinder.NONE, rs -> rs.getInt( 1 ) ).isPresent();
            } catch ( final java.sql.SQLException e ) {
                return false;
            }
        }, "Postgres answering after its restart" );
    }

    // ---- helpers ----

    /** {@code wikantik.ha.lease.seconds} from the cascade file both nodes load ({@code it.ha.cascade}). */
    private static Duration leaseFromCascade() {
        final String file = System.getProperty( "it.ha.cascade" );
        assertNotNull( file, "it.ha.cascade is set by the module's failsafe configuration" );
        final java.util.Properties p = new java.util.Properties();
        try ( java.io.Reader in = java.nio.file.Files.newBufferedReader( java.nio.file.Path.of( file ) ) ) {
            p.load( in );
        } catch ( final java.io.IOException e ) {
            throw new IllegalStateException( "cannot read " + file + ": " + e.getMessage(), e );
        }
        final String seconds = p.getProperty( "wikantik.ha.lease.seconds" );
        assertNotNull( seconds, "wikantik.ha.lease.seconds is set in " + file );
        return Duration.ofSeconds( Long.parseLong( seconds.trim() ) );
    }

    /** The node answering ready 200, waiting for one (up to {@link #PATIENCE}). */
    private static String awaitActive() throws InterruptedException {
        final String[] active = new String[ 1 ];
        awaitWithin( PATIENCE, () -> ( active[ 0 ] = ha.activeNode() ) != null, "one node active" );
        return active[ 0 ];
    }

    private static void savePage( final String node, final String name, final String body ) throws Exception {
        final HttpResponse< String > r = ha.send( node, "PUT", "/api/pages/" + name, GSON.toJson( Map.of(
                "content", "---\nsummary: A page the lease-mode IT saves while a standby is down\n---\n# " + name
                        + "\n\n" + body + "\n", "changeNote", "LeaseFailoverIT" ) ) );
        assertEquals( 200, r.statusCode(), "save " + name + " on " + node + ": " + r.body() );
    }

    /** {@code StandbyCatchUp.owe}'s INFO line, logged when a pass finds pages the active container changed. */
    private static final java.util.regex.Pattern CATCH_UP_LINE = java.util.regex.Pattern.compile(
            "Standby catch-up: (\\d+) page\\(s\\) changed, (\\d+) added, (\\d+) deleted" );
    /** Patience for the standby's catch-up: the refresh interval is 5 s, so this is many passes. */
    private static final Duration CATCH_UP = Duration.ofSeconds( 60 );

    /**
     * Waits until the standby's log, from {@code offset} on, shows its catch-up passes finding at least {@code pages}
     * pages changed or added in all. The pass that logs a diff goes on to re-process those pages under the catch-up's
     * lock, which a drain or a promotion's final pass waits for.
     */
    private static void awaitCatchUpSaw( final String standby, final long offset, final int pages )
            throws InterruptedException {
        final int[] seen = new int[ 1 ];
        try {
            awaitWithin( CATCH_UP, () -> {
                int total = 0;
                final java.util.regex.Matcher m;
                try {
                    m = CATCH_UP_LINE.matcher( ha.logSince( standby, offset ) );
                } catch ( final java.io.IOException e ) {
                    throw new java.io.UncheckedIOException( "cannot read " + standby + "'s log", e );
                }
                while ( m.find() ) {
                    total += Integer.parseInt( m.group( 1 ) ) + Integer.parseInt( m.group( 2 ) );
                }
                seen[ 0 ] = total;
                return total >= pages;
            }, standby + "'s catch-up to log " + pages + " changed or added pages" );
        } catch ( final AssertionError e ) {
            throw new AssertionError( e.getMessage() + "; it logged " + seen[ 0 ], e );
        }
    }

    /** Waits for one node active and the other standby; returns the active one. */
    private static String awaitPair() throws InterruptedException {
        final String[] active = new String[ 1 ];
        awaitWithin( PATIENCE, () -> {
            active[ 0 ] = ha.activeNode();
            return active[ 0 ] != null && isStandby( other( active[ 0 ] ) );
        }, "one node active and the other standby" );
        return active[ 0 ];
    }

    private static void awaitStandby( final String node ) throws InterruptedException {
        awaitWithin( PATIENCE, () -> isStandby( node ), node + " answers 503 standby" );
    }

    private static void awaitReady( final String node ) throws InterruptedException {
        awaitReady( node, System.nanoTime() );
    }

    /**
     * Waits (up to {@link #PATIENCE}) for the node to answer ready 200; returns the time since {@code t0}, also printed
     * so a run shows the margin under each bound.
     */
    private static Duration awaitReady( final String node, final long t0 ) throws InterruptedException {
        awaitWithin( PATIENCE, () -> ha.readyStatus( node ) == 200, node + " ready (200)" );
        final Duration took = Duration.ofNanos( System.nanoTime() - t0 );
        System.out.printf( "[ha] %s ready after %d ms%n", node, took.toMillis() );
        return took;
    }

    /** {@code /api/health/ready} answers 503 {@code {"role":"standby"}}. */
    private static boolean isStandby( final String node ) {
        try {
            final HttpResponse< String > r = ha.get( node, "/api/health/ready" );
            return r.statusCode() == 503 && "standby".equals( field( r.body(), "role" ) );
        } catch ( final java.io.IOException e ) {
            return false;
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The {@code lease} object of the node's {@code GET /admin/ha}. */
    private static JsonObject lease( final String node ) throws Exception {
        final HttpResponse< String > r = ha.get( node, "/admin/ha" );
        assertEquals( 200, r.statusCode(), "GET /admin/ha on " + node + ": " + r.body() );
        final JsonObject lease = JsonParser.parseString( r.body() ).getAsJsonObject().getAsJsonObject( "lease" );
        assertNotNull( lease, "lease object in " + r.body() );
        return lease;
    }

    private static String field( final String json, final String name ) {
        try {
            final JsonElement e = JsonParser.parseString( json ).getAsJsonObject().get( name );
            return e == null || e.isJsonNull() ? null : e.getAsString();
        } catch ( final RuntimeException e ) {
            return null;
        }
    }

    private static void awaitWithin( final Duration budget, final BooleanSupplier condition, final String what )
            throws InterruptedException {
        final long deadline = System.nanoTime() + budget.toNanos();
        while ( System.nanoTime() < deadline ) {
            if ( condition.getAsBoolean() ) {
                return;
            }
            Thread.sleep( 250 );
        }
        throw new AssertionError( "Timed out after " + budget.toSeconds() + " s waiting for " + what + "; ready: blue="
                + ha.readyStatus( BLUE ) + " green=" + ha.readyStatus( GREEN ) + "; logs in " + ha.log( BLUE ).getParent() );
    }

    private static String letters( final int n ) {
        final Random r = new Random();
        final StringBuilder sb = new StringBuilder( n );
        for ( int i = 0; i < n; i++ ) {
            sb.append( (char) ( 'a' + r.nextInt( 26 ) ) );
        }
        return sb.toString().toLowerCase( Locale.ROOT );
    }
}
