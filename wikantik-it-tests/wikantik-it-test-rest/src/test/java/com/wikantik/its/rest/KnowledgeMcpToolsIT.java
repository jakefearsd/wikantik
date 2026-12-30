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
package com.wikantik.its.rest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wire-level IT for the {@code /knowledge-mcp} read tool surface.
 * Before this class existed only {@code read_pages} was exercised over
 * the wire — every other knowledge tool was unit-only.
 *
 * <p>Coverage targets:</p>
 * <ul>
 *   <li>{@code list_clusters} — envelope shape with {@code clusters} + {@code count}.</li>
 *   <li>{@code list_tags} — envelope, {@code min_pages} filter is non-error.</li>
 *   <li>{@code list_pages} — envelope, paging arguments are honored.</li>
 *   <li>{@code list_pages_by_filter} — envelope shape.</li>
 *   <li>{@code list_metadata_values} — envelope shape.</li>
 *   <li>{@code get_page} — happy path returns a name; missing page returns {@code exists:false}.</li>
 *   <li>{@code get_page_for_agent} — missing canonical_id is a tool error.</li>
 * </ul>
 */
public class KnowledgeMcpToolsIT {

    private static String baseUrl;
    private static McpSyncClient mcp;

    @BeforeAll
    static void setUp() {
        baseUrl = System.getProperty( "it-wikantik.base.url", "http://localhost:18080/wikantik-it-test-rest" );
        final String prefix = baseUrl.endsWith( "/" ) ? baseUrl : baseUrl + "/";
        final HttpClientStreamableHttpTransport transport =
                HttpClientStreamableHttpTransport.builder( prefix )
                        .endpoint( "knowledge-mcp" )
                        .connectTimeout( Duration.ofSeconds( 15 ) )
                        .build();
        mcp = McpClient.sync( transport )
                .clientInfo( new McpSchema.Implementation( "wikantik-it-knowledge-mcp", "1.0.0" ) )
                .requestTimeout( Duration.ofSeconds( 30 ) )
                .initializationTimeout( Duration.ofSeconds( 30 ) )
                .build();
        mcp.initialize();
    }

    @AfterAll
    static void tearDown() {
        if ( mcp != null ) {
            mcp.close();
        }
    }

    // ---- shared helpers ----

    private static JsonObject callSuccess( final String tool, final Map< String, Object > args ) {
        final McpSchema.CallToolResult result = mcp.callTool( new McpSchema.CallToolRequest( tool, args ) );
        assertFalse( Boolean.TRUE.equals( result.isError() ),
                tool + " must not return an error result: " + textBody( result ) );
        assertStructuredContentIsAnObject( tool, result );
        return parseFirstText( result );
    }

    /** MCP allows only an object as structuredContent; a client that validates answers refuses anything else. */
    private static void assertStructuredContentIsAnObject( final String tool, final McpSchema.CallToolResult result ) {
        final Object structured = result.structuredContent();
        assertTrue( structured == null || structured instanceof Map,
                tool + " must send an object or nothing as structuredContent: " + structured );
    }

    private static JsonObject callExpectError( final String tool, final Map< String, Object > args ) {
        final McpSchema.CallToolResult result = mcp.callTool( new McpSchema.CallToolRequest( tool, args ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ),
                tool + " must surface isError=true: " + textBody( result ) );
        return parseFirstText( result );
    }

    /**
     * Asserts the call fails and returns its raw text body.
     *
     * <p>Since mcp-sdk 2.0.0 a call omitting a schema-required property is rejected by
     * the SDK's own input validator, before the tool's {@code execute()} runs. That
     * rejection is plain text ("… input validation failed: … required property 'x' not
     * found"), not one of our JSON error envelopes, so a test that only needs to see the
     * offending field named must not try to parse it as JSON.
     */
    private static String callExpectErrorText( final String tool, final Map< String, Object > args ) {
        final McpSchema.CallToolResult result = mcp.callTool( new McpSchema.CallToolRequest( tool, args ) );
        assertTrue( Boolean.TRUE.equals( result.isError() ),
                tool + " must surface isError=true: " + textBody( result ) );
        return textBody( result );
    }

    private static String textBody( final McpSchema.CallToolResult result ) {
        if ( result == null || result.content() == null || result.content().isEmpty() ) {
            return "<no content>";
        }
        final McpSchema.Content first = result.content().get( 0 );
        return first instanceof McpSchema.TextContent tc ? tc.text() : "<not text>";
    }

    private static JsonObject parseFirstText( final McpSchema.CallToolResult result ) {
        final String text = textBody( result );
        if ( text.isEmpty() || "<no content>".equals( text ) ) {
            return new JsonObject();
        }
        final JsonElement parsed = JsonParser.parseString( text );
        return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
    }

    // ---- list_clusters ----

