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
package com.wikantik.auth.sso;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When a provider's document is read, read again and kept. */
class ProviderDocumentTest {

    @TempDir
    private Path files;
    private long now;
    /** The text of the document that has reached its end. */
    private String ended;
    private final AtomicInteger reads = new AtomicInteger();

    private ProviderDocument< String > document( final String location ) {
        return new ProviderDocument<>( location, 500, 500, this::text, document -> !document.equals( ended ), () -> now );
    }

    private String text( final InputStream in ) throws Exception {
        reads.incrementAndGet();
        final String text = new String( in.readAllBytes(), StandardCharsets.UTF_8 );
        if( text.contains( "broken" ) ) {
            throw new IllegalArgumentException( "broken" );
        }
        return text;
    }

    private void pass( final Duration time ) {
        now += time.toNanos();
    }

    /** However long the provider was down: an outage never uses up the attempts. */
    @Test
    void anOutageNeverUsesUpTheAttemptsToReadTheDocument() throws Exception {
        final Path file = files.resolve( "later" );
        final ProviderDocument< String > document = document( file.toString() );
        for( int i = 0; i < 20; i++ ) {
            assertThrows( IllegalStateException.class, document::get );
            pass( Duration.ofSeconds( 3 ) );
        }
        Files.writeString( file, "here" );
        assertEquals( "here", document.get() );
        assertEquals( 1, reads.get() );
    }

    @Test
    void aFailedReadIsNotRepeatedAtOnce() throws Exception {
        final Path file = Files.writeString( files.resolve( "bad" ), "broken" );
        final ProviderDocument< String > document = document( "file:" + file );
        assertThrows( IllegalStateException.class, document::get );
        Files.writeString( file, "good" );
        pass( Duration.ofMillis( 1_900 ) );
        assertThrows( IllegalStateException.class, document::get );
        assertEquals( 1, reads.get() );
        pass( Duration.ofMillis( 200 ) );
        assertEquals( "good", document.get() );
    }

    @Test
    void aChangeIsSeenWithinAMinuteAndABrokenOneIsNotTakenOver() throws Exception {
        final Path file = Files.writeString( files.resolve( "doc" ), "one" );
        final FileTime first = Files.getLastModifiedTime( file );
        final ProviderDocument< String > document = document( file.toString() );
        assertEquals( "one", document.get() );
        Files.writeString( file, "two" );
        Files.setLastModifiedTime( file, FileTime.fromMillis( first.toMillis() + 5_000 ) );
        pass( Duration.ofSeconds( 59 ) );
        assertEquals( "one", document.get() );
        pass( Duration.ofSeconds( 2 ) );
        assertEquals( "two", document.get() );

        pass( Duration.ofSeconds( 61 ) );
        assertEquals( "two", document.get() );
        assertEquals( 2, reads.get(), "unchanged, so not read" );

        Files.writeString( file, "broken" );
        Files.setLastModifiedTime( file, FileTime.fromMillis( first.toMillis() + 10_000 ) );
        pass( Duration.ofSeconds( 61 ) );
        assertEquals( "two", document.get() );
        Files.delete( file );
        pass( Duration.ofSeconds( 61 ) );
        assertEquals( "two", document.get() );
    }

    /** Past its end it is not used, however short ago it was looked at, and a new one is taken as soon as it is there. */
    @Test
    void aDocumentThatHasEndedIsReplacedOrRefused() throws Exception {
        final Path file = Files.writeString( files.resolve( "short" ), "one" );
        final FileTime date = Files.getLastModifiedTime( file );
        final ProviderDocument< String > document = document( file.toString() );
        assertEquals( "one", document.get() );
        ended = "one";
        assertThrows( IllegalStateException.class, document::get );
        pass( Duration.ofSeconds( 3 ) );
        assertThrows( IllegalStateException.class, document::get );
        Files.writeString( file, "two" );
        Files.setLastModifiedTime( file, date );
        pass( Duration.ofSeconds( 3 ) );
        assertEquals( "two", document.get(), "also when its date does not show that it is new" );
        assertEquals( "two", document.get() );
    }

    /** The look for a newer one may be what takes so long that the old one ends. */
    @Test
    void aDocumentThatEndsDuringTheLookForANewOneIsNotUsed() throws Exception {
        final Path file = Files.writeString( files.resolve( "late" ), "one" );
        final ProviderDocument< String > document = new ProviderDocument<>( file.toString(), 500, 500, this::text,
                known -> !known.equals( ended ), () -> {
                    ended = now > 0 ? "one" : null; // the clock is read after the first question
                    return now;
                } );
        assertEquals( "one", document.get() );
        pass( Duration.ofSeconds( 61 ) );
        assertThrows( IllegalStateException.class, document::get );
    }

    @Test
    void theApplicationMayBringTheDocument() {
        assertTrue( document( "classpath:ini/wikantik.properties" ).get().contains( "wikantik." ) );
        assertTrue( document( "resource:/ini/wikantik.properties" ).get().contains( "wikantik." ) );
        assertThrows( IllegalStateException.class, document( "classpath:no/such/file" )::get );
    }

    /** Only the date is asked for, and a provider that says nothing about it is not read again. */
    @Test
    void overHttpOnlyTheDateIsAskedForAgain() throws Exception {
        final List< String > methods = new CopyOnWriteArrayList<>();
        final HttpServer provider = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        provider.createContext( "/doc", exchange -> {
            methods.add( exchange.getRequestMethod() );
            final boolean head = "HEAD".equals( exchange.getRequestMethod() );
            exchange.sendResponseHeaders( 200, head ? -1 : 3 );
            if( !head ) {
                exchange.getResponseBody().write( "one".getBytes( StandardCharsets.UTF_8 ) );
            }
            exchange.close();
        } );
        provider.start();
        try {
            final ProviderDocument< String > document = document( "http://localhost:" + provider.getAddress().getPort() + "/doc" );
            assertEquals( "one", document.get() );
            pass( Duration.ofSeconds( 61 ) );
            assertEquals( "one", document.get() );
            assertEquals( List.of( "GET", "HEAD" ), methods );
        } finally {
            provider.stop( 0 );
        }
    }

    /** One sign-in looks whether the document changed; the others do not wait for it. */
    @Test
    void nobodyWaitsForAnotherLook() throws Exception {
        final Path file = Files.writeString( files.resolve( "slow" ), "one" );
        final CountDownLatch reading = new CountDownLatch( 1 );
        final CountDownLatch go = new CountDownLatch( 1 );
        final ProviderDocument< String > document = new ProviderDocument<>( file.toString(), 500, 500, in -> {
            final String text = new String( in.readAllBytes(), StandardCharsets.UTF_8 );
            if( "two".equals( text ) ) {
                reading.countDown();
                assertTrue( go.await( 10, TimeUnit.SECONDS ) );
            }
            return text;
        }, known -> true, () -> now );
        assertEquals( "one", document.get() );
        Files.writeString( file, "two" );
        Files.setLastModifiedTime( file, FileTime.fromMillis( Files.getLastModifiedTime( file ).toMillis() + 5_000 ) );
        pass( Duration.ofSeconds( 61 ) );
        final Thread looking = Thread.startVirtualThread( document::get );
        assertTrue( reading.await( 10, TimeUnit.SECONDS ) );
        assertEquals( "one", document.get() );
        go.countDown();
        looking.join();
        assertEquals( "two", document.get() );
    }
}
