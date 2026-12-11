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
}
