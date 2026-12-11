package com.wikantik.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;

/** Bug-hunt proof (A-sec): these FAIL on current main; they document YouTubeCalls regex defects. */
class YouTubeCallsRobustnessTest {

    /** CALL's alternation loop recurses per character: an unclosed call on a long line overflows the stack. */
    @Test
    void longUnclosedCallLineDoesNotOverflowTheStack() {
        final String body = "[{YouTube " + "a".repeat( 20_000 );
        assertDoesNotThrow( () -> YouTubeCalls.find( body ) );
    }

    /** INLINE_CODE's greedy-run backtracking is super-linear on a long backtick run. */
    @Test
    void longBacktickRunOnALineWithAnOpenerIsFast() {
        final String body = "[{" + "`".repeat( 20_000 );
        assertTimeoutPreemptively( Duration.ofSeconds( 2 ), () -> YouTubeCalls.find( body ) );
    }

    /** Many unclosed openers on one line must not rescan to the end of the line each time. */
    @Test
    void repeatedUnclosedOpenersAreFast() {
        final String body = "[{YouTube ".repeat( 20_000 );
        assertTimeoutPreemptively( Duration.ofSeconds( 2 ), () -> YouTubeCalls.find( body ) );
    }

    @Test
    void callInsideInlineCodeIsMaskedButOutsideIsFound() {
        final String call = "[{YouTube id='dQw4w9WgXcQ' title='T'}]()";
        org.junit.jupiter.api.Assertions.assertEquals( 1, YouTubeCalls.find( "see `" + call + "` and " + call ).size() );
        org.junit.jupiter.api.Assertions.assertEquals( 0, YouTubeCalls.find( "``" + call + "``" ).size() );
    }

    /** An opener run that closes with a shorter capture is masked from its FIRST backtick, as the old regex did. */
    @Test
    void shorterCaptureMasksFromTheFirstBacktickOfTheRun() {
        org.junit.jupiter.api.Assertions.assertEquals( "      ", YouTubeCalls.maskInlineCode( "```a``" ) );
        org.junit.jupiter.api.Assertions.assertEquals( "x" + " ".repeat( 7 ) + "y", YouTubeCalls.maskInlineCode( "x```ab``y" ) );
        // surplus (3) not shorter than the capture (2): the span can only start two backticks in
        org.junit.jupiter.api.Assertions.assertEquals( "``" + " ".repeat( 6 ), YouTubeCalls.maskInlineCode( "`````a``" ) );
    }
}
