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
package com.wikantik.its;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The methods of a concurrent class run on any worker thread, and Selenide keeps one browser per thread: a method must
 * not start in the browser, signed in perhaps, that a method of another class left on that thread.
 */
class BrowserPerClassExtensionTest {

    private final AtomicInteger closed = new AtomicInteger();

    @AfterEach
    void forget() {
        BrowserPerClassExtension.forget();
    }

    private void testOf( final Class< ? > testClass ) {
        BrowserPerClassExtension.enter( testClass, closed::incrementAndGet );
    }

    @Test
    void aBrowserLeftByAnotherClassIsClosed() {
        testOf( PageGraphVisualizationIT.class );
        closed.set( 0 );
        testOf( LoginIT.class );
        assertEquals( 1, closed.get() );
    }

    @Test
    void theMethodsOfOneClassKeepTheirBrowser() {
        testOf( LoginIT.class );
        closed.set( 0 );
        testOf( LoginIT.class );
        assertEquals( 0, closed.get() );
    }

    @Test
    void whatOneThreadHoldsSaysNothingAboutAnother() throws InterruptedException {
        testOf( LoginIT.class );
        closed.set( 0 );
        final Thread other = new Thread( () -> testOf( LoginIT.class ) );
        other.start();
        other.join();
        assertEquals( 1, closed.get(), "the first test on a thread closes whatever is there" );
    }

    @Test
    void everyBrowserTestHasIt() {
        assertTrue( Arrays.asList( WithIntegrationTestSetup.class.getAnnotation( ExtendWith.class ).value() )
                .contains( BrowserPerClassExtension.class ) );
    }
}
