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

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Two Wikantik nodes in lease mode, {@code blue} and {@code green}, on one database and one page folder. Each is its own
 * process, started in the foreground by {@code bin/wikantik-run.sh} as the container image starts it, so the test can
 * SIGKILL, SIGTERM and restart it the way compose would.
 *
 * <p>Both run the module's exploded WAR. Each has its own folder {@code target/ha/<node>}: {@code conf/} (the settings
 * folder, first on the class path), {@code work/} and {@code logs/}. The engine reads {@code it-ha-cascade.properties}
 * and a per-node cascade file (the shared {@code target/ha/pages}, the node's own work folder); the ha keys come as
 * {@code -D} flags. Output goes to {@code target/ha/<node>.log}, appended across restarts.
 */
public final class TwoNodeHarness implements AutoCloseable {

    public static final String BLUE = "blue";
    public static final String GREEN = "green";
    public static final List< String > NODES = List.of( BLUE, GREEN );

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds( 10 );

    private final Path dir;
    private final Path runScript;
    private final Path webapp;
    private final Path cascade;
    private final Map< String, Integer > ports;
    private final String authorization;
    private final Map< String, Process > processes = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 2 ) )
            .followRedirects( HttpClient.Redirect.NEVER ).build();
    private final Thread reaper = new Thread( this::killAll, "ha-harness-reaper" );

    private TwoNodeHarness( final Path dir, final Path runScript, final Path webapp, final Path cascade,
                            final Map< String, Integer > ports,
                            final String user, final String password ) {
        this.dir = dir;
        this.runScript = runScript;
        this.webapp = webapp;
        this.cascade = cascade;
        this.ports = ports;
        this.authorization = "Basic " + Base64.getEncoder()
                .encodeToString( ( user + ":" + password ).getBytes( StandardCharsets.UTF_8 ) );
    }

    /** Builds both nodes' folders from the module's failsafe system properties; starts nothing. */
    public static TwoNodeHarness fromSystemProperties() throws IOException {
        final Path dir = path( "it.ha.dir" );
        final Path webapp = path( "it.ha.webapp" );
        if ( !Files.isDirectory( webapp.resolve( "WEB-INF/lib" ) ) ) {
            throw new IllegalStateException( "No exploded WAR at " + webapp );
        }
        final TwoNodeHarness h = new TwoNodeHarness( dir, path( "it.ha.run" ), webapp, path( "it.ha.cascade" ),
                Map.of( BLUE, Integer.parseInt( required( "it.ha.blue.port" ) ),
                        GREEN, Integer.parseInt( required( "it.ha.green.port" ) ) ),
                required( "it-wikantik.login.janne.username" ), required( "it-wikantik.login.janne.password" ) );
        Files.createDirectories( dir.resolve( "pages" ) );
        for ( final String node : NODES ) {
            h.prepareBase( node );
        }
        Runtime.getRuntime().addShutdownHook( h.reaper );
        return h;
    }

    public int port( final String node ) {
        return ports.get( node );
    }

    public static String other( final String node ) {
        return BLUE.equals( node ) ? GREEN : BLUE;
    }

    /** Runs the node in the foreground, on its own port and settings folder. */
    public void start( final String node ) throws IOException {
        start( node, Map.of() );
    }

    /**
     * As {@link #start(String)}, with engine properties for this start only, passed as {@code -D} flags (a
     * {@code wikantik.*} system property overrides the cascade files).
     */
    public synchronized void start( final String node, final Map< String, String > properties ) throws IOException {
        final Process running = processes.get( node );
        if ( running != null && running.isAlive() ) {
            throw new IllegalStateException( node + " is already running (pid " + running.pid() + ")" );
        }
        final Path base = base( node );
        final List< String > command = new ArrayList<>( List.of( "bash", runScript.toString(), webapp.toString(),
                base.resolve( "conf" ).toString(), "-Dwikantik.it.run=" + base, "-Dserver.port=" + port( node ),
                "-Dwikantik.custom.cascade.1=" + cascade, "-Dwikantik.custom.cascade.2=" + base.resolve( "node.properties" ),
                "-Dwikantik.ha.mode=lease", "-Dwikantik.ha.holderId=" + node,
                "-Dwikantik.ha.probeUrl=http://127.0.0.1:" + port( node ) + "/api/health",
                "-Dwikantik.proxy.remoteIpHeader=X-Forwarded-For" ) );
        properties.forEach( ( key, value ) -> command.add( "-D" + key + "=" + value ) );
        final ProcessBuilder pb = new ProcessBuilder( command );
        final Map< String, String > env = pb.environment();
        // An ambient wikantik_* variable would become an engine property of both nodes, and java options would change them.
        env.keySet().removeIf( k -> k.toLowerCase( Locale.ROOT ).startsWith( "wikantik" ) );
        env.remove( "CATALINA_OPTS" );
        env.put( "JAVA_OPTS", "-Djava.awt.headless=true -Xmx1g -XX:+EnableDynamicAgentLoading"
                + " -Duser.language=en -Duser.region=US" );
        env.put( "JAVA_HOME", System.getProperty( "java.home" ) );
        env.put( "POSTGRES_HOST", "localhost" );
        env.put( "POSTGRES_PORT", required( "it.db.port" ) );
        env.put( "POSTGRES_DB", required( "it.db.name" ) );
        env.put( "POSTGRES_USER", required( "it.db.user" ) );
        env.put( "POSTGRES_PASSWORD", required( "it.db.password" ) );
        env.put( "POSTGRES_POOL_MAX_TOTAL", "10" );
        env.put( "POSTGRES_POOL_MAX_IDLE", "5" );
        pb.redirectErrorStream( true );
        pb.redirectOutput( ProcessBuilder.Redirect.appendTo( log( node ).toFile() ) );
        try ( OutputStream out = Files.newOutputStream( log( node ), java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND ) ) {
            out.write( ( System.lineSeparator() + "===== ha harness: start " + node + " at " + java.time.Instant.now()
                    + " =====" + System.lineSeparator() ).getBytes( StandardCharsets.UTF_8 ) );
        }
        processes.put( node, pb.start() );
    }

    /** SIGKILL ({@code destroyForcibly}); returns once the process is gone, so its port is free again. */
    public void kill( final String node ) throws InterruptedException {
        final Process p = process( node );
        p.destroyForcibly();
        if ( !p.waitFor( 30, TimeUnit.SECONDS ) ) {
            throw new IllegalStateException( node + " did not die within 30 s of SIGKILL" );
        }
    }

    /** SIGTERM ({@code destroy}): the node hands over, then stops. Does not wait. */
    public void term( final String node ) {
        process( node ).destroy();
    }

    /** Waits for the node's process to exit and returns its exit code. */
    public int awaitExit( final String node, final Duration timeout ) throws InterruptedException {
        final Process p = process( node );
        if ( !p.waitFor( timeout.toMillis(), TimeUnit.MILLISECONDS ) ) {
            throw new AssertionError( node + " did not exit within " + timeout.toSeconds() + " s" );
        }
        return p.exitValue();
    }

    public boolean isAlive( final String node ) {
        final Process p = processes.get( node );
        return p != null && p.isAlive();
    }

    /** The node whose {@code /api/health/ready} answers 200, or {@code null} when neither does. */
    public String activeNode() {
        for ( final String node : NODES ) {
            if ( readyStatus( node ) == 200 ) {
                return node;
            }
        }
        return null;
    }

    /** {@code /api/health/ready}'s status, or -1 when the node does not answer (not started, booting, dead). */
    public int readyStatus( final String node ) {
        try {
            return get( node, "/api/health/ready" ).statusCode();
        } catch ( final IOException e ) {
            return -1;
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    public HttpResponse< String > get( final String node, final String path ) throws IOException, InterruptedException {
        return send( node, "GET", path, null );
    }

    public HttpResponse< String > post( final String node, final String path ) throws IOException, InterruptedException {
        return send( node, "POST", path, null );
    }

    /** One request with admin basic auth; a non-null body is sent as JSON. */
    public HttpResponse< String > send( final String node, final String method, final String path, final String json )
            throws IOException, InterruptedException {
        final HttpRequest.Builder b = HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + port( node ) + path ) )
                .timeout( REQUEST_TIMEOUT ).header( "Authorization", authorization ).header( "Accept", "application/json" )
                .method( method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString( json ) );
        if ( json != null ) {
            b.header( "Content-Type", "application/json" );
        }
        return http.send( b.build(), HttpResponse.BodyHandlers.ofString() );
    }

    public Path log( final String node ) {
        return dir.resolve( node + ".log" );
    }

    /** The node's log from byte {@code offset} on (see {@link #logSize}). */
    public String logSince( final String node, final long offset ) throws IOException {
        final byte[] all = Files.readAllBytes( log( node ) );
        final int from = (int) Math.min( offset, all.length );
        return new String( all, from, all.length - from, StandardCharsets.UTF_8 );
    }

    public long logSize( final String node ) throws IOException {
        return Files.exists( log( node ) ) ? Files.size( log( node ) ) : 0L;
    }

    @Override
    public void close() {
        killAll();
        try {
            Runtime.getRuntime().removeShutdownHook( reaper );
        } catch ( final IllegalStateException e ) {
            // The JVM is already shutting down and the hook is running or has run: nothing left to remove.
            System.err.println( "ha harness: shutdown hook not removed: " + e.getMessage() );
        }
    }

    private void killAll() {
        for ( final Map.Entry< String, Process > e : processes.entrySet() ) {
            final Process p = e.getValue();
            if ( p.isAlive() ) {
                p.destroyForcibly();
                try {
                    p.waitFor( 30, TimeUnit.SECONDS );
                } catch ( final InterruptedException ie ) {
                    Thread.currentThread().interrupt();
                    System.err.println( "ha harness: interrupted while killing " + e.getKey() );
                    return;
                }
            }
        }
    }

    private Process process( final String node ) {
        final Process p = processes.get( node );
        if ( p == null ) {
            throw new IllegalStateException( node + " was never started" );
        }
        return p;
    }

    private Path base( final String node ) {
        return dir.resolve( node );
    }

    private void prepareBase( final String node ) throws IOException {
        final Path base = base( node );
        for ( final String sub : List.of( "conf", "logs", "work" ) ) {
            Files.createDirectories( base.resolve( sub ) );
        }
        // The operator's settings file: unlike the other modules, and like production, the MCP endpoints need a key.
        Files.writeString( base.resolve( "conf/wikantik-mcp.properties" ), "mcp.access.allowUnrestricted = false\n" );

        final Properties p = new Properties();
        p.setProperty( "wikantik.fileSystemProvider.pageDir", dir.resolve( "pages" ).toString() );
        p.setProperty( "wikantik.basicAttachmentProvider.storageDir", dir.resolve( "pages/attachments" ).toString() );
        p.setProperty( "wikantik.workDir", base.resolve( "work" ).toString() );
        p.setProperty( "appender.rolling.fileName", base.resolve( "logs/wikantik.log" ).toString() );
        p.setProperty( "appender.rolling.filePattern", base.resolve( "logs/wikantik-%d{MM-dd-yy-HH-mm-ss}-%i.log.gz" ).toString() );
        p.setProperty( "appender.security.fileName", base.resolve( "logs/security.log" ).toString() );
        p.setProperty( "appender.security.filePattern", base.resolve( "logs/security-%i.log.gz" ).toString() );
        try ( OutputStream out = Files.newOutputStream( base.resolve( "node.properties" ) ) ) {
            p.store( out, "ha harness: " + node + "'s own folders (wikantik.custom.cascade.2)" );
        }
    }

    private static Path path( final String property ) {
        return Path.of( required( property ) ).toAbsolutePath().normalize();
    }

    private static String required( final String property ) {
        final String value = System.getProperty( property );
        if ( value == null || value.isBlank() ) {
            throw new IllegalStateException( "System property " + property + " is not set (see the module pom)" );
        }
        return value;
    }
}
