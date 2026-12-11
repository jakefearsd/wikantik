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
package com.wikantik.auth.acl;

import com.wikantik.TestEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A page with an access rule and crafted deep nesting is refused or locked cleanly, never a raw StackOverflowError. */
class AccessRulesDeepNestingTest {

    private static final List< String > TEXTS = List.of(
            "[{ALLOW view All}]\n\n" + "1. ".repeat( 6_000 ),
            "[{ALLOW view All}]\n\n" + "> ".repeat( 20_000 ),
            "[{ALLOW view All}]\n\n" + "- ".repeat( 40_000 ) );

    private static Throwable onRequestStack( final Runnable r ) throws InterruptedException {
        final AtomicReference< Throwable > failure = new AtomicReference<>();
        final Thread t = new Thread( null, () -> {
            try {
                r.run();
            } catch ( final Throwable e ) {
                failure.set( e );
            }
        }, "request", 1L << 20 );
        t.start();
        t.join();
        return failure.get();
    }

    @Test
    void aStoredDeepPageReadsAsLockedNotACrash() throws Exception {
        for ( final String text : TEXTS ) {
            final AtomicReference< AccessRules.Parsed > parsed = new AtomicReference<>();
            assertNull( onRequestStack( () -> parsed.set( AccessRules.parse( text ) ) ) );
            assertNotNull( parsed.get().unreadable(), "the page must read as unreadable, so it locks" );
        }
    }

    @Test
    void savingADeepPageWithARuleIsRefusedCleanly() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            int i = 0;
            for ( final String text : TEXTS ) {
                final String name = "DeepRule" + i++;
                final Throwable t = onRequestStack( () -> {
                    try {
                        engine.saveText( name, text );
                    } catch ( final Exception e ) {
                        throw new IllegalStateException( e );
                    }
                } );
                assertTrue( t == null || t instanceof IllegalStateException, "no raw Error: " + t );
                assertFalse( t instanceof StackOverflowError );
            }
        } finally {
            engine.stop();
        }
    }
}
