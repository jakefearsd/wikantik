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
package com.wikantik.mentions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MentionMaskingTest {

    @Test
    void blockReferenceLinkIsMaskedAndOffsetsHold() {
        final String text = "Para ^abc and [[T#^a|alias]] end";
        final String masked = MentionMasking.mask( text );
        assertEquals( text.length(), masked.length() );
        assertFalse( masked.contains( "alias" ) );
        assertEquals( "Para ^abc and ", masked.substring( 0, 14 ) );
    }

    @Test
    void aBodyStartingWithDashesAndTextIsNotFrontmatter() {
        final String text = "---text mentions Alpha\nmiddle Beta\n---\nafter Gamma\n";
        final String masked = MentionMasking.mask( text );
        assertEquals( text, masked );
        assertEquals( 0, MentionMasking.frontmatterEnd( text ) );
    }

    @Test
    void realFrontmatterIsStillMaskedForLfAndCrlf() {
        final String lf = "---\ntitle: X\n---\nbody\n";
        assertEquals( lf.indexOf( "body" ), MentionMasking.frontmatterEnd( lf ) );
        final String crlf = "---\r\ntitle: X\r\n---\r\nbody\r\n";
        assertEquals( crlf.indexOf( "body" ), MentionMasking.frontmatterEnd( crlf ) );
    }

    @Test
    void anOpenerWithTrailingBlanksIsNotFrontmatter() {
        final String text = "---  \ntitle: X\n---\nbody\n";
        assertEquals( 0, com.wikantik.api.frontmatter.FrontmatterParser.bodyOffset( text ) );
        assertEquals( 0, MentionMasking.frontmatterEnd( text ) );
    }

    @Test
    void aCloserWithTrailingBlanksDoesNotCloseFrontmatter() {
        final String text = "---\ntitle: X\n---  \nbody\n";
        assertEquals( 0, com.wikantik.api.frontmatter.FrontmatterParser.bodyOffset( text ) );
        assertEquals( 0, MentionMasking.frontmatterEnd( text ) );
    }

    @Test
    void agreesWithFrontmatterParserOnEdgeShapes() {
        for ( final String text : new String[] { "---\n---\nb\n", "---\r\na: 1\r\n---\r\nb", "---\na: 1\n---",
                "---\na: 1\n", "x\n---\na: 1\n---\n", "---\na: 1\n---\nb\n---\nc\n" } ) {
            assertEquals( com.wikantik.api.frontmatter.FrontmatterParser.bodyOffset( text ),
                    MentionMasking.frontmatterEnd( text ), text );
        }
    }
}
