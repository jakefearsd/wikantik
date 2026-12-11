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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NestingGuardTest {

    @Test
    void stackedQuotesAndListMarkersAreTooDeep() {
        assertTrue( NestingGuard.tooDeep( "> ".repeat( 101 ) ) );
        assertTrue( NestingGuard.tooDeep( "1. ".repeat( 101 ) ) );
        assertTrue( NestingGuard.tooDeep( "ok\n" + "- ".repeat( 101 ) + "x\nmore" ) );
        assertTrue( NestingGuard.tooDeep( ">".repeat( 101 ) ) );
    }

    @Test
    void ordinaryPagesAreNot() {
        assertFalse( NestingGuard.tooDeep( "" ) );
        assertFalse( NestingGuard.tooDeep( "# T\n\n> quote\n> > nested\n\n- a\n  - b\n    1. c\n\n2024. was a year\n- " ) );
        assertFalse( NestingGuard.tooDeep( "> ".repeat( 100 ) ) );
        assertFalse( NestingGuard.tooDeep( ( "word " + "- ".repeat( 500 ) + "\n" ).repeat( 3 ) ) );
    }

    @Test
    void codeIsNotNesting() {
        final String deep = ">".repeat( 120 );
        assertFalse( NestingGuard.tooDeep( "```\n" + deep + "\n```\n" ) );
        assertFalse( NestingGuard.tooDeep( "~~~~~\r\n" + deep + "\r\n~~~~~\r\n" ) );
        assertFalse( NestingGuard.tooDeep( "> ```\n> " + deep + "\n> ```\n" ) );
        assertFalse( NestingGuard.tooDeep( "para\n\n    " + deep + "\n" ) );
        assertFalse( NestingGuard.tooDeep( "$$\n" + deep + "\n$$\n" ) );
        assertFalse( NestingGuard.tooDeep( "<!--\n" + deep + "\n-->\n" ) );
        assertFalse( NestingGuard.tooDeep( "<!-- " + deep + " -->\n" ) );
        assertTrue( NestingGuard.tooDeep( "```\nx\n```\n" + deep + "\n" ), "text after the fence closes still counts" );
    }

    @Test
    void thematicBreaksAreNotNesting() {
        assertFalse( NestingGuard.tooDeep( "- ".repeat( 101 ).trim() ) );
        assertFalse( NestingGuard.tooDeep( "* ".repeat( 150 ) ) );
    }

    private static final String Q = "> ".repeat( 20_000 );
    private static final String U = "- ".repeat( 40_000 );
    private static final String O = "1. ".repeat( 6_000 );

    @Test
    void bypassShapesAreStillTooDeep() {
        assertTrue( NestingGuard.tooDeep( "    ```\n" + Q ), "indented fence is code, not a fence" );
        assertTrue( NestingGuard.tooDeep( "    <!--\n" + Q ) );
        assertTrue( NestingGuard.tooDeep( Q + "```" ), "opener after the markers on the same line" );
        assertTrue( NestingGuard.tooDeep( U + "```" ) );
        assertTrue( NestingGuard.tooDeep( U + "<!--" ) );
        assertTrue( NestingGuard.tooDeep( O + "```" ) );
        assertTrue( NestingGuard.tooDeep( "> ```\n\n" + Q ), "the quote ended, so did its fence" );
        assertTrue( NestingGuard.tooDeep( "- ```\nx\n" + Q ), "the list item ended, so did its fence" );
        assertTrue( NestingGuard.tooDeep( "> <!--\n\n" + Q ) );
        assertTrue( NestingGuard.tooDeep( "$$\n" + Q ), "an unclosed $$ is not math" );
        assertTrue( NestingGuard.tooDeep( "$$\n" + U ) );
        assertTrue( NestingGuard.tooDeep( "- a\nlazy\n\n    " + Q ), "a lazy line does not end the list item" );
    }

    @Test
    void closedMathAndQuotedFencesStayCode() {
        assertFalse( NestingGuard.tooDeep( "$$\n" + Q + "\n$$\n" ) );
        assertFalse( NestingGuard.tooDeep( "> ```\n> " + Q + "\n> ```\n" ) );
        assertFalse( NestingGuard.tooDeep( "- item\n\n  ```\n  " + Q + "\n  ```\n" ) );
        assertFalse( NestingGuard.tooDeep( "```\n> ```\n" + Q + "\n```\n" ), "a quoted line does not close a top-level fence" );
        assertFalse( NestingGuard.tooDeep( "```\n" + Q ), "an unclosed fence runs to the end of its container" );
    }

    @Test
    void aMathOpenerNeedsItsCloserInItsOwnContainer() {
        assertTrue( NestingGuard.tooDeep( "> $$\n" + Q + "\n$$\n" ), "a top-level $$ does not close a quoted one" );
        assertTrue( NestingGuard.tooDeep( "- $$\n  " + U + "\n$$\n" ), "a $$ outside the list item does not close its math" );
        assertFalse( NestingGuard.tooDeep( "> $$\n> " + Q + "\n> $$\n" ) );
        assertFalse( NestingGuard.tooDeep( "- $$\n  " + U + "\n  $$\n" ) );
    }

    @Test
    void aCallerMayRaiseTheBoundUpToTheBreakLimit() {
        assertFalse( NestingGuard.tooDeep( "- ".repeat( 500 ) + "x", 500 ) );
        assertTrue( NestingGuard.tooDeep( "- ".repeat( 501 ) + "x", 500 ) );
        assertFalse( NestingGuard.tooDeep( "> $$\n> " + "> ".repeat( 400 ) + "\n> $$\n", 500 ) );
        assertThrows( IllegalArgumentException.class, () -> NestingGuard.tooDeep( "", NestingGuard.MAX_LINE_MARKERS - 1 ) );
        assertThrows( IllegalArgumentException.class, () -> NestingGuard.tooDeep( "", NestingGuard.MAX_BREAK_MARKERS + 1 ) );
    }

    /** Best of three runs: the minimum is what the algorithm costs; the rest is the machine's load. */
    private static long guardMillis( final String text ) {
        long best = Long.MAX_VALUE;
        for ( int i = 0; i < 3; i++ ) {
            final long t0 = System.nanoTime();
            NestingGuard.tooDeep( text );
            best = Math.min( best, ( System.nanoTime() - t0 ) / 1_000_000 );
        }
        return best;
    }

    @Test
    void manyMathOpenersAreLinear() {
        // Linear costs 4x from 20,000 to 80,000 openers and quadratic 16x; allow 8x so a loaded machine cannot fail it.
        for ( final String unit : new String[]{ "> $$\n", "- $$\n", "> $$\n\n" } ) {
            guardMillis( unit.repeat( 20_000 ) + "$$\n" );
            final long small = guardMillis( unit.repeat( 20_000 ) + "$$\n" );
            final long large = guardMillis( unit.repeat( 80_000 ) + "$$\n" );
            final String shape = "80000 x " + unit.replace( "\n", "\\n" );
            assertTrue( large <= 8 * Math.max( small, 25 ), shape + ": " + large + " ms after " + small + " ms at a quarter the size" );
            assertTrue( large < 2_000, shape + ": " + large + " ms" );
        }
    }

    @Test
    void longThematicBreaksAreBoundedAndLinear() {
        assertFalse( NestingGuard.tooDeep( "- ".repeat( 500 ) ) );
        assertTrue( NestingGuard.tooDeep( "- ".repeat( 1_001 ) ), "above 1,000 markers it is not exempt" );
        assertTrue( NestingGuard.tooDeep( "- ".repeat( 101 ) + "x" ), "not a break once text follows" );
        final long t0 = System.nanoTime();
        NestingGuard.tooDeep( U );
        NestingGuard.tooDeep( "* ".repeat( 40_000 ) );
        assertTrue( ( System.nanoTime() - t0 ) / 1_000_000 < 1_000, "guard on 40k markers must be linear" );
    }
}
