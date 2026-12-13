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
package com.wikantik.extractcli.apiref;

import com.wikantik.extractcli.apiref.CatalogueModel.Area;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiReferenceRendererTest {

    private static List< Area > tiny() throws Exception {
        final Path dir = Path.of( ApiReferenceRendererTest.class.getResource( "/apiref/tiny" ).toURI() );
        return CatalogueLoader.load( dir );
    }

    private static String golden() throws IOException {
        try ( InputStream in = ApiReferenceRendererTest.class.getResourceAsStream( "/apiref/golden-tiny.md" ) ) {
            return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
        }
    }

    @Test
    void tiny_catalogue_renders_to_the_golden_page() throws Exception {
        assertEquals( golden(), ApiReferenceRenderer.render( tiny() ) );
    }

    @Test
    void output_is_deterministic() throws Exception {
        assertEquals( ApiReferenceRenderer.render( tiny() ), ApiReferenceRenderer.render( tiny() ) );
    }

    @Test
    void summary_fits_the_search_snippet_window() {
        final int length = ApiReferenceRenderer.SUMMARY.length();
        assertTrue( length >= 50 && length <= 160, "summary is " + length + " characters" );
    }

    @Test
    void canonical_id_is_a_ulid() {
        assertTrue( ApiReferenceRenderer.CANONICAL_ID.matches( "[0-9A-HJKMNP-TV-Z]{26}" ) );
    }

    @Test
    void every_endpoint_heading_is_method_and_path_in_backticks() throws Exception {
        final Matcher h3 = Pattern.compile( "(?m)^### (.*)$" ).matcher( ApiReferenceRenderer.render( tiny() ) );
        int count = 0;
        while ( h3.find() ) {
            assertTrue( h3.group( 1 ).matches( "`(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS) /\\S*`" ), h3.group( 1 ) );
            count++;
        }
        assertEquals( 2, count );
    }

    @Test
    void every_code_block_follows_a_caption_line() throws Exception {
        final String[] lines = ApiReferenceRenderer.render( tiny() ).split( "\n", -1 );
        boolean inside = false;
        for ( int i = 0; i < lines.length; i++ ) {
            if ( !lines[ i ].startsWith( "```" ) ) {
                continue;
            }
            if ( !inside ) {
                assertEquals( "", lines[ i - 1 ], "a blank line separates the caption from the fence at line " + ( i + 1 ) );
                assertTrue( lines[ i - 2 ].endsWith( ":" ), "caption line before the fence at line " + ( i + 1 ) );
            }
            inside = !inside;
        }
        assertFalse( inside, "unbalanced code fence" );
    }

    @Test
    void index_links_resolve_to_the_reader_anchors() throws Exception {
        final String page = ApiReferenceRenderer.render( tiny() );
        assertTrue( page.contains( "[`/api/pages/{name}`](#delete-apipagesname)" ) );
        assertTrue( page.contains( "[`/api/search`](#get-apisearch)" ) );
    }

    @Test
    void anchors_follow_the_reader_slug_and_suffix_repeats() {
        assertEquals( "get-apisearch", HeadingAnchors.slugify( "GET /api/search" ) );
        assertEquals( "iv-search-retrieval-quality", HeadingAnchors.slugify( "IV. Search & Retrieval Quality" ) );
        final HeadingAnchors anchors = new HeadingAnchors();
        assertEquals( "pages", anchors.next( "Pages" ) );
        assertEquals( "pages-2", anchors.next( "Pages" ) );
        assertEquals( "pages-3", anchors.next( "pages" ) );
    }

    @Test
    void table_cells_cannot_break_the_table() {
        assertEquals( "a\\|b c", ApiReferenceRenderer.cell( " a|b\nc " ) );
    }

    @Test
    void non_json_example_response_is_fenced_as_text() throws Exception {
        final Path dir = java.nio.file.Files.createTempDirectory( "apiref-text" );
        java.nio.file.Files.writeString( dir.resolve( "a.json" ), CatalogueLoaderTest.area( "A", 1,
                CatalogueLoaderTest.endpoint( "GET", "/api/a" ).replace( "}", ",\"example\":{\"request\":\"curl x\","
                        + "\"response\":\"plain text\"}}" ) ) );

        final String page = ApiReferenceRenderer.render( CatalogueLoader.load( dir ) );

        assertTrue( page.contains( "Example response:\n\n```text\nplain text\n```" ) );
    }

    @Test
    void a_body_containing_backticks_gets_a_longer_fence() throws Exception {
        final Path dir = java.nio.file.Files.createTempDirectory( "apiref-fence" );
        java.nio.file.Files.writeString( dir.resolve( "a.json" ), CatalogueLoaderTest.area( "A", 1,
                CatalogueLoaderTest.endpoint( "GET", "/api/a" ).replace( "}", ",\"example\":{\"request\":\"curl x\","
                        + "\"response\":\"```\\ninner\\n```\"}}" ) ) );

        final String page = ApiReferenceRenderer.render( CatalogueLoader.load( dir ) );

        assertTrue( page.contains( "````text\n```\ninner\n```\n````\n" ), page );
    }

    @Test
    void json_object_example_keeps_null_members() throws Exception {
        final Path dir = java.nio.file.Files.createTempDirectory( "apiref-null" );
        java.nio.file.Files.writeString( dir.resolve( "a.json" ), CatalogueLoaderTest.area( "A", 1,
                CatalogueLoaderTest.endpoint( "GET", "/api/a" ).replace( "}", ",\"example\":{\"request\":\"curl x\","
                        + "\"response\":{\"prompt\":null,\"n\":1}}}" ) ) );

        final String page = ApiReferenceRenderer.render( CatalogueLoader.load( dir ) );

        assertTrue( page.contains( "```json\n{\n  \"prompt\": null,\n  \"n\": 1\n}\n```" ), page );
    }
}
