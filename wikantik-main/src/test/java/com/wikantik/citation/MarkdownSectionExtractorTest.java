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
package com.wikantik.citation;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MarkdownSectionExtractorTest {

    private final MarkdownSectionExtractor ex = new MarkdownSectionExtractor();
    private static final String BODY =
          "# Deploy\n"
        + "intro line\n"
        + "## Rollback Steps\n"
        + "Always drain the queue before rollback.\n"
        + "Then flip the flag.\n"
        + "## Other\n"
        + "unrelated\n";

    @Test
    void returnsTextUnderMatchedHeadingPath() {
        final Optional< String > s = ex.sectionText( BODY, "Deploy > Rollback Steps" );
        assertTrue( s.isPresent() );
        assertTrue( s.get().contains( "Always drain the queue before rollback" ) );
        assertTrue( s.get().contains( "Then flip the flag" ) );
        assertFalse( s.get().contains( "unrelated" ) );
    }

    @Test
    void emptyHeadingPathReturnsWholeBody() {
        assertTrue( ex.sectionText( BODY, "" ).orElse( "" ).contains( "unrelated" ) );
    }

    @Test
    void unknownHeadingPathIsEmpty() {
        assertTrue( ex.sectionText( BODY, "Deploy > Nonexistent" ).isEmpty() );
    }

    @Test
    void aHashCommentInsideACodeFenceDoesNotEndTheSection() {
        final String body = "## Setup\nInstall it:\n```bash\n# install\napt install foo\n```\n"
            + "Then restart the service.\n## Other\nx\n";
        final String s = ex.sectionText( body, "Setup" ).orElseThrow();
        assertTrue( s.contains( "Then restart the service" ), s );
    }

    @Test
    void aFencedHashLineIsNotAHeadingInThePath() {
        final String body = "## Setup\n```\n# Fake\n```\n### Real\ntext\n";
        assertTrue( ex.sectionText( body, "Setup > Real" ).isPresent() );
        assertTrue( ex.sectionText( body, "Setup > Fake" ).isEmpty() );
    }

    @Test
    void aHeadingEndingInHashKeepsItInTheTitle() {
        final String body = "## C#\nManaged language.\n## Other\nx\n";
        assertTrue( ex.sectionText( body, "C#" ).orElse( "" ).contains( "Managed language" ) );
    }

    @Test
    void aClosingHashSequenceIsStillStripped() {
        final String body = "## Closed ##\nbody text\n";
        assertTrue( ex.sectionText( body, "Closed" ).orElse( "" ).contains( "body text" ) );
    }

    @Test
    void anInfoStringLineDoesNotCloseAnOpenFence() {
        final String body = "# Doc\n## Code\nbefore\n```\n```python\n## not a heading\n```\nafter fence\n## Next\nother\n";
        final String s = ex.sectionText( body, "Doc > Code" ).orElseThrow();
        assertTrue( s.contains( "## not a heading" ), s );
        assertTrue( s.contains( "after fence" ), s );
        assertFalse( s.contains( "other" ), s );
    }

    @Test
    void aBacktickFenceWithABacktickInItsInfoStringIsNotAnOpener() {
        final String body = "# Doc\n## Code\n``` a`b\n## Real\nbody\n";
        assertTrue( ex.sectionText( body, "Doc > Code" ).orElseThrow().contains( "``` a`b" ) );
        assertTrue( ex.sectionText( body, "Doc > Real" ).isPresent(), "the heading after a non-fence line is a heading" );
    }

    @Test
    void aTildeFenceIsOpaqueAndAShorterOrMismatchedCloserDoesNotEndIt() {
        final String body = "# Doc\n## Code\n~~~~\n```\n~~~\n## inside\n~~~~\nafter\n## Next\n";
        final String s = ex.sectionText( body, "Doc > Code" ).orElseThrow();
        assertTrue( s.contains( "## inside" ), s );
        assertTrue( s.contains( "after" ), s );
        assertFalse( s.contains( "Next" ), s );
    }
}