    @Test
    void listClusters_returnsClustersAndCount() {
        final JsonObject body = callSuccess( "list_clusters", Map.of() );
        assertTrue( body.has( "clusters" ),
                "list_clusters must include 'clusters': " + body );
        assertTrue( body.has( "count" ),
                "list_clusters must include 'count': " + body );
        assertTrue( body.get( "clusters" ).isJsonArray(),
                "clusters must be a JSON array: " + body );
        // count must equal the array length so callers can short-circuit pagination.
        final int reported = body.get( "count" ).getAsInt();
        final int actual = body.getAsJsonArray( "clusters" ).size();
        assertEquals( actual, reported,
                "list_clusters count must equal clusters.length: reported=" + reported + " actual=" + actual );
    }

    // ---- list_tags ----

    @Test
    void listTags_acceptsMinPagesFilter() {
        final JsonObject zero = callSuccess( "list_tags", Map.of( "min_pages", 1 ) );
        assertNotNull( zero, "list_tags envelope must not be null" );
        // The tool should expose either a "tags" array or a "count" / "total" field.
        final boolean recognizable = zero.has( "tags" ) || zero.has( "count" ) || zero.has( "total" );
        assertTrue( recognizable,
                "list_tags response must contain a tags / count / total field: " + zero );

        // A very large min_pages should still succeed (returning an empty list).
        final JsonObject huge = callSuccess( "list_tags", Map.of( "min_pages", 9999 ) );
        assertNotNull( huge, "list_tags(min_pages=9999) must not error" );
    }

    // ---- list_pages ----

    @Test
    void listPages_pagingArgumentsHonored() {
        final JsonObject first = callSuccess( "list_pages",
                Map.of( "limit", 3, "offset", 0 ) );
        assertNotNull( first, "list_pages envelope must not be null" );
        assertTrue( first.has( "pages" ) || first.has( "results" ) || first.has( "count" ),
                "list_pages must expose pages / results / count: " + first );

        // Out-of-range offset must still succeed.
        final JsonObject far = callSuccess( "list_pages",
                Map.of( "limit", 1, "offset", 100000 ) );
        assertNotNull( far, "list_pages(offset=100000) must not error" );
    }

    // ---- list_pages_by_filter ----

    @Test
    void listPagesByFilter_returnsEnvelope() {
        final JsonObject body = callSuccess( "list_pages_by_filter", Map.of() );
        assertNotNull( body, "envelope must not be null" );
        // The result must expose a list of pages or an explicit count — accept
        // any of the shapes the tool may produce.
        final boolean recognisable = body.has( "pages" )
                || body.has( "results" )
                || body.has( "count" )
                || body.has( "data" );
        assertTrue( recognisable,
                "list_pages_by_filter must expose pages/results/count/data: " + body );
    }

    /** The whole wiki, listed the way an agent does it: no answer is too large for its client, and no page comes twice. */
    @Test
    void listPagesByFilter_pagesThroughTheWholeWikiInAnswersAClientCanShow() {
        final java.util.Set< String > seen = new java.util.HashSet<>();
        final Map< String, Object > args = new java.util.HashMap<>( Map.of( "limit", 1000 ) );
        for ( int calls = 0; calls < 100; calls++ ) {
            final JsonObject body = callSuccess( "list_pages_by_filter", args );
            assertTrue( body.toString().length() <= 45_000, "answer of " + body.toString().length() + " characters" );
            body.getAsJsonArray( "pages" ).forEach( p -> {
                final String id = p.getAsJsonObject().get( "canonicalId" ).getAsString();
                assertTrue( seen.add( id ), "listed twice: " + p );
            } );
            if ( !body.has( "nextCursor" ) ) {
                assertFalse( seen.isEmpty(), "no page listed" );
                return;
            }
            args.put( "cursor", body.get( "nextCursor" ).getAsString() );
        }
        org.junit.jupiter.api.Assertions.fail( "the list never ended after " + seen.size() + " pages" );
    }

    // ---- list_metadata_values ----

    @Test
    void listMetadataValues_returnsEnvelopeForKnownField() {
        // 'tags' is one of the supported metadata fields; even on an empty
        // corpus the tool must return a valid envelope.
        final JsonObject body = callSuccess( "list_metadata_values",
                Map.of( "field", "tags" ) );
        assertNotNull( body, "envelope must not be null" );
        final boolean recognisable = body.has( "values" ) || body.has( "results" )
                || body.has( "count" ) || body.has( "data" );
        assertTrue( recognisable,
                "list_metadata_values must expose values/results/count/data: " + body );
    }

    // ---- get_page ----

    @Test
    void getPage_happyPathForMainIncludesName() {
        // Main is always present in the seed corpus.
        final JsonObject body = callSuccess( "get_page",
                Map.of( "slug", "Main" ) );
        assertNotNull( body, "envelope must not be null" );
        // Tool returns either a flat record or wraps it; just confirm Main
        // appears somewhere.
        assertTrue( body.toString().contains( "Main" ),
                "get_page(Main) must reference Main in its response: " + body );
    }

    @Test
    void getPage_missingPageMarksExistsFalse() {
        final JsonObject body = callSuccess( "get_page",
                Map.of( "slug", "PageThatDefinitelyDoesNotExist123" ) );
        assertNotNull( body, "envelope must not be null" );
        // Expected shape per GetPageTool javadoc: {exists:false, pageName}
        if ( body.has( "exists" ) ) {
            assertFalse( body.get( "exists" ).getAsBoolean(),
                    "missing page must set exists=false: " + body );
        } else {
            // Tool may also surface an error field rather than the exists flag.
            assertTrue( body.has( "error" ) || body.toString().contains( "not" ),
                    "missing-page response must signal absence somehow: " + body );
        }
    }

