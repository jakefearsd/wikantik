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
import com.wikantik.api.exceptions.AccessRuleShapeException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    /** Bodies that look deep to the nesting guard but that a parse reads easily: an ASCII divider, a long marker run. */
    private static final List< String > DEEP_LOOKING = List.of(
            ">".repeat( 150 ) + "\n\ntext\n",
            "text\n\n" + ">".repeat( 101 ) + " divider\n",
            "- ".repeat( 120 ) + "x\n",
            "1. ".repeat( 120 ) + "x\n",
            "<div>\n" + ">".repeat( 150 ) + "\n</div>\n",
            "%%\n" + ">".repeat( 150 ) + "\n%%\n" );

    @Test
    void aRuleOnAPageWithADeepLookingLineStillReadsAsTheRule() throws Exception {
        for ( final String body : DEEP_LOOKING ) {
            final String text = "[{ALLOW view Admin}]\n\n" + body;
            final AtomicReference< AccessRules.Reading > read = new AtomicReference<>();
            assertNull( onRequestStack( () -> read.set( AccessRules.read( text ) ) ) );
            assertEquals( List.of( "ALLOW view Admin" ), read.get() instanceof AccessRules.Rules r ? r.ruleLines() : read.get(),
                    body.substring( 0, 12 ) );
        }
    }

    @Test
    void theCodeRegionBoundIsWhereThePageLocksColdOrWarm() throws Exception {
        final int bound = EnforcedAclDirectives.MAX_CODE_REGION_MARKERS;
        for ( final String unit : new String[]{ "- ", "1. ", "> " } ) {
            final AtomicReference< AccessRules.Reading > at = new AtomicReference<>();
            final AtomicReference< AccessRules.Reading > past = new AtomicReference<>();
            assertNull( onRequestStack( () -> {
                at.set( AccessRules.read( "[{ALLOW view Admin}]\n\n" + unit.repeat( bound ) + "x\n" ) );
                past.set( AccessRules.read( "[{ALLOW view Admin}]\n\n" + unit.repeat( bound + 1 ) + "x\n" ) );
            } ) );
            assertEquals( List.of( "ALLOW view Admin" ), at.get() instanceof AccessRules.Rules r ? r.ruleLines() : at.get(), unit );
            assertTrue( past.get() instanceof AccessRules.Locked, unit + ": " + past.get() );
        }
    }

    @Test
    void aPageWithADeepLookingLineAndARuleSavesNormally() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            int i = 0;
            for ( final String body : DEEP_LOOKING ) {
                final String name = "DeepLooking" + i++;
                final String text = "[{ALLOW view Admin}]\n\n" + body;
                assertNull( onRequestStack( () -> {
                    try {
                        engine.saveText( name, text );
                    } catch ( final Exception e ) {
                        throw new IllegalStateException( e );
                    }
                } ), body.substring( 0, 12 ) );
            }
        } finally {
            engine.stop();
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
                assertTrue( t instanceof IllegalStateException && t.getCause() instanceof AccessRuleShapeException,
                        "refused, not saved and no raw Error: " + t );
                final AccessRuleShapeException refusal = ( AccessRuleShapeException ) t.getCause();
                assertEquals( List.of( "UNREADABLE" ),
                        refusal.violations().stream().map( AccessRuleShapeException.Violation::shape ).toList() );
            }
        } finally {
            engine.stop();
        }
    }
}
