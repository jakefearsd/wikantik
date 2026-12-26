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

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikantikHtmlSanitizerTest {

    @Test
    void keepsCalloutMarkup() {
        final String html = "<details class=\"callout callout-tip\" data-callout=\"tip\" open=\"\">"
                + "<summary class=\"callout-title\">T</summary><div class=\"callout-content\"><p>x</p></div></details>";
        final String out = WikantikHtmlSanitizer.sanitize( html );
        assertTrue( out.contains( "data-callout=\"tip\"" ), out );
        assertTrue( out.contains( "open" ), out );
        assertTrue( out.contains( "class=\"callout callout-tip\"" ), out );
    }

    @Test
    void rejectsNonWordCalloutAttributeValues() {
        final String out = WikantikHtmlSanitizer.sanitize( "<div data-callout=\"x onload=alert(1)\">y</div>" );
        assertFalse( out.contains( "data-callout" ), out );
    }

    @Test
    void keepsEmbedDataAttributes() {
        final String out = WikantikHtmlSanitizer.sanitize( "<div class=\"wiki-embed\" data-embed=\"A B\" data-section=\"H\">x</div>" );
        assertTrue( out.contains( "data-embed=\"A B\"" ), out );
        assertTrue( out.contains( "data-section=\"H\"" ), out );
    }

    @Test
    void keepsFenceEnvelopeAttributes() {
        final String out = WikantikHtmlSanitizer.sanitize( "<figure class=\"wk-fence\" data-fence=\"mermaid\" data-fence-kind=\"browser\" "
                + "data-fence-error=\"unsafe-link\"><pre class=\"wk-fence-source\"><code class=\"language-mermaid\">x</code></pre></figure>" );
        assertTrue( out.contains( "data-fence=\"mermaid\"" ), out );
        assertTrue( out.contains( "data-fence-kind=\"browser\"" ), out );
        assertTrue( out.contains( "data-fence-error=\"unsafe-link\"" ), out );
    }

    @Test
    void dropsFenceAttributesWithBadValues() {
        final String out = WikantikHtmlSanitizer.sanitize(
                "<figure data-fence-kind=\"evil\" data-fence=\"<x>\" data-fence-error=\"A B\">y</figure>" );
        assertFalse( out.contains( "data-fence" ), out );
    }

    private static final String TOKEN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    void fenceDrawingTokenSurvives() {
        final String out = WikantikHtmlSanitizer.sanitize(
                "<figure class=\"wk-fence\" data-fence=\"plantuml\" data-fence-kind=\"server\" data-fence-drawing=\""
                        + TOKEN + "." + TOKEN + "\"><pre class=\"wk-fence-source\"><code>x</code></pre></figure>" );
        assertTrue( out.contains( "data-fence-drawing=\"" + TOKEN + "." + TOKEN + "\"" ), out );
    }

    @Test
    void malformedFenceDrawingStripped() {
        for ( final String bad : new String[] { "abc", TOKEN, TOKEN + "." + TOKEN.toUpperCase(), TOKEN + "." + TOKEN + "x", "\"><script>" } ) {
            final String out = WikantikHtmlSanitizer.sanitize( "<figure data-fence-drawing=\"" + bad.replace( "\"", "&quot;" ) + "\">y</figure>" );
            assertFalse( out.contains( "data-fence-drawing" ), out );
        }
        assertFalse( WikantikHtmlSanitizer.sanitize( "<div data-fence-drawing=\"" + TOKEN + "." + TOKEN + "\">y</div>" )
                .contains( "data-fence-drawing" ) );
    }

    @Test
    void handWrittenSvgStillStripped() {
        final String out = WikantikHtmlSanitizer.sanitize( "<figure><svg onload=\"x()\"><circle r=\"1\"/></svg></figure>" );
        assertFalse( out.contains( "<svg" ), out );
        assertFalse( out.contains( "<circle" ), out );
    }

    @Test
    void keepsBlockOrdinalsAndCaretIds() {
        for ( final String tag : new String[] { "p", "li", "ul", "ol", "table", "blockquote", "div", "details", "pre", "figure" } ) {
            final String out = WikantikHtmlSanitizer.sanitize( "<" + tag + " id=\"^a-1\" data-block=\"12\">x</" + tag + ">" );
            assertTrue( out.contains( "data-block=\"12\"" ), tag + ": " + out );
            assertTrue( out.contains( "id=\"^a-1\"" ), tag + ": " + out );
        }
        final String anchor = WikantikHtmlSanitizer.sanitize( "<p>a<span id=\"^lone\" class=\"block-anchor\"></span></p>" );
        assertTrue( anchor.contains( "id=\"^lone\"" ), anchor );
    }

    @Test
    void dropsBadBlockOrdinals() {
        assertFalse( WikantikHtmlSanitizer.sanitize( "<p data-block=\"1 onload=x\">y</p>" ).contains( "data-block" ) );
        assertFalse( WikantikHtmlSanitizer.sanitize( "<p data-block=\"-1\">y</p>" ).contains( "data-block" ) );
        assertFalse( WikantikHtmlSanitizer.sanitize( "<span data-block=\"1\">y</span>" ).contains( "data-block" ) );
        // data-task arrives with its consumer (Phase 3); until then it is not let through
        assertFalse( WikantikHtmlSanitizer.sanitize( "<li data-task=\"1\">y</li>" ).contains( "data-task" ) );
    }

    @Test
    void keepsTheMarkElementOfAHighlight() {
        assertEquals( "<p>a <mark>b <strong>c</strong></mark></p>",
                WikantikHtmlSanitizer.sanitize( "<p>a <mark>b <strong>c</strong></mark></p>" ) );
    }

    /** GHSA-3473-5gxv-83qc: each li start tag walked every unclosed svg before it, so this page took over ten seconds. */
    @Test
    void unclosedSvgTagsBeforeListItemsCostOnePass() {
        final String html = "<svg>".repeat( 128_000 ) + "<li>".repeat( 128_000 );
        assertTimeoutPreemptively( Duration.ofSeconds( 5 ), () -> WikantikHtmlSanitizer.sanitize( html ) );
    }
}
