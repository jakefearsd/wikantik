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
package com.wikantik.tomcat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HaDrainListenerTest {

    private static final String PROP = "wikantik.ha.drainToken";
    private String savedToken;
    private HttpServer server;

    @BeforeEach
    void saveToken() {
        savedToken = System.getProperty( PROP );
        System.clearProperty( PROP );
    }

    @AfterEach
    void restore() {
        if ( savedToken == null ) {
            System.clearProperty( PROP );
        } else {
            System.setProperty( PROP, savedToken );
        }
        if ( server != null ) {
            server.stop( 0 );
        }
    }

    private static LifecycleEvent event( final String type ) {
        return new LifecycleEvent( new org.apache.catalina.core.StandardServer(), type, null );
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/health/drain";
    }

    @Test
    void beforeInitSetsATokenOnce() {
        final HaDrainListener l = new HaDrainListener();
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        final String first = System.getProperty( PROP );
        assertNotNull( first );
        assertTrue( first.matches( "[0-9a-f]{32}" ), first );
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        assertEquals( first, System.getProperty( PROP ) );
    }

    @Test
    void beforeInitKeepsAnOperatorSuppliedToken() {
        System.setProperty( PROP, "operator-chosen" );
        new HaDrainListener().lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        assertEquals( "operator-chosen", System.getProperty( PROP ) );
    }

    @Test
    void beforeStopPostsWithTheTokenAndWaits() throws Exception {
        final AtomicReference< String > header = new AtomicReference<>();
        final AtomicReference< String > method = new AtomicReference<>();
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/api/health/drain", ex -> {
            header.set( ex.getRequestHeaders().getFirst( "X-Wikantik-Drain-Token" ) );
            method.set( ex.getRequestMethod() );
            try {
                Thread.sleep( 300 );   // sleep kept: simulates a slow drain endpoint the listener must wait for
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
            }
            final byte[] body = "{\"drained\":true}".getBytes();
            ex.sendResponseHeaders( 200, body.length );
            ex.getResponseBody().write( body );
            ex.close();
        } );
        server.start();

        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( url() );
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        final long t0 = System.nanoTime();
        l.lifecycleEvent( event( Lifecycle.BEFORE_STOP_EVENT ) );
        final long ms = ( System.nanoTime() - t0 ) / 1_000_000;

        assertTrue( ms >= 300, "returned after " + ms + " ms" );
        assertEquals( "POST", method.get() );
        assertEquals( System.getProperty( PROP ), header.get() );
    }

    @Test
    void otherEventsDoNothing() throws Exception {
        final CountDownLatch hit = new CountDownLatch( 1 );
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/", ex -> {
            hit.countDown();
            ex.sendResponseHeaders( 200, -1 );
            ex.close();
        } );
        server.start();
        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( url() );
        l.lifecycleEvent( event( Lifecycle.AFTER_START_EVENT ) );
        l.lifecycleEvent( event( Lifecycle.AFTER_STOP_EVENT ) );
        assertFalse( hit.await( 200, java.util.concurrent.TimeUnit.MILLISECONDS ) );
        assertEquals( null, System.getProperty( PROP ) );
    }

    @Test
    void unreachableWebappNeverThrows() throws Exception {
        final int closedPort;
        try ( ServerSocket s = new ServerSocket( 0, 1, InetAddress.getLoopbackAddress() ) ) {
            closedPort = s.getLocalPort();
        }
        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( "http://127.0.0.1:" + closedPort + "/api/health/drain" );
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        l.lifecycleEvent( event( Lifecycle.BEFORE_STOP_EVENT ) );
    }

    @Test
    void malformedUrlNeverThrows() {
        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( "not a url" );
        l.lifecycleEvent( event( Lifecycle.BEFORE_STOP_EVENT ) );
    }

    @Test
    void timeoutIsHonoured() throws Exception {
        final CountDownLatch release = new CountDownLatch( 1 );
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/api/health/drain", ex -> {
            try {
                release.await( 10, java.util.concurrent.TimeUnit.SECONDS );
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        } );
        server.start();
        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( url() );
        l.setTimeoutSeconds( 1 );
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        final long t0 = System.nanoTime();
        l.lifecycleEvent( event( Lifecycle.BEFORE_STOP_EVENT ) );
        final long ms = ( System.nanoTime() - t0 ) / 1_000_000;
        release.countDown();
        assertTrue( ms < 2000, "returned after " + ms + " ms" );
    }

    @Test
    void defaultsMatchTheComposeBudget() {
        final HaDrainListener l = new HaDrainListener();
        assertEquals( "http://127.0.0.1:8080/api/health/drain", l.getDrainUrl() );
        assertEquals( 25, l.getTimeoutSeconds() );
    }

    /** Captures juli log records for HaDrainListener. */
    private static java.util.List< java.util.logging.LogRecord > capture( final Runnable r ) {
        final java.util.logging.Logger logger = java.util.logging.Logger.getLogger( HaDrainListener.class.getName() );
        final java.util.List< java.util.logging.LogRecord > records = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.logging.Handler h = new java.util.logging.Handler() {
            @Override public void publish( final java.util.logging.LogRecord rec ) { records.add( rec ); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        final java.util.logging.Level old = logger.getLevel();
        logger.setLevel( java.util.logging.Level.ALL );
        logger.addHandler( h );
        try {
            r.run();
        } finally {
            logger.removeHandler( h );
            logger.setLevel( old );
        }
        return records;
    }

    @Test
    void longResponseBodyIsTruncatedInTheLog() throws Exception {
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/api/health/drain", ex -> {
            final byte[] body = "x".repeat( 5000 ).getBytes();
            ex.sendResponseHeaders( 200, body.length );
            ex.getResponseBody().write( body );
            ex.close();
        } );
        server.start();
        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( url() );
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        final var records = capture( () -> l.lifecycleEvent( event( Lifecycle.BEFORE_STOP_EVENT ) ) );
        assertTrue( records.stream().anyMatch( r -> r.getMessage().contains( "answered HTTP 200" ) ), "no answer logged" );
        assertTrue( records.stream().allMatch( r -> r.getMessage().length() < 400 ),
                "log line not truncated" );
    }

    @Test
    void nonPositiveTimeoutIsClampedWithAWarning() throws Exception {
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/api/health/drain", ex -> {
            ex.sendResponseHeaders( 200, -1 );
            ex.close();
        } );
        server.start();
        final HaDrainListener l = new HaDrainListener();
        l.setDrainUrl( url() );
        l.setTimeoutSeconds( 0 );
        l.lifecycleEvent( event( Lifecycle.BEFORE_INIT_EVENT ) );
        final var records = capture( () -> l.lifecycleEvent( event( Lifecycle.BEFORE_STOP_EVENT ) ) );
        assertTrue( records.stream().anyMatch( r -> r.getLevel() == java.util.logging.Level.WARNING
                && r.getMessage().contains( "timeoutSeconds" ) ), "no clamp warning" );
    }
}
