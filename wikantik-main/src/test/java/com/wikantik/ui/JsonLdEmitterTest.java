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
package com.wikantik.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Targeted tests for {@link JsonLdEmitter} branches with no prior coverage:
 * multi-entry {@code relatedLink} comma separation, a null-cluster breadcrumb,
 * and the {@code jsonStr} escape table (backslash/quote/control chars).
 */
class JsonLdEmitterTest {

    private static final String BASE_URL = "http://example.com";
    private static final String APP_NAME = "Wikantik";

    // ---- appendRelatedLinks: comma separates 2+ entries ----

    @Test
    void multipleRelatedLinksAreCommaSeparated() {
        final String body = "---\ntype: article\nrelated: [PageA, PageB]\n---\n# P\n\nBody.\n";
        final PageSeoModel model = PageSeoModel.from( "P", body, BASE_URL, APP_NAME, null );
        final String json = JsonLdEmitter.buildMainJsonLd( model );
        // jsonStr also escapes '/' as '\/', so the expected fragment mirrors that.
        assertTrue( json.contains( "\"relatedLink\":[\"http:\\/\\/example.com\\/wiki\\/PageA\",\"http:\\/\\/example.com\\/wiki\\/PageB\"]" ),
                "expected comma-separated relatedLink entries; got: " + json );
    }

    @Test
    void breadcrumbHomeItemIsTheSiteRoot() {
        final String json = JsonLdEmitter.buildBreadcrumbJsonLd( "P", BASE_URL, BASE_URL + "/wiki/P", "c" );
        assertTrue( json.contains( "\"name\":\"Home\",\"item\":\"http:\\/\\/example.com\\/\"" ),
                "Home breadcrumb must be {base}/; got: " + json );
    }

    // ---- jsonStr: null input renders as an empty JSON string ----

    @Test
    void breadcrumbWithNullClusterRendersEmptyStringForThatField() {
        final String json = JsonLdEmitter.buildBreadcrumbJsonLd( "P", BASE_URL, BASE_URL + "/wiki/P", null );
        // jsonStr also escapes '/' as '\/', so the expected fragment mirrors that.
        assertTrue( json.contains( "\"name\":\"\",\"item\":\"http:\\/\\/example.com\\/wiki\\/null\"" ),
                "a null cluster should render as an empty JSON string; got: " + json );
    }

    // ---- jsonStr: escape table for backslash, quote, newline, CR, tab, and other control chars ----

    @Test
    void jsonStrEscapesBackslashQuoteAndWhitespaceControlChars() {
        final String weirdName = "Weird\\Name\"With\nNewline\rCR\tTab";
        final String json = JsonLdEmitter.buildBreadcrumbJsonLd( weirdName, BASE_URL, BASE_URL + "/wiki/x", "cluster" );
        assertTrue( json.contains( "Weird\\\\Name\\\"With\\nNewline\\rCR\\tTab" ),
                "expected escaped backslash/quote/newline/CR/tab; got: " + json );
    }

    @Test
    void jsonStrEscapesOtherControlCharsAsUnicodeSequence() {
        // \u0001 (SOH) is a control char with no dedicated escape — falls to the \\uXXXX branch.
        final String weirdName = "Ctrl\u0001Char";
        final String json = JsonLdEmitter.buildBreadcrumbJsonLd( weirdName, BASE_URL, BASE_URL + "/wiki/x", "cluster" );
        assertTrue( json.contains( "Ctrl\\u0001Char" ), "expected \\u0001 escape; got: " + json );
    }

    // ---- YouTube videos announced as VideoObject on the Article ----

    private static String pageWith( final String call ) {
        return "---\ntype: article\n---\n# P\n\n" + call + "\n";
    }

