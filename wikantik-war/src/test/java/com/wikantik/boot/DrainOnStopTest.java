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
package com.wikantik.boot;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.wikantik.observability.HaDrainServlet;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrainOnStopTest {

    private static final String TOKEN = HaDrainServlet.TOKEN_PROPERTY;

    private final List< LogEvent > logged = new CopyOnWriteArrayList<>();
    private final AbstractAppender appender = new AbstractAppender( "drain-test", null, null, true, Property.EMPTY_ARRAY ) {
        @Override
        public void append( final LogEvent event ) {
            logged.add( event.toImmutable() );
        }
    };
    private String savedToken;
    private HttpServer server;

    @BeforeEach
    void prepare() {
        savedToken = System.clearProperty( TOKEN );
        appender.start();
        logger().addAppender( appender );
    }

    @AfterEach
    void restore() {
        logger().removeAppender( appender );
        if ( savedToken == null ) {
            System.clearProperty( TOKEN );
        } else {
            System.setProperty( TOKEN, savedToken );
        }
        if ( server != null ) {
            server.stop( 0 );
        }
    }

    private static Logger logger() {
        return ( Logger ) LogManager.getLogger( DrainOnStop.class );
    }

    private URI serve( final HttpHandler handler ) throws Exception {
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/api/health/drain", handler );
        server.start();
        return URI.create( "http://127.0.0.1:" + server.getAddress().getPort() + "/api/health/drain" );
    }

    private static DrainOnStop drain( final URI endpoint, final Duration limit ) {
        return new DrainOnStop( () -> endpoint, limit );
    }

    private static long stopped( final DrainOnStop drain ) {
        drain.start();
        final long t0 = System.nanoTime();
        drain.stop();
        return Duration.ofNanos( System.nanoTime() - t0 ).toMillis();
    }

    private boolean warned( final String text ) {
        return logged.stream().anyMatch( e -> e.getLevel() == Level.WARN && e.getMessage().getFormattedMessage().contains( text ) );
    }

    @Test
    void aRandomTokenIsSetOnceUnlessTheOperatorChoseOne() {
        drain( null, Duration.ofSeconds( 1 ) );
        final String first = System.getProperty( TOKEN );
        assertTrue( first.matches( "[0-9a-f]{32}" ), first );
        drain( null, Duration.ofSeconds( 1 ) );
        assertEquals( first, System.getProperty( TOKEN ) );

        System.setProperty( TOKEN, "operator-chosen" );
        drain( null, Duration.ofSeconds( 1 ) );
        assertEquals( "operator-chosen", System.getProperty( TOKEN ) );
    }

    @Test
    void stoppingPostsTheTokenAndWaitsForTheAnswer() throws Exception {
        final AtomicReference< String > seen = new AtomicReference<>();
        final DrainOnStop drain = drain( serve( exchange -> {
            seen.set( exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst( HaDrainServlet.TOKEN_HEADER ) );
            pause( 300 );
            exchange.sendResponseHeaders( 200, -1 );
            exchange.close();
        } ), Duration.ofSeconds( 10 ) );

        final long ms = stopped( drain );

        assertTrue( ms >= 300, "returned after " + ms + " ms" );
        assertEquals( "POST " + System.getProperty( TOKEN ), seen.get() );
        assertFalse( drain.isRunning() );
    }

    private static void pause( final long ms ) {
        try {
            Thread.sleep( ms );   // sleep kept: a slow drain endpoint that the stop must wait for
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
        }
    }

    /** Spring stops only what is running, and it starts this last, after the connector. */
    @Test
    void itIsStoppedFirstAndOnlyOnceTheServerIsReady() {
        final DrainOnStop drain = drain( null, Duration.ofSeconds( 1 ) );
        assertFalse( drain.isRunning() );
        assertEquals( Integer.MAX_VALUE, drain.getPhase() );
        drain.start();
        assertTrue( drain.isRunning() );
    }

    @Test
    void anUnreachableServerIsAWarningWithoutTheToken() throws Exception {
        final int closed;
        try ( ServerSocket s = new ServerSocket( 0, 1, InetAddress.getLoopbackAddress() ) ) {
            closed = s.getLocalPort();
        }
        stopped( drain( URI.create( "http://127.0.0.1:" + closed + "/api/health/drain" ), Duration.ofSeconds( 5 ) ) );
        assertTrue( warned( "failed" ), logged.toString() );
        assertFalse( logged.toString().contains( System.getProperty( TOKEN ) ) );
    }

    @Test
    void aFailureToNameTheEndpointDoesNotBreakTheStop() {
        final DrainOnStop drain = new DrainOnStop( () -> {
            throw new IllegalStateException( "no web server" );
        }, Duration.ofSeconds( 1 ) );
        stopped( drain );
        assertTrue( warned( "no web server" ), logged.toString() );
    }

    @Test
    void theWaitIsLimited() throws Exception {
        final CountDownLatch release = new CountDownLatch( 1 );
        final URI endpoint = serve( exchange -> {
            try {
                release.await( 10, TimeUnit.SECONDS );
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        } );
        final long ms = stopped( drain( endpoint, Duration.ofSeconds( 1 ) ) );
        release.countDown();
        assertTrue( ms < 2000, "returned after " + ms + " ms" );
        assertTrue( warned( "failed" ), logged.toString() );
    }

    @Test
    void aLongAnswerIsShortenedInTheLog() throws Exception {
        stopped( drain( serve( exchange -> {
            final byte[] body = "x".repeat( 5000 ).getBytes();
            exchange.sendResponseHeaders( 200, body.length );
            exchange.getResponseBody().write( body );
            exchange.close();
        } ), Duration.ofSeconds( 5 ) ) );
        assertTrue( logged.stream().anyMatch( e -> e.getMessage().getFormattedMessage().contains( "HTTP 200" ) ), logged.toString() );
        assertTrue( logged.stream().allMatch( e -> e.getMessage().getFormattedMessage().length() < 400 ), logged.toString() );
    }
}
