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
package com.wikantik.api.parser;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNull;

/** A 10 KB run of emphasis characters must not overflow a request thread's stack in the plain-text and code-mask scans. */
class DeepEmphasisInputTest {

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

    private static final String BODY = "*".repeat( 5000 ) + "x" + "*".repeat( 5000 );

    @Test
    void toPlainTextSurvivesAnEmphasisRun() throws Exception {
        assertNull( onRequestStack( () -> WikiLinkSyntax.toPlainText( BODY ) ) );
        assertNull( onRequestStack( () -> WikiLinkSyntax.toPlainText( "*_".repeat( 5000 ) + "x" ) ) );
    }

    @Test
    void codeMaskSurvivesAnEmphasisRun() throws Exception {
        assertNull( onRequestStack( () -> CodeMask.of( BODY ) ) );
        assertNull( onRequestStack( () -> CodeMask.of( "* ".repeat( 5000 ) ) ) );
        assertNull( onRequestStack( () -> CodeMask.of( "_".repeat( 10_000 ) ) ) );
    }

    /** The hand-written rule test agrees with the regex it replaced on every short line over the relevant alphabet. */
    @Test
    void isRuleAgreesWithTheRegexItReplaced() {
        final java.util.regex.Pattern old = java.util.regex.Pattern.compile( "^ {0,3}(=+|-+|(\\*\\s*){3,}|(_\\s*){3,})\\s*$" );
        final char[] alphabet = { ' ', '=', '-', '*', '_', 'x', '\t' };
        for ( int len = 0; len <= 6; len++ ) {
            final long total = ( long ) Math.pow( alphabet.length, len );
            for ( long n = 0; n < total; n++ ) {
                final StringBuilder sb = new StringBuilder();
                long v = n;
                for ( int k = 0; k < len; k++ ) {
                    sb.append( alphabet[ ( int ) ( v % alphabet.length ) ] );
                    v /= alphabet.length;
                }
                final String line = sb.toString();
                org.junit.jupiter.api.Assertions.assertEquals( old.matcher( line ).matches(), ThematicRule.isRule( line ), "[" + line + "]" );
            }
        }
    }
}
