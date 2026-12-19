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
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Two Wikantik nodes in lease mode, {@code blue} and {@code green}, on one database and one page folder: each its own
 * Tomcat ({@code CATALINA_BASE} under {@code target/ha/<node>}) over the Tomcat home the build installs, run in the
 * foreground with {@code catalina.sh run} so the test can SIGKILL, SIGTERM and restart it the way compose would.
 *
 * <p>Each base holds Tomcat's {@code conf/} with the container image's files over it ({@code docker/config/server.xml}
 * with the node's port and the drain listener pointed at it, {@code docker/config/catalina.properties} and the
 * {@code Tomcat-context.xml.template} the image installs as {@code context.xml}), {@code lib/} (the Postgres driver and the drain listener),
 * {@code webapps/ROOT} (the exploded IT WAR) and {@code conf/Catalina/localhost/ROOT.xml} (the IT database pool). The
 * engine reads {@code it-ha-cascade.properties} and a per-node cascade file (the shared {@code target/ha/pages}, its
 * own {@code target/ha/<node>/work}); the ha keys come as {@code -D} flags. Output goes to {@code target/ha/<node>.log},
 * appended across restarts.
 */
public final class TwoNodeHarness implements AutoCloseable {

    public static final String BLUE = "blue";
    public static final String GREEN = "green";
    public static final List< String > NODES = List.of( BLUE, GREEN );

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds( 10 );

