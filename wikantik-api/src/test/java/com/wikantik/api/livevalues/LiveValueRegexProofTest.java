package com.wikantik.api.livevalues;

import com.wikantik.api.livevalues.LiveValueExpander.Resolution;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** Bug-hunt proof (A-sec): FAILS on current main with StackOverflowError in MarkdownCodeScanner.PREFIX. */
class LiveValueRegexProofTest {

    @Test
    void deeplyQuotedLongLineDoesNotOverflowTheStack() {
        final String body = "{{wiki:articles}}\n" + "> ".repeat( 20_000 ) + "x";
        assertDoesNotThrow( () -> LiveValueExpander.expandBody( body, n -> new Resolution.Unknown() ) );
    }

    /** The prefix whitespace is the regex \\s, not every Unicode space: after an NBSP-led line a 4-space line is indented code. */
    @Test
    void onlyRegexWhitespaceCountsInThePrefix() {
        final String body = "\u00a0- a\n\n    {{wiki:articles}}\n";
        final String out = LiveValueExpander.expandBody( body, n -> new Resolution.Unknown() );
        org.junit.jupiter.api.Assertions.assertEquals( body, out, "indented code is not expanded" );
    }
}
