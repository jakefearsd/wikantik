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
package com.wikantik.attestation;

import com.wikantik.api.frontmatter.FrontmatterParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyHashesTest {

    private static final String FORM = "v1:[0-9a-f]{64}";

    private static final String PAGE = """
            ---
            summary: a design
            ---
            # Design

            Intro.

            ### DPA-12: Check pins in a batch

            ```json
            ## NOT-1: inside a fence
            ```

            #### Detail

            Sub text.

            ### DPA-13: Next

            Other text.

            ## Appendix

            Tail.
            """;

    private static String hash( final String text ) {
        final String hash = BodyHashes.bodyHash( text );
        assertTrue( hash.matches( FORM ), "not a v1 hash: '" + hash + "'" );
        return hash;
    }

    private static List< String > ids( final String text ) {
        return BodyHashes.requirementSections( text ).sections().stream().map( RequirementSection::id ).toList();
    }

    private static RequirementSection section( final String text, final String id ) {
        final var found = assertInstanceOf( RequirementSections.Found.class,
                BodyHashes.requirementSections( text ).lookup( id ), id );
        return found.section();
    }

    // AC1
    @Test
    void lineEndingsDoNotChangeAHash() {
        final String crlf = PAGE.replace( "\n", "\r\n" );
        assertEquals( hash( PAGE ), hash( crlf ) );
        assertEquals( hash( PAGE ), hash( PAGE.replace( '\n', '\r' ).replaceFirst( "---\rsummary: a design\r---\r",
                "---\nsummary: a design\n---\n" ) ) );
        assertEquals( section( PAGE, "DPA-12" ), section( crlf, "DPA-12" ) );
    }

    // AC2
    @Test
    void frontmatterChangesNoHashButOneBodyCharacterDoes() {
        final String retagged = PAGE.replace( "summary: a design", "summary: another\ntags: [x]" );
        assertEquals( hash( PAGE ), hash( retagged ) );
        assertEquals( section( PAGE, "DPA-13" ), section( retagged, "DPA-13" ) );
        assertNotEquals( hash( PAGE ), hash( PAGE.replace( "Intro.", "Intro!" ) ) );
    }

    // AC3
    @Test
    void changedAccessRuleChangesTheBodyHash() {
        final String locked = "[{ALLOW view Admin}]\n" + PAGE.substring( PAGE.indexOf( "# Design" ) );
        final String relocked = locked.replace( "Admin", "All" );
        assertNotEquals( hash( locked ), hash( relocked ) );
    }

    // AC4
    @Test
    void trailingWhitespaceChangesNoHash() {
        assertEquals( hash( PAGE ), hash( PAGE + " \t\r\n\n  " ) );
        assertNotEquals( hash( PAGE ), hash( PAGE.replace( "Intro.", "Intro.  " ) ) );
    }

    // AC5: expected values from printf 'Hello\nworld' | sha256sum and printf '### X-1: A\n\nText.' | sha256sum
    @Test
    void fixedInputHasTheIndependentlyComputedHash() {
        assertEquals( "v1:46e0ea795802f17d0b340983ca7d7068c94d7d9172ee4daea37a1ab1168649ec",
                BodyHashes.bodyHash( "---\ntitle: t\n---\nHello\r\nworld  \r\n\r\n" ) );
        assertEquals( "v1:f98ba8826d6b7f86beb5c29496ab59950e777d427bc4890729d4b30268c87999",
                section( "intro\r\n\r\n### X-1: A\r\n\r\nText.\r\n\r\n### X-2: B\r\n", "X-1" ).hash() );
    }

    // AC6
    @Test
    void requirementHeadingsStartWithAnIdentifierAndAreNotInFences() {
        assertEquals( List.of( "DPA-12", "DPA-13" ), ids( PAGE ) );
        final RequirementSection s = section( PAGE, "DPA-12" );
        assertEquals( "DPA-12: Check pins in a batch", s.heading() );
        assertEquals( 3, s.level() );
        assertInstanceOf( RequirementSections.Missing.class, BodyHashes.requirementSections( PAGE ).lookup( "NOT-1" ) );
    }

    // AC7
    @Test
    void sectionRunsToTheNextHeadingOfTheSameOrAHigherLevel() {
        final String hash = section( PAGE, "DPA-12" ).hash();
        assertNotEquals( hash, section( PAGE.replace( "Sub text.", "Sub text!" ), "DPA-12" ).hash() );
        final String own = PAGE.substring( PAGE.indexOf( "### DPA-12" ), PAGE.indexOf( "### DPA-13" ) );
        assertEquals( BodyHashes.bodyHash( own ), hash );
        final String last = PAGE.substring( PAGE.indexOf( "### DPA-13" ), PAGE.indexOf( "## Appendix" ) );
        assertEquals( BodyHashes.bodyHash( last ), section( PAGE, "DPA-13" ).hash() );
    }

    // AC8
    @Test
    void twoHeadingsWithOneIdentifierAreAmbiguous() {
        final var sections = BodyHashes.requirementSections( "## A-1: one\n\n## A-1: two\n\n## A-2: three\n" );
        assertEquals( Set.of( "A-1" ), sections.ambiguousIds() );
        assertInstanceOf( RequirementSections.Ambiguous.class, sections.lookup( "A-1" ) );
        assertInstanceOf( RequirementSections.Found.class, sections.lookup( "A-2" ) );
        assertInstanceOf( RequirementSections.Missing.class, sections.lookup( "A-3" ) );
        assertEquals( 3, sections.sections().size() );
    }

    // AC9
    @Test
    void editingOneSectionChangesOnlyItsHash() {
        final String edited = PAGE.replace( "Other text.", "Other text, edited." );
        assertNotEquals( section( PAGE, "DPA-13" ).hash(), section( edited, "DPA-13" ).hash() );
        assertEquals( section( PAGE, "DPA-12" ), section( edited, "DPA-12" ) );
    }

    // Choices the specification leaves open

    /** The body starts where the wiki's own frontmatter parser says it does. */
    @ParameterizedTest
    @ValueSource( strings = {
            "", "plain", "---\na: 1\n---\nbody", "---\r\na: 1\r\n---\r\nbody", "---\n---\nbody", "---\r\n---\r\nbody",
            "---\na: 1\n---", "---\r\na: 1\r\n---", "---\n---", "---\nnever closed", "--- \na: 1\n---\nbody",
            "\n---\na: 1\n---\nbody", "\uFEFF---\na: 1\n---\nbody", "---\ra: 1\r---\rbody",
            "---\na: 1\n--- \nbody\n---\nmore", "---\na: 1\n---\nbody\n\n---\n\nmore" } )
    void bodyStartsWhereTheWikisParserSaysItDoes( final String text ) {
        final String body = text.substring( FrontmatterParser.bodyOffset( text ) );
        // a leading empty block makes the body itself the thing hashed, whatever it begins with
        assertEquals( hash( "---\n---\n" + body ), hash( text ) );
    }

    @Test
    void byteOrderMarkStaysInTheTextAndHidesFrontmatter() {
        assertNotEquals( hash( "Hello" ), hash( "\uFEFFHello" ) );
        assertNotEquals( hash( "\uFEFF---\na: 1\n---\nbody" ), hash( "body" ) );
        assertEquals( List.of(), ids( "\uFEFF# A-1\n" ) );
    }

    @Test
    void noBreakSpaceIsNotTrailingWhitespace() {
        assertNotEquals( hash( "a" ), hash( "a\u00A0" ) );
    }

    @ParameterizedTest
    @ValueSource( strings = {
            "~~~\n# A-1\n~~~\n",
            "````\n```\n# A-1\n````\n",
            "```\n~~~\n# A-1\n```\n",
            "```\n# A-1 in a fence that never closes\n",
            "- ```\n  # A-1\n  ```\n",
            "1. ~~~text\n   # A-1\n   ~~~\n",
            "    # A-1\n",
            "\t# A-1\n",
            "> # A-1\n",
            "- # A-1\n",
            "#A-1\n",
            "<!--\n# A-1\n-->\n",
            "# **A-1** bold\n",
            "# `A-1`\n",
            "# The A-1 rule\n",
            "# a-1\n",
            "# A-1b\n",
            "# A1\n",
            "- item\nA-1: lazy line\n---\n",
            "| a |\nA-1\n---\n",
            "A-1\n\n---\n" } )
    void notARequirementHeading( final String text ) {
        assertEquals( List.of(), ids( text ) );
        assertEquals( List.of( "Z-9" ), ids( text.endsWith( "never closes\n" ) ? "## Z-9\n" + text : text + "\n## Z-9\n" ) );
    }

    @ParameterizedTest
    @ValueSource( strings = {
            "# A-1", "   ## A-1: indented", "###### A-1 ###", "##\tA-1", "``` a`b\n# A-1\n", "%%\n# A-1\n%%\n",
            "<!-- note -->\n# A-1\n", "text\n# A-1\n", "A-1: underlined\n===\n", "A-1: underlined\n---\n",
            "A-1: two\nlines\n---\n" } )
    void aRequirementHeading( final String text ) {
        assertEquals( List.of( "A-1" ), ids( text ) );
    }

    @Test
    void closingHashesAreNotPartOfTheHeadingText() {
        assertEquals( "A-1: C#", section( "## A-1: C# ##\n", "A-1" ).heading() );
    }

    @Test
    void setextHeadingIsABoundaryAndAThematicBreakIsNot() {
        final String withBreak = "### A-1\n\nText.\n\n---\n\nMore.\n";
        assertEquals( BodyHashes.bodyHash( withBreak ), section( withBreak, "A-1" ).hash() );
        final String withSetext = "### A-1\n\nText.\n\nAppendix\n---\n\nMore.\n";
        assertEquals( BodyHashes.bodyHash( "### A-1\n\nText." ), section( withSetext, "A-1" ).hash() );
    }

    @Test
    void theTextOutsideEveryRequirementSectionHasAHashOfItsOwn() {
        final String page = "---\ntags: [a]\n---\nIntro.\n\n### X-1: one\n\nRule one.\n\n#### Detail\n\nMore.\n";
        final String hash = BodyHashes.outsideRequirementsHash( page );
        assertEquals( hash, BodyHashes.outsideRequirementsHash( page.replace( "Rule one.", "Rule changed." ) ) );
        assertEquals( hash, BodyHashes.outsideRequirementsHash( page.replace( "More.", "Other." ) ) );
        assertEquals( hash, BodyHashes.outsideRequirementsHash( page + "\n### X-2: two\n\nRule two.\n" ) );
        assertEquals( hash, BodyHashes.outsideRequirementsHash( "Intro.\r\n" ) );
        assertNotEquals( hash, BodyHashes.outsideRequirementsHash( page.replace( "Intro.", "Preface." ) ) );
        assertNotEquals( hash, BodyHashes.outsideRequirementsHash( page + "\n## After\n\nText.\n" ) );
    }
}
