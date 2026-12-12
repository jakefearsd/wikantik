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
package com.wikantik.knowledge.agent;

import com.wikantik.api.agent.HeadingOutline;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HeadingsOutlineExtractorTest {

    private final HeadingsOutlineExtractor extractor = new HeadingsOutlineExtractor();

    @Test
    void skips_h1_and_collects_h2_h3() {
        final String md = "# Title\n\nIntro text.\n\n## Wiring\n\n### Detail\n\n## Failure modes\n";
        final List< HeadingOutline > out = extractor.extract( md );
        assertEquals( 3, out.size() );
        assertEquals( 2, out.get( 0 ).level() );
        assertEquals( "Wiring", out.get( 0 ).text() );
        assertEquals( 3, out.get( 1 ).level() );
        assertEquals( "Detail", out.get( 1 ).text() );
        assertEquals( "Failure modes", out.get( 2 ).text() );
    }

    @Test
    void empty_or_null_body_returns_empty_list() {
        assertTrue( extractor.extract( null ).isEmpty() );
        assertTrue( extractor.extract( "" ).isEmpty() );
        assertTrue( extractor.extract( "no headings here, just prose" ).isEmpty() );
    }

    @Test
    void ignores_headings_inside_fenced_code_blocks() {
        final String md = "## Real\n\n```\n## Fake\n```\n\n## AlsoReal\n";
        final List< HeadingOutline > out = extractor.extract( md );
        assertEquals( 2, out.size() );
        assertEquals( "Real",     out.get( 0 ).text() );
        assertEquals( "AlsoReal", out.get( 1 ).text() );
    }

    @Test
    void caps_at_max_entries_to_protect_budget() {
        final StringBuilder b = new StringBuilder();
        for ( int i = 0; i < 200; i++ ) {
            b.append( "## H" ).append( i ).append( "\n\n" );
        }
        final List< HeadingOutline > out = extractor.extract( b.toString() );
        assertTrue( out.size() <= HeadingsOutlineExtractor.MAX_ENTRIES,
                "outline must be capped at " + HeadingsOutlineExtractor.MAX_ENTRIES );
    }

    @Test
    void trims_trailing_punctuation_and_anchor_links() {
        final String md = "## Wiring  \n## Failure modes [#failure-modes]\n";
        final List< HeadingOutline > out = extractor.extract( md );
        assertEquals( "Wiring", out.get( 0 ).text() );
        assertEquals( "Failure modes", out.get( 1 ).text() );
    }

    @Test
    void tildeFencesAreOpaqueAndCloseOnlyWithTheSameCharacterAndLength() {
        final String md = "## Before\n~~~\n## inside tilde\n```\n## still inside\n~~~\n## After\n"
                + "````\n## inside long\n```\n## still inside long\n````\n## Last\n";
        final List< HeadingOutline > out = extractor.extract( md );
        assertEquals( List.of( "Before", "After", "Last" ), out.stream().map( HeadingOutline::text ).toList() );
    }

    private List< String > texts( final String md ) {
        return extractor.extract( md ).stream().map( HeadingOutline::text ).toList();
    }

    @Test
    void fencesIndentedOneToThreeSpacesAreRecognisedAsFences() {
        for ( int indent = 1; indent <= 3; indent++ ) {
            final String pad = " ".repeat( indent );
            final String md = "## Before\n" + pad + "````\n" + "## Not a heading\n" + pad + "````\n## After\n";
            assertEquals( List.of( "Before", "After" ), texts( md ), "fence indented " + indent + " spaces" );
        }
    }

    @Test
    void fourSpaceIndentedFenceIsNotAFenceButAnIndentedCodeBlock() {
        // Four spaces makes the fence an indented code block: its body is not a heading (indented),
        // and a column-0 heading after it ends the block, so it is a real heading.
        final String md = "## Before\n    ```\n    ## Not a heading\n    ```\n## Real\n";
        assertEquals( List.of( "Before", "Real" ), texts( md ) );
        final String md2 = "    ```\n## Real\n    ```\n";
        assertEquals( List.of( "Real" ), texts( md2 ) );
    }

    @Test
    void headingAfterClosedIndentedFenceIsReported() {
        final String md = "  ```\n## Inside\n  ```\n## After the fence\n";
        assertEquals( List.of( "After the fence" ), texts( md ) );
    }

    @Test
    void closingFenceShorterThanOpenerDoesNotClose() {
        final String md = "## Before\n  ````\n## inside\n  ```\n## still inside\n  ````\n## After\n";
        assertEquals( List.of( "Before", "After" ), texts( md ) );
    }

    @Test
    void headings_indented_up_to_three_spaces_are_outlined_but_four_is_code() {
        final String md = " ## One\n  ### Two  \n   ## Three ##\n    ## NotAHeading\n\t## AlsoCode\n";
        final List< HeadingOutline > out = extractor.extract( md );
        assertEquals( 3, out.size() );
        assertEquals( new HeadingOutline( 2, "One" ), out.get( 0 ) );
        assertEquals( new HeadingOutline( 3, "Two" ), out.get( 1 ) );
        assertEquals( 2, out.get( 2 ).level() );
        assertEquals( "Three ##", out.get( 2 ).text() );
    }

    @Test
    void indented_heading_inside_an_indented_fence_is_still_skipped() {
        final String md = "  ```\n  ## Fake\n  ```\n   ## Real\n";
        assertEquals( List.of( new HeadingOutline( 2, "Real" ) ), extractor.extract( md ) );
    }
}