    @Test
    void youtubeCallWithUploadedBecomesVideoObject() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith(
                "[{YouTube id='dQw4w9WgXcQ' title='A talk' uploaded='2026-11-30'}]()" ), BASE_URL, APP_NAME, null );
        final String json = JsonLdEmitter.buildMainJsonLd( model );
        assertTrue( json.contains( "\"video\":[{\"@type\":\"VideoObject\",\"name\":\"A talk\"" ), json );
        assertTrue( json.contains( "\"thumbnailUrl\":\"https:\\/\\/i.ytimg.com\\/vi\\/dQw4w9WgXcQ\\/hqdefault.jpg\"" ), json );
        assertTrue( json.contains( "\"uploadDate\":\"2026-11-30\"" ), json );
        assertTrue( json.contains( "\"embedUrl\":\"https:\\/\\/www.youtube.com\\/embed\\/dQw4w9WgXcQ\"" ), json );
        assertTrue( json.contains( "\"url\":\"https:\\/\\/www.youtube.com\\/watch?v=dQw4w9WgXcQ\"" ), json );
    }

    @Test
    void youtubeCallWithoutUploadedAddsNoVideoObject() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith(
                "[{YouTube id='dQw4w9WgXcQ' title='A talk'}]()" ), BASE_URL, APP_NAME, null );
        assertFalse( JsonLdEmitter.buildMainJsonLd( model ).contains( "VideoObject" ) );
    }

    @Test
    void youtubeTitleCannotBreakOutOfJsonOrScript() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith(
                "[{YouTube id='dQw4w9WgXcQ' title='Say \"hi\" </script><b>' uploaded='2026-11-30'}]()" ),
                BASE_URL, APP_NAME, null );
        final String json = JsonLdEmitter.buildMainJsonLd( model );
        assertFalse( json.contains( "</script>" ), json );
        assertTrue( json.contains( "Say \\\"hi\\\" \\u003c\\/script\\u003e\\u003cb\\u003e" ), json );
    }

    @Test
    void videoObjectUrlIsThePlainWatchAddressEvenWithStart() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith(
                "[{YouTube id='dQw4w9WgXcQ' title='A talk' start='90' uploaded='2026-11-30'}]()" ), BASE_URL, APP_NAME, null );
        final String json = JsonLdEmitter.buildMainJsonLd( model );
        assertTrue( json.contains( "\"url\":\"https:\\/\\/www.youtube.com\\/watch?v=dQw4w9WgXcQ\"" ), json );
        assertFalse( json.contains( "&t=" ), json );
    }

    @Test
    void twoDatedVideosGiveAVideoArrayInPageOrder() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith(
                "[{YouTube id='aaaaaaaaaaa' title='First' uploaded='2026-11-30'}]()\n\n"
                + "[{YouTube id='bbbbbbbbbbb' title='Second' uploaded='2026-12-01'}]()" ), BASE_URL, APP_NAME, null );
        final String json = JsonLdEmitter.buildMainJsonLd( model );
        final int first = json.indexOf( "\"name\":\"First\"" );
        final int second = json.indexOf( "\"name\":\"Second\"" );
        assertTrue( first > 0 && second > first, json );
        assertEquals( 2, json.split( "\"@type\":\"VideoObject\"", -1 ).length - 1, json );
        assertTrue( json.contains( "}," + "{\"@type\":\"VideoObject\",\"name\":\"Second\"" ), json );
        assertTrue( json.contains( "\"video\":[" ), json );
    }

    @Test
    void pageWithNoVideosHasNoVideoKey() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith( "Just text." ), BASE_URL, APP_NAME, null );
        assertFalse( JsonLdEmitter.buildMainJsonLd( model ).contains( "\"video\"" ) );
    }

    @Test
    void angleBracketsInAnyStringAreEscapedSoNoCommentOrScriptTagSurvives() {
        final PageSeoModel model = PageSeoModel.from( "P", pageWith(
                "[{YouTube id='dQw4w9WgXcQ' title='x <!--<script> y' uploaded='2026-11-30'}]()" ), BASE_URL, APP_NAME, null );
        final String json = JsonLdEmitter.buildMainJsonLd( model );
        assertFalse( json.contains( "<" ), json );
        assertFalse( json.contains( ">" ), json );
        assertTrue( json.contains( "x \\u003c!--\\u003cscript\\u003e y" ), json );
        final PageSeoModel summarised = PageSeoModel.from( "P",
                "---\ntype: article\nsummary: \"a <!-- b\"\n---\n# P\n\nBody\n", BASE_URL, APP_NAME, null );
        final String json2 = JsonLdEmitter.buildMainJsonLd( summarised );
        assertFalse( json2.contains( "<!--" ), json2 );
        assertTrue( json2.contains( "\\u003c!--" ), json2 );
    }
}
