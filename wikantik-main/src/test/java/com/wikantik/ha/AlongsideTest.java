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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout( value = 30, unit = TimeUnit.SECONDS )
class AlongsideTest {

    @Test
    void joinReturnsTheResultFromAnotherDaemonThread() {
        final AtomicReference< Thread > ranOn = new AtomicReference<>();
        final Alongside< String > a = Alongside.start( "alongside-test", () -> {
            ranOn.set( Thread.currentThread() );
            return "done";
        } );

        assertEquals( "done", a.join() );
        assertEquals( "alongside-test", ranOn.get().getName() );
        assertTrue( ranOn.get().isDaemon() );
    }

    @Test
    void aRuntimeExceptionOrErrorIsThrownAsItIs() {
        final IllegalStateException ise = new IllegalStateException( "x" );
        assertSame( ise, assertThrows( IllegalStateException.class,
                () -> Alongside.start( "t", () -> { throw ise; } ).join() ) );
        final AssertionError err = new AssertionError( "y" );
        assertSame( err, assertThrows( AssertionError.class, () -> Alongside.start( "t", () -> { throw err; } ).join() ) );
    }

    @Test
    void aCheckedExceptionIsWrapped() {
        final IllegalStateException e = assertThrows( IllegalStateException.class,
                () -> Alongside.start( "t", () -> { throw new IOException( "disk" ); } ).join() );
        assertInstanceOf( IOException.class, e.getCause() );
    }

    @Test
    void joinAfterAddsTheThrowToTheCallersOwn() {
        final RuntimeException primary = new RuntimeException( "page side" );
        final IllegalStateException chunk = new IllegalStateException( "chunk side" );

        Alongside.start( "t", () -> { throw chunk; } ).joinAfter( primary );

        assertEquals( 1, primary.getSuppressed().length );
        assertSame( chunk, primary.getSuppressed()[ 0 ] );
        Alongside.start( "t", () -> 1 ).joinAfter( primary );
        assertEquals( 1, primary.getSuppressed().length, "nothing added when the work succeeded" );
    }

    @Test
    void aThreadThatCannotStartRunsTheWorkOnTheCallersThread() {
        final AtomicReference< Thread > ranOn = new AtomicReference<>();
        final Alongside< String > a = Alongside.start( "t", () -> {
            ranOn.set( Thread.currentThread() );
            return "inline";
        }, r -> new Thread( r ) {
            @Override
            public void start() {
                throw new OutOfMemoryError( "unable to create native thread" );
            }
        } );

        assertEquals( "inline", a.join() );
        assertSame( Thread.currentThread(), ranOn.get() );
    }

    @Test
    void anInterruptDoesNotCutTheWaitShortAndIsKept() throws Exception {
        final CountDownLatch letGo = new CountDownLatch( 1 );
        final Alongside< String > a = Alongside.start( "t", () -> {
            letGo.await( 20, TimeUnit.SECONDS );
            return "finished";
        } );
        final AtomicReference< String > got = new AtomicReference<>();
        final AtomicBoolean flagKept = new AtomicBoolean();
        final Thread waiter = new Thread( () -> {
            got.set( a.join() );
            flagKept.set( Thread.currentThread().isInterrupted() );
        } );
        waiter.start();
        Thread.sleep( 100 ); // sleep kept: lets the waiter block in join() before the interrupt (no observable signal)
        waiter.interrupt();
        waiter.join( 300 );
        assertTrue( waiter.isAlive(), "still waiting after the interrupt" );
        letGo.countDown();
        waiter.join( 10_000 );

        assertEquals( "finished", got.get() );
        assertTrue( flagKept.get(), "the interrupt flag is set again" );
    }
}
