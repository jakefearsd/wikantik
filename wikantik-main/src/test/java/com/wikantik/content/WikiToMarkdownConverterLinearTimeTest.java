package com.wikantik.content;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Bug-hunt proof (A-sec): FAILS on current main; WikiInlineConverter patterns rescan to the end from every opener. */
class WikiToMarkdownConverterLinearTimeTest {

    @Test
    void unclosedPluginOpenersConvertInLinearTime() {
        final String s = "[{".repeat( 20_000 ); // 40k chars measured: ~5s; 20k: ~1.2s; ratio ~4x per doubling
        assertTimeoutPreemptively( Duration.ofMillis( 500 ), () -> WikiToMarkdownConverter.convert( s ) );
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource( strings = { "[{", "[a|", "[a", "{{", "[a|b", "[{x}" } )
    void unclosedOpenersScaleLinearly( final String unit ) {
        // a leading "a": a line starting with "{{{" is a code fence and never reaches the inline converter
        final String small = "a" + unit.repeat( 20_000 );
        final String large = "a" + unit.repeat( 40_000 );
        WikiToMarkdownConverter.convert( unit.repeat( 2_000 ) ); // warm up
        final long t1 = time( small );
        final long t2 = time( large );
        org.junit.jupiter.api.Assertions.assertTrue( t2 < 3_000, unit + " at 40k openers took " + t2 + " ms" );
        org.junit.jupiter.api.Assertions.assertTrue( t2 < 3 * Math.max( t1, 50 ) + 100,
                unit + " scaled super-linearly: 20k=" + t1 + " ms, 40k=" + t2 + " ms" );
    }

    private static long time( final String s ) {
        final long t0 = System.nanoTime();
        WikiToMarkdownConverter.convert( s );
        return ( System.nanoTime() - t0 ) / 1_000_000;
    }

    @Test
    void validInlineSyntaxStillConverts() {
        org.junit.jupiter.api.Assertions.assertEquals(
                "a [{Plugin x=1}]() b [t](url) c [Page]() d `code` e",
                WikiToMarkdownConverter.convert( "a [{Plugin x=1}] b [t|url] c [Page] d {{code}} e" ).markdown() );
    }

    @Test
    void edgeShapesBehaveAsBefore() {
        // {{}} is not code (body needs a char); [{ with no close left alone; [a|] needs text after the bar
        org.junit.jupiter.api.Assertions.assertEquals( "{{}} [{x [a|]", WikiToMarkdownConverter.convert( "{{}} [{x [a|]" ).markdown() );
        org.junit.jupiter.api.Assertions.assertEquals( "[a[b](c)", WikiToMarkdownConverter.convert( "[a[b|c]" ).markdown() );
    }
}