    // ---- assemble_bundle ----

    @Test
    void assembleBundle_answersTheGroupedShapeAsTextOnly() {
        final McpSchema.CallToolResult result = mcp.callTool( new McpSchema.CallToolRequest( "assemble_bundle",
                Map.of( "query", "Main page of the wiki", "maxSections", 3 ) ) );
        final String text = textBody( result );
        assertFalse( Boolean.TRUE.equals( result.isError() ), "assemble_bundle must not error: " + text );
        assertNull( result.structuredContent(), "assemble_bundle is text only: " + result.structuredContent() );
        final JsonObject body = JsonParser.parseString( text ).getAsJsonObject();
        assertTrue( body.has( "query" ), "query echoed: " + text );
        assertTrue( body.has( "coverage" ) && body.getAsJsonObject( "coverage" ).has( "confidence" ),
                "coverage.confidence present: " + text );
        assertTrue( body.has( "pages" ) && body.get( "pages" ).isJsonArray(), "pages array present: " + text );
        assertFalse( body.has( "sections" ), "no top-level sections: " + text );
        assertFalse( text.contains( "\\u003d" ), "'=' is not HTML-escaped: " + text );
    }

    @Test
    void assembleBundle_refusesAnUnknownCite() {
        final String body = callExpectErrorText( "assemble_bundle",
                Map.of( "query", "Main page of the wiki", "cite", "compact" ) );
        assertTrue( body.contains( "cite" ), "the refusal names the cite argument: " + body );
    }

    // ---- get_page_for_agent ----

    @Test
    void getPageForAgent_missingCanonicalIdIsAnError() {
        // canonical_id is required per the schema. Calling without it must
        // produce a wire-level error result, not a 200 with malformed body.
        final String body = callExpectErrorText( "get_page_for_agent", Map.of() );
        assertTrue( body.toLowerCase().contains( "canonical_id" ),
                "missing canonical_id error must cite the field: " + body );
    }

    // ---- get_ontology / sparql_query (Phase 4) ----

    @Test
    void getOntology_returnsFormalTBox() {
        final JsonObject body = callSuccess( "get_ontology", Map.of() );
        assertTrue( body.has( "classes" ) && body.has( "objectProperties" ),
                "get_ontology must return classes + objectProperties: " + body );
        final String s = body.toString();
        assertTrue( s.contains( "Hub" ) && s.contains( "Article" ),
                "bundled T-Box classes present" );
        assertTrue( s.contains( "WikiConcepts" ), "concept scheme present" );
    }

    @Test
    void sparqlQuery_selectOverTBoxReturnsBindings() {
        final JsonObject body = callSuccess( "sparql_query", Map.of( "query",
                "SELECT ?c WHERE { ?c a <http://www.w3.org/2002/07/owl#Class> } LIMIT 50" ) );
        // SPARQL-results-JSON: { head: {...}, results: { bindings: [...] } }
        assertTrue( body.has( "results" ), "SPARQL SELECT must return a results envelope: " + body );
        assertTrue( body.toString().contains( "Hub" ),
                "the Hub class IRI is among the results" );
    }

    @Test
    void sparqlQuery_compactAnswersAFlatArrayThatAClientAccepts() {
        final McpSchema.CallToolResult result = mcp.callTool( new McpSchema.CallToolRequest( "sparql_query", Map.of(
                "query", "SELECT ?c WHERE { ?c a <http://www.w3.org/2002/07/owl#Class> } LIMIT 5",
                "format", "compact" ) ) );
        final String text = textBody( result );
        assertFalse( Boolean.TRUE.equals( result.isError() ), "compact must not error: " + text );
        assertStructuredContentIsAnObject( "sparql_query", result );
        final JsonArray rows = JsonParser.parseString( text ).getAsJsonArray();
        assertEquals( 5, rows.size(), text );
        assertTrue( rows.get( 0 ).getAsJsonObject().has( "c" ), text );
    }

    @Test
    void sparqlQuery_rejectsUpdate() {
        final JsonObject body = callExpectError( "sparql_query", Map.of( "query",
                "INSERT DATA { <urn:x> <urn:p> <urn:y> }" ) );
        assertNotNull( body, "UPDATE rejection must carry an error payload" );
    }

    @Test
    void toolsList_hasNoKnowledgeGraphTools() {
        final java.util.Set< String > names = mcp.listTools().tools().stream()
                .map( McpSchema.Tool::name ).collect( java.util.stream.Collectors.toSet() );
        for ( final String kg : List.of( "discover_schema", "query_nodes", "get_node",
                "traverse", "search_knowledge", "find_similar" ) ) {
            assertFalse( names.contains( kg ), "retired KG tool '" + kg + "' must be absent; tools=" + names );
        }
        assertTrue( names.contains( "retrieve_context" ), "retrieval tools must remain; tools=" + names );
    }
}