    private final Path dir;
    private final Path catalinaHome;
    private final Path cascade;
    private final Map< String, Integer > ports;
    private final String authorization;
    private final Map< String, Process > processes = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 2 ) )
            .followRedirects( HttpClient.Redirect.NEVER ).build();
    private final Thread reaper = new Thread( this::killAll, "ha-harness-reaper" );

    private TwoNodeHarness( final Path dir, final Path catalinaHome, final Path cascade, final Map< String, Integer > ports,
                            final String user, final String password ) {
        this.dir = dir;
        this.catalinaHome = catalinaHome;
        this.cascade = cascade;
        this.ports = ports;
        this.authorization = "Basic " + Base64.getEncoder()
                .encodeToString( ( user + ":" + password ).getBytes( StandardCharsets.UTF_8 ) );
    }

    /** Builds both {@code CATALINA_BASE} folders from the module's failsafe system properties; starts nothing. */
    public static TwoNodeHarness fromSystemProperties() throws IOException {
        final Path dir = path( "it.ha.dir" );
        final Path home = path( "it.ha.catalina.home" );
        if ( !Files.isRegularFile( home.resolve( "bin/catalina.sh" ) ) ) {
            throw new IllegalStateException( "No Tomcat installed at " + home + " (the cargo tomcat-install execution)" );
        }
        final TwoNodeHarness h = new TwoNodeHarness( dir, home, path( "it.ha.cascade" ),
                Map.of( BLUE, Integer.parseInt( required( "it.ha.blue.port" ) ),
                        GREEN, Integer.parseInt( required( "it.ha.green.port" ) ) ),
                required( "it-wikantik.login.janne.username" ), required( "it-wikantik.login.janne.password" ) );
        Files.createDirectories( dir.resolve( "pages" ) );
        final String serverXml = Files.readString( path( "it.ha.server.xml" ) );
        for ( final String node : NODES ) {
            h.prepareBase( node, serverXml, path( "it.ha.lib" ), path( "it.ha.webapp" ) );
            final Path conf = h.base( node ).resolve( "conf" );
            Files.copy( path( "it.ha.catalina.properties" ), conf.resolve( "catalina.properties" ),
                    StandardCopyOption.REPLACE_EXISTING );
            Files.copy( path( "it.ha.context.xml" ), conf.resolve( "context.xml" ), StandardCopyOption.REPLACE_EXISTING );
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

    /** Runs {@code catalina.sh run} for the node in the foreground with its own {@code CATALINA_BASE}. */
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
        final ProcessBuilder pb = new ProcessBuilder( "bash", catalinaHome.resolve( "bin/catalina.sh" ).toString(), "run" );
        final Map< String, String > env = pb.environment();
        // An ambient wikantik_* variable would become an engine property of both nodes; JAVA_OPTS and a PID file would
        // change how Tomcat starts.
        env.keySet().removeIf( k -> k.toLowerCase( Locale.ROOT ).startsWith( "wikantik" ) );
        env.remove( "JAVA_OPTS" );
        env.remove( "CATALINA_PID" );
        env.put( "JAVA_HOME", System.getProperty( "java.home" ) );
        env.put( "CATALINA_HOME", catalinaHome.toString() );
        env.put( "CATALINA_BASE", base.toString() );
        env.put( "CATALINA_OPTS", String.join( " ",
                "-Djava.awt.headless=true", "-Xmx1g", "-XX:+EnableDynamicAgentLoading",
                "--add-modules=jdk.incubator.vector", "-Duser.language=en", "-Duser.region=US",
                "-Dwikantik.custom.cascade.1=" + cascade, "-Dwikantik.custom.cascade.2=" + base.resolve( "node.properties" ),
                "-Dwikantik.ha.mode=lease", "-Dwikantik.ha.holderId=" + node,
                "-Dwikantik.ha.probeUrl=http://127.0.0.1:" + port( node ) + "/api/health" )
                + properties.entrySet().stream().map( e -> " -D" + e.getKey() + "=" + e.getValue() )
                        .collect( java.util.stream.Collectors.joining() ) );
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

    /** SIGTERM ({@code destroy}): Tomcat stops, and the drain listener hands over first. Does not wait. */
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

    private void prepareBase( final String node, final String serverXmlTemplate, final Path lib, final Path webapp )
            throws IOException {
        final Path base = base( node );
        for ( final String sub : List.of( "conf/Catalina/localhost", "lib", "logs", "temp", "webapps", "work" ) ) {
            Files.createDirectories( base.resolve( sub ) );
        }
        try ( Stream< Path > conf = Files.list( catalinaHome.resolve( "conf" ) ) ) {
            for ( final Path f : conf.filter( Files::isRegularFile ).toList() ) {
                Files.copy( f, base.resolve( "conf" ).resolve( f.getFileName() ), StandardCopyOption.REPLACE_EXISTING );
            }
        }
        Files.writeString( base.resolve( "conf/server.xml" ), serverXml( serverXmlTemplate, port( node ) ) );
        try ( Stream< Path > jars = Files.list( lib ) ) {
            for ( final Path jar : jars.filter( p -> p.toString().endsWith( ".jar" ) ).toList() ) {
                Files.copy( jar, base.resolve( "lib" ).resolve( jar.getFileName() ), StandardCopyOption.REPLACE_EXISTING );
            }
        }
        copyTree( webapp, base.resolve( "webapps/ROOT" ) );
        Files.writeString( base.resolve( "conf/Catalina/localhost/ROOT.xml" ), contextXml() );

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

    /** The container image's server.xml with the node's port; fails if the file no longer has the expected shape. */
    static String serverXml( final String template, final int port ) {
        return replaceOnce( replaceOnce( replaceOnce( template,
                "port=\"8080\"", "port=\"" + port + "\"" ),
                "http://127.0.0.1:8080/api/health/drain", "http://127.0.0.1:" + port + "/api/health/drain" ),
                "${wikantik.proxy.remoteIpHeader}", "X-Forwarded-For" );
    }

    private static String replaceOnce( final String text, final String from, final String to ) {
        final int at = text.indexOf( from );
        if ( at < 0 || text.indexOf( from, at + 1 ) >= 0 ) {
            throw new IllegalStateException( "docker/config/server.xml must contain exactly one " + from );
        }
        return text.replace( from, to );
    }

    private static String contextXml() {
        final String url = "jdbc:postgresql://localhost:" + required( "it.db.port" ) + "/" + required( "it.db.name" );
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Context>
                  <Resource name="jdbc/WikiDatabase" auth="Container" type="javax.sql.DataSource"
                            factory="org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory"
                            driverClassName="org.postgresql.Driver" url="%s" username="%s" password="%s"
                            maxTotal="10" maxIdle="5" maxWaitMillis="5000"/>
                </Context>
                """.formatted( xml( url ), xml( required( "it.db.user" ) ), xml( required( "it.db.password" ) ) );
    }

    private static String xml( final String s ) {
        return s.replace( "&", "&amp;" ).replace( "\"", "&quot;" ).replace( "<", "&lt;" ).replace( ">", "&gt;" );
    }

    private static void copyTree( final Path from, final Path to ) throws IOException {
        if ( !Files.isRegularFile( from.resolve( "WEB-INF/web.xml" ) ) ) {
            throw new IllegalStateException( "No exploded WAR at " + from );
        }
        try ( Stream< Path > all = Files.walk( from ) ) {
            for ( final Path src : all.toList() ) {
                final Path dst = to.resolve( from.relativize( src ).toString() );
                if ( Files.isDirectory( src ) ) {
                    Files.createDirectories( dst );
                } else {
                    Files.copy( src, dst, StandardCopyOption.REPLACE_EXISTING );
                }
            }
        }
    }

    private static Path path( final String property ) {
        final String value = required( property );
        if ( value.chars().anyMatch( Character::isWhitespace ) ) {
            // catalina.sh evaluates CATALINA_OPTS word by word
            throw new IllegalStateException( property + " must not contain whitespace: " + value );
        }
        return Path.of( value ).toAbsolutePath().normalize();
    }

    private static String required( final String property ) {
        final String value = System.getProperty( property );
        if ( value == null || value.isBlank() ) {
            throw new IllegalStateException( "System property " + property + " is not set (see the module pom)" );
        }
        return value;
    }
}
