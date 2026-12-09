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
package com.wikantik.rest;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class ReaderEventsTest {

    @Test
    void searchPerformedCarriesTheContractFields() throws Exception {
        final List< Map< String, String > > out = ReaderEventCapture.capture(
                () -> ReaderEvents.searchPerformed( "  hybrid \t  retrieval\n tuning ", 7, "spa" ) );
        assertEquals( 1, out.size(), out.toString() );
        final Map< String, String > e = out.get( 0 );
        assertEquals( "search_performed", e.get( "event.action" ) );
        assertEquals( "hybrid retrieval tuning", e.get( "search.query" ) );
        assertEquals( "7", e.get( "search.results" ) );
        assertEquals( "spa", e.get( "search.surface" ) );
    }

    @Test
    void searchQueryIsCutTo200Characters() throws Exception {
        final List< Map< String, String > > out = ReaderEventCapture.capture(
                () -> ReaderEvents.searchPerformed( "x".repeat( 450 ), 0, "api" ) );
        assertEquals( 200, out.get( 0 ).get( "search.query" ).length() );
        assertEquals( "0", out.get( 0 ).get( "search.results" ) );
    }

    @Test
    void pageNotFoundCarriesTheContractFields() throws Exception {
        final List< Map< String, String > > out = ReaderEventCapture.capture(
                () -> ReaderEvents.pageNotFound( "Missing", "/api/pages/Missing", "https://example.com/x" ) );
        assertEquals( 1, out.size(), out.toString() );
        final Map< String, String > e = out.get( 0 );
        assertEquals( "page_not_found", e.get( "event.action" ) );
        assertEquals( "Missing", e.get( "wiki.page" ) );
        assertEquals( "/api/pages/Missing", e.get( "url.path" ) );
        assertEquals( "https://example.com/x", e.get( "http.request.referrer" ) );
    }

    @Test
    void blankOrNullReferrerIsOmitted() throws Exception {
        final List< Map< String, String > > out = ReaderEventCapture.capture( () -> {
            ReaderEvents.pageNotFound( "A", "/a", null );
            ReaderEvents.pageNotFound( "B", "/b", "   " );
        } );
        assertEquals( 2, out.size() );
        assertFalse( out.get( 0 ).containsKey( "http.request.referrer" ) );
        assertFalse( out.get( 1 ).containsKey( "http.request.referrer" ) );
    }

    @Test
    void pageAndPathAndReferrerAreCut() throws Exception {
        final Map< String, String > e = ReaderEventCapture.capture(
                () -> ReaderEvents.pageNotFound( "p".repeat( 300 ), "u".repeat( 900 ), "r".repeat( 900 ) ) ).get( 0 );
        assertEquals( 200, e.get( "wiki.page" ).length() );
        assertEquals( 500, e.get( "url.path" ).length() );
        assertEquals( 500, e.get( "http.request.referrer" ).length() );
    }

    @Test
    void neverThrowsOnNulls() {
        assertDoesNotThrow( () -> ReaderEvents.searchPerformed( null, 0, null ) );
        assertDoesNotThrow( () -> ReaderEvents.pageNotFound( null, null, null ) );
    }
}
