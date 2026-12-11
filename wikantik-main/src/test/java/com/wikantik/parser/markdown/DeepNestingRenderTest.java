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
package com.wikantik.parser.markdown;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.render.RenderingManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Crafted deep nesting (bug hunt P1/P2) must degrade to a controlled render, never a StackOverflowError. */
class DeepNestingRenderTest {

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    private TestEngine engine() throws Exception {
        if ( engine == null ) {
            engine = TestEngine.build( TestEngine.with( "wikantik.renderingManager.markupParser", MarkdownParser.class.getName() ) );
        }
        return engine;
    }

    /** Runs on a 1 MB-stack thread, like a servlet container's request threads (the test runner's main thread has 8 MB). */
    private static < T > T onRequestThread( final java.util.concurrent.Callable< T > work ) throws Exception {
        final java.util.concurrent.atomic.AtomicReference< Object > out = new java.util.concurrent.atomic.AtomicReference<>();
        final Thread t = new Thread( null, () -> {
            try {
                out.set( work.call() );
            } catch ( final Throwable e ) {
                out.set( e );
            }
        }, "request-thread", 1024L * 1024L );
        t.start();
        t.join();
        if ( out.get() instanceof Throwable e ) {
            throw new AssertionError( "failed on a request-sized stack: " + e, e );
        }
        @SuppressWarnings( "unchecked" ) final T result = ( T ) out.get();
        return result;
    }

    private String render( final String name, final String text ) throws Exception {
        engine();
        return onRequestThread( () -> renderHere( name, text ) );
    }

    private String renderHere( final String name, final String text ) throws Exception {
        final Context ctx = Wiki.context().create( engine(), HttpMockFactory.createHttpRequest(),
                Wiki.contents().page( engine(), name ) );
        ctx.setRequestContext( ContextEnum.PAGE_VIEW.getRequestContext() );
        return engine().getManager( RenderingManager.class ).textToHTML( ctx, text );
    }

    @Test
    void deepQuotesRender() {
        assertNotNull( assertDoesNotThrow( () -> render( "DnQuote", "> ".repeat( 20_000 ) ) ) );
    }

    @Test
    void deepOrderedListRenders() {
        assertNotNull( assertDoesNotThrow( () -> render( "DnOl", "1. ".repeat( 6_000 ) ) ) );
    }

    @Test
    void deepBulletListRenders() {
        assertNotNull( assertDoesNotThrow( () -> render( "DnUl", "- ".repeat( 8_000 ) ) ) );
    }

    @Test
    void deepBulletListSavesWithoutError() {
        assertDoesNotThrow( () -> { engine(); onRequestThread( () -> { engine().saveText( "DnSave", "- ".repeat( 40_000 ) ); return ""; } ); } );
    }

    private long millis( final String text ) throws Exception {
        final long t0 = System.nanoTime();
        render( "DnTime", text );
        return ( System.nanoTime() - t0 ) / 1_000_000;
    }

    /** P7: one line of stacked list markers took O(n^2.5) in Flexmark; the render must stay linear. */
    @Test
    void stackedListMarkersRenderInLinearTime() throws Exception {
        millis( "1. ".repeat( 500 ) ); // warm up
        final long small = Math.max( 1, millis( "1. ".repeat( 20_000 / 3 ) ) );
        final long big = millis( "1. ".repeat( 40_000 / 3 ) );
        assertTrue( big < 5_000, "40k chars took " + big + " ms" );
        assertTrue( big < 3 * Math.max( small, 300 ), "20k=" + small + " ms, 40k=" + big + " ms: super-linear" );
    }

    @Test
    void unclosedLinkOpeningsRenderInBoundedTime() throws Exception {
        final long t = millis( "[a](".repeat( 10_000 ) );
        assertTrue( t < 5_000, "40k chars of '[a](' took " + t + " ms" );
    }

    @Test
    void aThematicBreakOfStackedDashesRendersAsARule() throws Exception {
        final String html = render( "DnHr", "before\n\n" + "- ".repeat( 101 ).trim() + "\n\nafter" );
        assertTrue( html.contains( "<hr" ), html );
        assertFalse( html.contains( "<pre" ), html );
    }

    @Test
    void deepQuotesInsideACodeFenceDoNotMakeThePageUnreadable() {
        final String body = "# Help\n\nUse `[{ALLOW view Admin}]` to restrict a page.\n\n```\n" + ">".repeat( 120 ) + "\n```\n";
        assertDoesNotThrow( () -> ReaderStructure.of( body, 0 ) );
        assertDoesNotThrow( () -> {
            final String html = render( "DnFenceHelp", body );
            assertTrue( html.contains( "restrict a page" ), html );
            assertFalse( html.contains( "<pre" ) && html.contains( "# Help" ), html );
        } );
    }

    @Test
    void aTooDeepBodyDoesNotChangeItsAccessRules() {
        final String body = "[{ALLOW view Admin}]\n\n" + "> ".repeat( 150 );
        final var structure = assertDoesNotThrow( () -> ReaderStructure.of( body, 0 ) );
        assertFalse( structure.rules().isEmpty(), "the access rule is still read" );
    }
}
