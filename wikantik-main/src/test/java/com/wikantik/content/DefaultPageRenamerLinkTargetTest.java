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
package com.wikantik.content;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Rename rewrites only real link targets that name the old page; never link text or prose (bug hunt P5). */
class DefaultPageRenamerLinkTargetTest {

    static Stream< Arguments > cases() {
        return Stream.of(
            Arguments.of( "name inside other word in link text", "[Maintenance guide](Maint)", "[Maintenance guide](New)" ),
            Arguments.of( "label restating the name follows the rename", "[Maint](Maint)", "[New](New)" ),
            Arguments.of( "prose containing the name untouched", "Maint is here [x](Maint) Maint", "Maint is here [x](New) Maint" ),
            Arguments.of( "titled double-quoted link", "[a](Maint \"t\")", "[a](New \"t\")" ),
            Arguments.of( "titled single-quoted link", "[a](Maint 't')", "[a](New 't')" ),
            Arguments.of( "prose after a bracketed label is not a definition", "[Note]: Maint failed here\n", "[Note]: Maint failed here\n" ),
            Arguments.of( "definition with single-quoted title", "[ref]: Maint 'a title'\r\n", "[ref]: New 'a title'\r\n" ),
            Arguments.of( "definition with paren title at end of text", "[ref]: Maint (a title)", "[ref]: New (a title)" ),
            Arguments.of( "titled paren link", "[a](Maint (t)) and [b](Maint#s (u v))", "[a](New (t)) and [b](New#s (u v))" ),
            Arguments.of( "fragment kept", "[a](Maint#sec)", "[a](New#sec)" ),
            Arguments.of( "fragment and title kept", "[a](Maint#sec \"t\")", "[a](New#sec \"t\")" ),
            Arguments.of( "prefix of another page name", "[a](Maintenance) [b](Maint)", "[a](Maintenance) [b](New)" ),
            Arguments.of( "other page's title mentioning the name", "[a](Maintenance \"Maint\")", "[a](Maintenance \"Maint\")" ),
            Arguments.of( "empty-target link names the page", "[Maint]() and [Maintenance]()", "[New]() and [Maintenance]()" ),
            Arguments.of( "reference definition", "[d][ref]\n\n[ref]: Maint\n", "[d][ref]\n\n[ref]: New\n" ),
            Arguments.of( "reference definition with title and fragment", "[ref]: Maint#a \"Maint t\"\n", "[ref]: New#a \"Maint t\"\n" ),
            Arguments.of( "reference definition to a prefix-named page", "[ref]: Maintenance\n", "[ref]: Maintenance\n" ),
            Arguments.of( "footnote definition prose untouched", "[^1]: Maint is a word\n", "[^1]: Maint is a word\n" ),
            Arguments.of( "reference definition in a code fence", "```\n[ref]: Maint\n```\n", "```\n[ref]: Maint\n```\n" ),
            Arguments.of( "inline link in a code fence", "```\n[a](Maint)\n```\n[b](Maint)", "```\n[a](Maint)\n```\n[b](New)" ),
            Arguments.of( "CRLF document", "Maint\r\n[Maintenance](Maint)\r\n\r\n[ref]: Maint\r\nend\r\n",
                    "Maint\r\n[Maintenance](New)\r\n\r\n[ref]: New\r\nend\r\n" )
        );
    }

    @ParameterizedTest( name = "{0}" )
    @MethodSource( "cases" )
    void rewritesOnlyLinkTargets( final String name, final String in, final String expected ) {
        assertEquals( expected, DefaultPageRenamer.rewriteMarkdownLinks( in, "Maint", "New" ) );
    }
}
