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
}
