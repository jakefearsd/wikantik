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

import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.export.HeadingSlugs;
import com.wikantik.knowledge.chunking.ContentChunker;
import com.wikantik.knowledge.chunking.SectionAnchors;
import com.wikantik.mentions.MentionScanner;
import com.wikantik.preview.PageExcerpts;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Every derived read of a page body (excerpt, chunks, anchors, slugs, mentions, block model) survives the crafted deep
 * nesting that overflowed the render, on a request-sized (1 MB) stack: it degrades, it does not throw.
 */
class DeepInputDerivedReadsTest {

    private static final List< String > HOSTILE = List.of( "> ".repeat( 20_000 ), "1. ".repeat( 6_000 ), "- ".repeat( 8_000 ),
            "# Title\n\n" + "> ".repeat( 20_000 ) );

    private static void onRequestStack( final String what, final Runnable r ) throws InterruptedException {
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
        assertNull( failure.get(), what + " failed: " + failure.get() );
    }

    @Test
    void excerptsSurvive() throws Exception {
        for ( final String body : HOSTILE ) {
            onRequestStack( "PageExcerpts", () -> PageExcerpts.excerpt( body, 200 ) );
        }
    }

    @Test
    void chunkingSurvives() throws Exception {
        final ContentChunker chunker = new ContentChunker( new ContentChunker.Config( 512, 150, 50, 0 ) );
        for ( final String body : HOSTILE ) {
            // a degraded parse is a failure of that page's chunking (existing chunks kept), not an empty page
            onRequestStack( "ContentChunker", () -> {
                try {
                    chunker.chunk( "Hostile", FrontmatterParser.parse( body ) );
                    throw new AssertionError( "a degraded parse must not look like an empty page" );
                } catch ( final IllegalStateException expected ) {
                    // reported as a failure, as intended
                }
            } );
            onRequestStack( "SectionAnchors", () -> SectionAnchors.byHeadingPath( body ) );
        }
    }

    @Test
    void slugsAndBlockModelSurvive() throws Exception {
        for ( final String body : HOSTILE ) {
            onRequestStack( "HeadingSlugs", () -> HeadingSlugs.headingsBySlug( body ) );
            onRequestStack( "BlockModel", () -> BlockModel.read( body ) );
            onRequestStack( "MentionScanner", () -> MentionScanner.scan( body, "Self", List.of() ) );
        }
    }

    /** A staircase of nested lists (what the guard's per-line count cannot see) is cut off by the parse's read budget. */
    @Test
    void staircaseNestingIsBoundedInTime() throws Exception {
        final StringBuilder b = new StringBuilder();
        for ( int k = 0; b.length() < 250_000; k++ ) {
            b.append( "\t".repeat( 50 * k ) ).append( "- ".repeat( 100 ) ).append( "x\n" );
        }
        final String body = b.toString();
        final long t0 = System.nanoTime();
        onRequestStack( "PageExcerpts", () -> PageExcerpts.excerpt( body, 200 ) );
        onRequestStack( "HeadingSlugs", () -> HeadingSlugs.headingsBySlug( body ) );
        onRequestStack( "SectionAnchors", () -> SectionAnchors.byHeadingPath( body ) );
        final long ms = ( System.nanoTime() - t0 ) / 1_000_000;
        org.junit.jupiter.api.Assertions.assertTrue( ms < 15_000, "three derived reads of a staircase took " + ms + " ms" );
    }
}
