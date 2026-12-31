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
package com.wikantik.its.dense;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The private-cluster sweep for the surfaces that need dense retrieval: the bundle, the briefing, the
 * knowledge MCP's retrieval tools and "similar pages". This module's wiki hides {@code it-private}.
 *
 * <p>A private page and a public page that is semantically almost identical to it are seeded. As Admin the
 * private page must be retrieved by meaning (the positive control, so an absence is never an artefact of an
 * un-embedded corpus); as an anonymous caller none of these surfaces may show it. Neither page shares a topic
 * with {@code DenseBundleIT}'s corpus, so that suite's ranking is unaffected.</p>
 */
class PrivateClusterDenseIT {

    private static final String BASE = System.getProperty( "it-wikantik.base.url" );
    private static final String PRIVATE_PAGE = "DenseCyclePrivate";
    private static final String PUBLIC_PAGE = "DenseCyclePublic";
    /** In the private cluster too, but its own rule keeps every guest out, coding agents included. */
    private static final String LOCKED_PAGE = "DenseCycleLocked";
    private static final String SUB_PAGE = "DenseCycleSub";
    private static final String PRIVATE_TAG = "zzprivatetag";
    private static final String LOCKED_MARKER = "zzdenselockedmarker192";
    private static final String MARKER = "zzdenseprivmarker192";
    private static final String QUERY = "how do I stop my bike squealing when I slow down";
    private static final long INDEX_BUDGET_MS = 120_000L;

    private static final String BODY = "# Disc brake pads\n\nReplacing worn brake pads on a bicycle disc brake: remove the wheel, "
            + "push the caliper pistons back, fit the new pads and bed them in with a few hard stops.\n";

    private static HttpClient admin;
    private static HttpClient anonymous;

    @BeforeAll
    static void seed() throws Exception {
        admin = client();
        anonymous = client();
        final HttpResponse< String > login = send( admin, HttpRequest.newBuilder( URI.create( BASE + "/api/auth/login" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .POST( HttpRequest.BodyPublishers.ofString( "{\"username\":\"janne\",\"password\":\"myP@5sw0rd\"}" ) ) );
        assertEquals( 200, login.statusCode(), "admin login: " + login.body() );
        put( PRIVATE_PAGE, "---\ncluster: it-private\ntags: [" + PRIVATE_TAG + "]\nsummary: private bicycle brake notes\n---\n" + BODY
                + "\nThe private reference code is " + MARKER + ".\n" );
        put( SUB_PAGE, "---\ncluster: it-private/bikes\nsummary: private sub-cluster notes\n---\nSpare parts are in the shed.\n" );
        put( LOCKED_PAGE, "---\ncluster: it-private\nsummary: locked bicycle brake notes\n---\n[{ALLOW view Admin}]\n\n" + BODY
                + "\nThe locked reference code is " + LOCKED_MARKER + ".\n" );
        put( PUBLIC_PAGE, "---\nsummary: bicycle brake notes\n---\n"
                + BODY.replace( "\n\n", "\n\n> **Superseded by DenseCycleNew** (2026-12-28): rim brakes.\n\n" ) + "\nSee also [" + PRIVATE_PAGE + "](" + PRIVATE_PAGE + ").\n" );
        // Embedding is asynchronous, and the first call that asks for similar pages (retrieve_context does) fixes the page
        // centroids for ten minutes. So no test may start before both pages are embedded: found by meaning alone, since
        // the default bundle finds them by their words at once.
        final String q = URLEncoder.encode( QUERY, StandardCharsets.UTF_8 );
        await( "the twin pages were never both embedded", () -> get( admin, "/api/bundle?mode=dense&q=" + q ).body(),
                body -> body.contains( PRIVATE_PAGE ) && body.contains( PUBLIC_PAGE ) );
    }

    @Test
    void denseSurfacesNeverShowAPrivatePageToAnonymous() throws Exception {
        final String q = URLEncoder.encode( QUERY, StandardCharsets.UTF_8 );

        // Positive controls, as Admin: the private page is retrieved by meaning, and is the public page's neighbour.
        await( "the private page never appeared in an admin bundle", () -> get( admin, "/api/bundle?q=" + q ).body(),
                body -> body.contains( PRIVATE_PAGE ) && body.contains( PUBLIC_PAGE ) );
        await( "the private page never became the public page's similar page for an admin",
                () -> get( admin, "/api/pages/" + PUBLIC_PAGE + "/similar" ).body(), body -> body.contains( PRIVATE_PAGE ) );

        // Positive controls on the surfaces judged below: the public twin is found by the same queries.
        await( "dense /api/search never found the public twin", () -> get( anonymous, "/api/search?q=" + q ).body(),
                body -> body.contains( PUBLIC_PAGE ) );

        // As anonymous, immediately after, and then as a plain logged-in user.
        final String anonBundle = get( anonymous, "/api/bundle?q=" + q ).body();
        assertTrue( anonBundle.contains( PUBLIC_PAGE ), "positive control: the public twin is in the anonymous bundle: " + anonBundle );
        assertSurfacesHide( anonymous, "anonymous", q );
        final HttpClient plain = plainUser();
        assertTrue( get( plain, "/api/bundle?q=" + q ).body().contains( PUBLIC_PAGE ),
                "positive control: the public twin is in the plain user's bundle" );
        assertSurfacesHide( plain, "plain user", q );

        // The knowledge MCP's retrieval tools.
        final McpSession mcp = new McpSession( "knowledge-mcp" );
        final String retrieved = mcp.call( "retrieve_context", Map.of( "query", QUERY, "maxPages", 20 ) );
        assertTrue( retrieved.contains( PUBLIC_PAGE ), "positive control: the public twin is retrieved over MCP: " + retrieved );
        assertHidden( "mcp retrieve_context", retrieved );
        // The hidden twins, ranked beside the public one, must not use up the places of visible pages.
        assertShorterAnswersArePrefixes( mcp );
        assertHidden( "mcp retrieve_context (marker)", mcp.call( "retrieve_context", Map.of( "query", MARKER, "maxPages", 20 ) ) );
        // includeWeak and maxSections: the coverage gate would otherwise withhold or cut sections, and the
        // positive control would test the gate instead of the ACL.
        final String assembled = mcp.call( "assemble_bundle", Map.of( "query", QUERY, "includeWeak", true, "maxSections", 12 ) );
        assertTrue( assembled.contains( PUBLIC_PAGE ), "positive control: the public twin is in the MCP bundle: " + assembled );
        assertHidden( "mcp assemble_bundle", assembled );
        assertHidden( "mcp get_briefing", mcp.call( "get_briefing", Map.of( "clusters", List.of( "it-private" ),
                "pins", List.of( PRIVATE_PAGE ), "prompt", QUERY ) ) );
        assertHidden( "mcp get_page", mcp.call( "get_page", Map.of( "slug", PRIVATE_PAGE ) ) );

        // A cut page list says so, and its cursor leads to the next page.
        final JsonObject cut = JsonParser.parseString( mcp.call( "list_pages_by_filter", Map.of( "limit", 1 ) ) ).getAsJsonObject();
        assertTrue( cut.get( "truncated" ).getAsBoolean(), cut.toString() );
        final JsonObject next = JsonParser.parseString( mcp.call( "list_pages_by_filter",
                Map.of( "limit", 1, "cursor", cut.get( "nextCursor" ).getAsString() ) ) ).getAsJsonObject();
        assertFalse( next.getAsJsonArray( "pages" ).isEmpty() || next.getAsJsonArray( "pages" ).equals( cut.getAsJsonArray( "pages" ) ),
                next.toString() );
    }

    /** The same wiki through three keys and none: only a key covering {@code mcp_agent} opens the private cluster. */
    @Test
    void anAgentKeyReadsPrivateClustersEverywhereAndNoOtherKeyDoes() throws Exception {
        final String q = URLEncoder.encode( QUERY, StandardCharsets.UTF_8 );
        await( "the private page never appeared in an admin bundle", () -> get( admin, "/api/bundle?q=" + q ).body(),
                body -> body.contains( PRIVATE_PAGE ) );

        final McpSession agent = new McpSession( "knowledge-mcp", mintKey( "mcp_agent" ) );
        final McpSession reader = new McpSession( "knowledge-mcp", mintKey( "mcp_read" ) );
        final String canonicalId = JsonParser.parseString( get( admin, "/api/pages/" + PRIVATE_PAGE ).body() ).getAsJsonObject()
                .getAsJsonObject( "metadata" ).get( "canonical_id" ).getAsString();
        final Map< String, Map< String, Object > > calls = new java.util.LinkedHashMap<>();
        calls.put( "read_pages", Map.of( "slugs", List.of( PRIVATE_PAGE ) ) );
        calls.put( "get_page", Map.of( "slug", PRIVATE_PAGE ) );
        calls.put( "retrieve_context", Map.of( "query", MARKER ) );
        calls.put( "assemble_bundle", Map.of( "query", QUERY, "includeWeak", true, "maxSections", 12 ) );
        calls.put( "get_briefing", Map.of( "clusters", List.of( "it-private" ), "prompt", QUERY ) );
        calls.put( "list_pages_by_filter", Map.of( "cluster", "it-private" ) );
        calls.put( "get_page_neighbors", Map.of( "slug", PUBLIC_PAGE ) );
        calls.put( "get_page_for_agent", Map.of( "canonical_id", canonicalId ) );
        calls.put( "get_page_by_id", Map.of( "canonical_id", canonicalId ) );
        calls.put( "list_pages", Map.of( "cluster", "it-private" ) );
        for ( final Map.Entry< String, Map< String, Object > > call : calls.entrySet() ) {
            // Interleaved on purpose: neither caller's view may stick to the tool.
            final String asAgent = agent.call( call.getKey(), call.getValue() );
            final String asReader = reader.call( call.getKey(), call.getValue() );
            assertTrue( withoutQuery( asAgent ).contains( PRIVATE_PAGE ), "the agent key misses the private page in " + call.getKey() + ": " + asAgent );
            assertFalse( asAgent.contains( "\"exists\":false" ) || asAgent.contains( "not_found" ), call.getKey() + ": " + asAgent );
            assertFalse( asAgent.contains( LOCKED_MARKER ) || asAgent.contains( LOCKED_PAGE ),
                    call.getKey() + " shows a locked page to an agent: " + asAgent );
            if ( !"read_pages".equals( call.getKey() ) ) {
                assertHidden( "mcp_read " + call.getKey(), asReader );
            }
        }
        assertTrue( agent.call( "read_pages", Map.of( "slugs", List.of( PRIVATE_PAGE ) ) ).contains( MARKER ) );
        assertTrue( reader.call( "read_pages", Map.of( "slugs", List.of( PRIVATE_PAGE ) ) ).contains( "not_found" ) );
        assertTrue( agent.call( "read_pages", Map.of( "slugs", List.of( LOCKED_PAGE ) ) ).contains( "not_found" ) );
        assertTrue( agent.call( "read_pages", Map.of( "slugs", List.of( SUB_PAGE ) ) ).contains( "Spare parts" ) );
        assertTrue( reader.call( "read_pages", Map.of( "slugs", List.of( SUB_PAGE ) ) ).contains( "not_found" ) );

        // Listings and counts name nothing private to the reader.
        for ( final Map.Entry< String, Map< String, Object > > listing : Map.< String, Map< String, Object > >of(
                "list_clusters", Map.of(), "list_tags", Map.of( "min_pages", 1 ), "list_metadata_values", Map.of( "field", "cluster" ) ).entrySet() ) {
            final String expected = "list_tags".equals( listing.getKey() ) ? PRIVATE_TAG : "it-private";
            assertTrue( agent.call( listing.getKey(), listing.getValue() ).contains( expected ), "agent " + listing.getKey() );
            final String asReader = reader.call( listing.getKey(), listing.getValue() );
            assertFalse( asReader.contains( expected ), "mcp_read " + listing.getKey() + ": " + asReader );
        }

        // The session-start briefing.
        final String path = "/api/briefing?clusters=it-private&pins=" + PRIVATE_PAGE + "&prompt=" + q + "&format=md";
        final HttpResponse< String > keyed = briefing( path, mintKey( "mcp_agent" ) );
        assertEquals( 200, keyed.statusCode(), keyed.body() );
        assertTrue( keyed.body().contains( MARKER ), "the keyed briefing holds the private page: " + keyed.body() );
        assertFalse( keyed.body().contains( LOCKED_MARKER ), keyed.body() );
        assertEquals( "private, no-store", keyed.headers().firstValue( "Cache-Control" ).orElse( "(none)" ) );
        assertEquals( 403, briefing( path, mintKey( "mcp_read" ) ).statusCode() );
        assertEquals( 401, briefing( path, "wkk_not-a-key" ).statusCode() );
        assertHidden( "a briefing without a key, after a keyed one", get( anonymous, path ).body() );
    }

    /** The key of each request decides, not the session it arrives in, also when two keys use one session at once. */
    @Test
    void twoKeysInOneMcpSessionNeverShareAView() throws Exception {
        final McpSession agent = new McpSession( "knowledge-mcp", mintKey( "mcp_agent" ) );
        final McpSession reader = agent.withKey( mintKey( "mcp_read" ) );
        final Map< String, Object > args = Map.of( "slugs", List.of( PRIVATE_PAGE ) );
        final java.util.concurrent.Callable< Integer > readerLoop = () -> {
            int refused = 0;
            for ( int i = 0; i < 25; i++ ) {
                final String body = reader.call( "read_pages", args );
                assertFalse( body.contains( MARKER ), body );
                refused += body.contains( "not_found" ) ? 1 : 0;
            }
            return refused;
        };
        final java.util.concurrent.FutureTask< Integer > other = new java.util.concurrent.FutureTask<>( readerLoop );
        new Thread( other, "mcp-reader" ).start();
        for ( int i = 0; i < 25; i++ ) {
            final String body = agent.call( "read_pages", args );
            assertTrue( body.contains( MARKER ), body );
        }
        assertEquals( 25, other.get( 60, java.util.concurrent.TimeUnit.SECONDS ), "every call of the reader was answered not_found" );
    }

    private static HttpResponse< String > briefing( final String path, final String key ) throws Exception {
        return send( HttpClient.newHttpClient(), HttpRequest.newBuilder( URI.create( BASE + path ) )
                .header( "Authorization", "Bearer " + key ).GET() );
    }

    private static String mintKey( final String scope ) throws Exception {
        final HttpResponse< String > minted = send( admin, HttpRequest.newBuilder( URI.create( BASE + "/api/self/apikeys" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .POST( HttpRequest.BodyPublishers.ofString( "{\"label\":\"dense-it\",\"scope\":\"" + scope + "\"}" ) ) );
        assertEquals( 201, minted.statusCode(), "mint " + scope + ": " + minted.body() );
        return JsonParser.parseString( minted.body() ).getAsJsonObject().get( "token" ).getAsString();
    }

    /** The answer without the caller's own echoed query, which must not count as the page being found. */
    private static String withoutQuery( final String raw ) {
        return raw.replace( MARKER, "" );
    }

    /** A note under a heading reaches whoever is served the section: in the bundle, and instead of it in the briefing. */
    @Test
    void aSupersededSectionSaysSo() throws Exception {
        final String q = URLEncoder.encode( QUERY, StandardCharsets.UTF_8 );
        await( "the public page never appeared in a bundle", () -> get( anonymous, "/api/bundle?q=" + q ).body(),
                body -> body.contains( PUBLIC_PAGE ) );
        final String bundle = new McpSession( "knowledge-mcp" ).call( "assemble_bundle",
                Map.of( "query", QUERY, "includeWeak", true, "maxSections", 12 ) );
        assertTrue( bundle.contains( "\"edited\":\"" ), bundle );
        assertTrue( bundle.contains( "Superseded by DenseCycleNew" ), bundle );
        // The prompt names the page: QUERY alone matches weakly here, and a weak briefing gives links instead of sections.
        final String briefing = get( anonymous, "/api/briefing?prompt=" + q + "%20" + PUBLIC_PAGE + "&format=md" ).body();
        assertTrue( briefing.contains( "> Superseded by DenseCycleNew (2026-12-28): rim brakes." ), briefing );
        assertFalse( briefing.contains( "caliper pistons" ), "the superseded text is left out: " + briefing );
    }

    /** An identifier finds the section titled with it, although its meaning matches nothing; a private one stays hidden. */
    @Test
    void anIdentifierFindsTheSectionTitledWithItAndNoPrivateOne() throws Exception {
        put( "DenseIdentifierLog", "---\nsummary: kettle upkeep log\n---\n# Kettle log\n\n## ZQ-412: Lid hinge\n\nOil the hinge yearly.\n\n"
                + "## ZQ-41: Descaling\n\nUse citric acid every quarter.\n" );
        put( "DenseIdentifierMentions", "---\nsummary: kettle chatter\n---\n# Kettle chatter\n\n" + "ZQ-41 again, see ZQ-41. ".repeat( 20 ) + "\n" );
        put( "DenseIdentifierPrivate", "---\ncluster: it-private\nsummary: private kettle log\n---\n# Private kettle log\n\n"
                + "## ZQ-41: Hidden descaling\n\nThe private kettle is in the cellar.\n" );
        final McpSession agent = new McpSession( "knowledge-mcp", mintKey( "mcp_agent" ) );
        final McpSession anyone = new McpSession( "knowledge-mcp" );
        final Map< String, Object > args = Map.of( "query", "ZQ-41" );
        await( "the agent key never got both sections by identifier", () -> agent.call( "assemble_bundle", args ),
                body -> body.contains( "citric acid" ) && body.contains( "in the cellar" ) );

        final String raw = anyone.call( "assemble_bundle", args );
        assertFalse( raw.contains( "DenseIdentifierPrivate" ) || raw.contains( "cellar" ), "a private section leaked: " + raw );
        final int named = raw.indexOf( "ZQ-41: Descaling" );
        assertTrue( named >= 0 && raw.contains( "citric acid" ), "the named section is returned: " + raw );
        for ( final String other : List.of( "ZQ-412: Lid hinge", "DenseIdentifierMentions" ) ) {
            assertTrue( !raw.contains( other ) || raw.indexOf( other ) > named, "the named section comes first: " + raw );
        }
        final String section = anyone.call( "read_pages", Map.of( "slugs", List.of( "DenseIdentifierLog" ), "heading", "ZQ-41" ) );
        assertTrue( section.contains( "citric acid" ) && !section.contains( "hinge" ), section );
    }

    /** A page's exact name brings that page first, also past pages that only repeat the name; a private one stays hidden. */
    @Test
    void aPageNameFindsThatPageFirstAndNoPrivateOne() throws Exception {
        put( "DenseTeapotCare", "---\nsummary: looking after stoneware\n---\nRinse with warm water and dry it upside down.\n" );
        put( "DenseTeapotNotes", "---\nsummary: DenseTeapotCare and DenseTeapotCellar\n---\n# DenseTeapotCare\n\n"
                + "DenseTeapotCare again, see DenseTeapotCare and DenseTeapotCellar. ".repeat( 20 ) + "\n" );
        put( "DenseTeapotCellar", "---\ncluster: it-private\nsummary: private stoneware\n---\nThe good one is behind the coal.\n" );
        final McpSession agent = new McpSession( "knowledge-mcp", mintKey( "mcp_agent" ) );
        final McpSession anyone = new McpSession( "knowledge-mcp" );

        await( "the named page never came first", () -> firstPage( anyone, "DenseTeapotCare" ), "DenseTeapotCare"::equals );
        await( "the private page never came first for the agent key", () -> firstPage( agent, "DenseTeapotCellar" ),
                "DenseTeapotCellar"::equals );
        final String raw = anyone.call( "assemble_bundle", Map.of( "query", "DenseTeapotCellar" ) );
        assertFalse( raw.contains( "behind the coal" ) || raw.contains( "\"slug\":\"DenseTeapotCellar\"" ), "a private page leaked: " + raw );
        // The answer for a hidden page is the answer for a name nobody uses, but for the pages that mention it.
        assertFalse( raw.contains( "it-private" ), raw );
    }

    /** A page too large for one answer comes as its beginning and an outline, and every outline entry can be read. */
    @Test
    void aPageTooLargeForOneAnswerComesWithAnOutline() throws Exception {
        final StringBuilder log = new StringBuilder( "---\nsummary: kiln firing log\n---\n# Kiln log\n\nzzopening line.\n\n" );
        for ( int i = 1; i <= 40; i++ ) {
            log.append( "## KF-" ).append( i ).append( ": Firing number " ).append( i ).append( "\n\nzzfiring" ).append( i ).append( ". " )
                    .append( "The cones bent early. ".repeat( 90 ) ).append( "\n\n" );
        }
        put( "DenseKilnLog", log.toString() );
        final McpSession mcp = new McpSession( "knowledge-mcp" );
        final String raw = mcp.call( "read_pages", Map.of( "slugs", java.util.List.of( "DenseKilnLog" ) ) );
        assertTrue( raw.length() <= 45_000 && raw.contains( "zzopening" ) && !raw.contains( "zzfiring40" ), raw );
        final JsonObject answer = JsonParser.parseString( raw ).getAsJsonObject();
        assertTrue( answer.get( "truncated" ).getAsBoolean(), raw );
        final JsonArray outline = answer.getAsJsonArray( "pages" ).get( 0 ).getAsJsonObject().getAsJsonArray( "outline" );
        assertEquals( 41, outline.size(), raw );
        final String last = outline.get( 40 ).getAsJsonObject().get( "heading" ).getAsString();
        assertTrue( mcp.call( "read_pages", Map.of( "slugs", java.util.List.of( "DenseKilnLog" ), "heading", last ) )
                .contains( "zzfiring40" ), last );
        assertTrue( mcp.call( "read_pages", Map.of( "slugs", java.util.List.of( "DenseKilnLog" ), "full", true ) )
                .contains( "zzfiring40" ), "full returns the whole page" );
        final String batch = mcp.call( "read_pages", Map.of( "slugs", java.util.List.of( "DenseKilnLog", "Main" ), "full", true ) );
        assertTrue( batch.length() <= 45_000 && !batch.contains( "zzfiring40" ), "full does not lift the limit for a batch" );
    }

    /** A prompt nothing matches well gets links, not the text of the nearest sections; one that names a page gets its text. */
    @Test
    void aBriefingWithWeakCoverageLinksToTheNearestSections() throws Exception {
        put( "DenseOrchardNotes", "---\nsummary: orchard pruning\n---\n# Orchard pruning\n\nzzorchardtext Prune the apple trees in late winter.\n" );
        await( "the named page never came with its text", () -> get( anonymous, "/api/briefing?prompt=DenseOrchardNotes&format=md" ).body(),
                body -> body.contains( "zzorchardtext" ) );
        final String weak = get( anonymous, "/api/briefing?prompt=quarterly%20semiconductor%20export%20tariffs%20in%20Paraguay&format=md" ).body();
        assertTrue( weak.contains( "_Coverage: weak" ), weak );
        assertTrue( weak.contains( "## Nearest matches" ), weak );
        assertFalse( weak.contains( "## Task-relevant sections" ), weak );
    }

    /** The slug of the first page of the bundle for {@code query}, or an empty text when there is none. */
    private static String firstPage( final McpSession mcp, final String query ) throws Exception {
        final JsonArray pages = JsonParser.parseString( mcp.call( "assemble_bundle", Map.of( "query", query ) ) )
                .getAsJsonObject().getAsJsonArray( "pages" );
        return pages.isEmpty() ? "" : pages.get( 0 ).getAsJsonObject().get( "slug" ).getAsString();
    }

    /** A procedure stored in several chunks is served from its explanation to its last step; a longer one says it is cut. */
    @Test
    void aSectionComesWholeAndOneThatIsTooLongSaysSo() throws Exception {
        final String why = "The greenhouse pump stalls when the intake filter clogs with leaves and grit. ";
        put( "DensePumpRunbook", "---\nsummary: greenhouse pump runbook\n---\n# Greenhouse pump\n\n## ZR-7: Restarting the pump\n\n"
                + "Open with zzfirstline. " + why.repeat( 18 ) + "\n\n| Light | Meaning |\n|---|---|\n| red | zztablerow stalled |\n\n"
                + "1. Switch the pump off at the wall and wait until the motor is quiet. " + why.repeat( 12 )
                + "\n2. Rinse the filter.\n3. Switch it on again, zzlaststep.\n" );
        put( "DensePumpHistory", "---\nsummary: greenhouse pump history\n---\n# Pump history\n\n## ZR-8: Every repair so far\n\n"
                + java.util.stream.IntStream.range( 0, 9 ).mapToObj( i -> "Repair " + i + ". " + why.repeat( 12 ) )
                        .collect( java.util.stream.Collectors.joining( "\n\n" ) ) + "\n" );
        final McpSession mcp = new McpSession( "knowledge-mcp" );
        await( "the runbook never came whole", () -> mcp.call( "assemble_bundle", Map.of( "query", "ZR-7" ) ),
                body -> body.contains( "zzfirstline" ) && body.contains( "zztablerow" ) && body.contains( "zzlaststep" ) );
        assertFalse( section( mcp.call( "assemble_bundle", Map.of( "query", "ZR-7" ) ), "ZR-7" ).has( "truncated" ) );

        // The briefing keeps to the passage that matched, which also proves that the section is stored in pieces.
        final String briefing = get( anonymous, "/api/briefing?prompt=ZR-7&format=json" ).body();
        assertTrue( briefing.contains( "ZR-7: Restarting the pump" ), briefing );
        assertFalse( briefing.contains( "zzfirstline" ) && briefing.contains( "zzlaststep" ), briefing );

        await( "the history was never found", () -> mcp.call( "assemble_bundle", Map.of( "query", "ZR-8" ) ),
                body -> body.contains( "ZR-8: Every repair so far" ) );
        assertTrue( section( mcp.call( "assemble_bundle", Map.of( "query", "ZR-8" ) ), "ZR-8" ).get( "truncated" ).getAsBoolean() );
        final String whole = mcp.call( "read_pages", Map.of( "slugs", List.of( "DensePumpHistory" ), "heading", "ZR-8" ) );
        assertTrue( whole.contains( "Repair 0." ) && whole.contains( "Repair 8." ), whole );
    }

    /**
     * Every answer of up to 8 pages is the beginning of the ranking of 20. The ranking is read afresh for each pass,
     * and a pass that disagrees is repeated: another test's long page may still be arriving in the dense index
     * (embedding is asynchronous), which moves ranks between two calls. Only a disagreement that outlasts the
     * indexing budget is a failure.
     */
    private static void assertShorterAnswersArePrefixes( final McpSession mcp ) throws Exception {
        final long deadline = System.currentTimeMillis() + INDEX_BUDGET_MS;
        String disagreement;
        do {
            disagreement = prefixDisagreement( mcp );
            if ( disagreement == null ) {
                return;
            }
            Thread.sleep( 500L );
        } while ( System.currentTimeMillis() < deadline );
        fail( "a shorter retrieve_context answer never became the beginning of the ranking: " + disagreement );
    }

    /** The first maxPages whose answer is not the beginning of the ranking of 20, described; null when all agree. */
    private static String prefixDisagreement( final McpSession mcp ) throws Exception {
        final List< String > ranking = retrievedNames(
                mcp.call( "retrieve_context", Map.of( "query", QUERY, "maxPages", 20 ) ) );
        for ( int max = 1; max <= Math.min( 8, ranking.size() ); max++ ) {
            final List< String > shorter = retrievedNames(
                    mcp.call( "retrieve_context", Map.of( "query", QUERY, "maxPages", max ) ) );
            if ( !ranking.subList( 0, max ).equals( shorter ) ) {
                return "maxPages " + max + " expected " + ranking.subList( 0, max ) + " but was " + shorter;
            }
        }
        return null;
    }

    /** The page names of a retrieve_context answer, in rank order. */
    private static List< String > retrievedNames( final String raw ) {
        return JsonParser.parseString( raw ).getAsJsonObject().getAsJsonArray( "pages" ).asList().stream()
                .map( p -> p.getAsJsonObject().get( "name" ).getAsString() ).toList();
    }

    /** The section of an assemble_bundle answer whose own heading starts with {@code id}. */
    private static JsonObject section( final String bundle, final String id ) {
        for ( final JsonElement page : JsonParser.parseString( bundle ).getAsJsonObject().getAsJsonArray( "pages" ) ) {
            for ( final JsonElement s : page.getAsJsonObject().getAsJsonArray( "sections" ) ) {
                final JsonArray heading = s.getAsJsonObject().getAsJsonArray( "heading" );
                if ( !heading.isEmpty() && heading.get( heading.size() - 1 ).getAsString().startsWith( id ) ) {
                    return s.getAsJsonObject();
                }
            }
        }
        return fail( "no section titled " + id + ": " + bundle );
    }

    // ------------------------------------------------------------------ assertions

    private static void assertSurfacesHide( final HttpClient who, final String label, final String q ) throws Exception {
        assertHidden( label + " /api/bundle", get( who, "/api/bundle?q=" + q ).body() );
        assertHidden( label + " /api/bundle?mode=dense", get( who, "/api/bundle?mode=dense&q=" + q ).body() );
        assertHidden( label + " /api/bundle?mode=lexical", get( who, "/api/bundle?mode=lexical&q=" + MARKER ).body() );
        assertHidden( label + " /api/search", get( who, "/api/search?q=" + q ).body() );
        assertHidden( label + " /api/pages/{public}/similar", get( who, "/api/pages/" + PUBLIC_PAGE + "/similar" ).body() );
        assertHidden( label + " /api/pages/{private}/similar", get( who, "/api/pages/" + PRIVATE_PAGE + "/similar" ).body() );
        assertHidden( label + " /api/briefing", get( who, "/api/briefing?clusters=it-private&pins=" + PRIVATE_PAGE
                + "&prompt=" + q + "&format=json" ).body() );
        // debug=rankings is administrators only: a caller who is not one is refused, and sees no ranking at all.
        final HttpResponse< String > rankings = get( who, "/api/bundle?debug=rankings&q=" + MARKER );
        assertEquals( 403, rankings.statusCode(), label + " debug=rankings must be refused: " + rankings.body() );
    }

    /** A plain account (no groups), created through the admin API, signed in with its password already changed. */
    private static HttpClient plainUser() throws Exception {
        final String login = "densesweepuser";
        final String initial = "ItDenseSweep1!";
        final HttpResponse< String > created = send( admin, HttpRequest.newBuilder( URI.create( BASE + "/admin/users" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .POST( HttpRequest.BodyPublishers.ofString( "{\"loginName\":\"" + login + "\",\"fullName\":\"Dense Sweep User\","
                        + "\"email\":\"" + login + "@example.com\",\"password\":\"" + initial + "\"}" ) ) );
        assertEquals( 201, created.statusCode(), "create the plain user: " + created.body() );
        final HttpClient client = client();
        final HttpResponse< String > in = send( client, HttpRequest.newBuilder( URI.create( BASE + "/api/auth/login" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .POST( HttpRequest.BodyPublishers.ofString( "{\"username\":\"" + login + "\",\"password\":\"" + initial + "\"}" ) ) );
        assertEquals( 200, in.statusCode(), "plain user login: " + in.body() );
        final HttpResponse< String > changed = send( client, HttpRequest.newBuilder( URI.create( BASE + "/api/auth/profile" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .PUT( HttpRequest.BodyPublishers.ofString( "{\"currentPassword\":\"" + initial + "\",\"newPassword\":\"ItDenseSweep2!\"}" ) ) );
        assertEquals( 200, changed.statusCode(), "forced password change: " + changed.body() );
        return client;
    }

    /**
     * Neither the marker nor the private page's name may appear, ignoring the caller's own echoed query, the public
     * twin's link to the private page, and a refusal that repeats the slug (exactly what a missing page says).
     */
    private static void assertHidden( final String surface, final String raw ) {
        String body = raw.replace( "[" + PRIVATE_PAGE + "](" + PRIVATE_PAGE + ")", "" )
                .replace( "unknown pin: " + PRIVATE_PAGE, "" )
                .replace( "\"exists\":false,\"pageName\":\"" + PRIVATE_PAGE + "\"", "" );
        try {
            final JsonElement parsed = JsonParser.parseString( body );
            if ( parsed.isJsonObject() ) {
                final JsonObject o = parsed.getAsJsonObject();
                o.remove( "query" );
                o.remove( "prompt" );
                body = o.toString();
            }
        } catch ( final RuntimeException e ) {
            // not JSON (markdown): judged as the text it is, with the echoes above already removed
            body = body.strip();
        }
        assertFalse( body.contains( MARKER ), surface + " leaked the private marker: " + raw );
        assertFalse( body.contains( PRIVATE_PAGE ), surface + " names the private page: " + raw );
    }

    // ------------------------------------------------------------------ http

    private static HttpClient client() {
        return HttpClient.newBuilder().cookieHandler( secureCookieOverHttp() ).build();
    }

    private static HttpResponse< String > get( final HttpClient c, final String path ) throws Exception {
        return send( c, HttpRequest.newBuilder( URI.create( BASE + path ) ).header( "Accept", "application/json" ).GET() );
    }

    private static HttpResponse< String > send( final HttpClient c, final HttpRequest.Builder b ) throws IOException, InterruptedException {
        return c.send( b.build(), HttpResponse.BodyHandlers.ofString() );
    }

    private static void put( final String name, final String markdown ) throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "content", markdown );
        final HttpResponse< String > r = send( admin, HttpRequest.newBuilder( URI.create( BASE + "/api/pages/" + name ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
                .PUT( HttpRequest.BodyPublishers.ofString( body.toString() ) ) );
        assertEquals( 200, r.statusCode(), "seeding " + name + ": " + r.body() );
    }

    private interface Probe { String body() throws Exception; }

    private static void await( final String failure, final Probe probe, final java.util.function.Predicate< String > ready )
            throws Exception {
        final long deadline = System.currentTimeMillis() + INDEX_BUDGET_MS;
        String last = null;
        while ( System.currentTimeMillis() < deadline ) {
            last = probe.body();
            if ( ready.test( last ) ) {
                return;
            }
            Thread.sleep( 500L );
        }
        fail( failure + " within " + ( INDEX_BUDGET_MS / 1000 ) + "s. Last response: " + last );
    }

    /** A minimal streamable-HTTP MCP session: initialize, notifications/initialized, then tools/call. */
    private static final class McpSession {
        private final String endpoint;
        private final String key;
        private final String sessionId;
        private int nextId = 1;

        McpSession( final String endpoint ) throws Exception {
            this( endpoint, null );
        }

        McpSession( final String endpoint, final String key ) throws Exception {
            this.endpoint = endpoint;
            this.key = key;
            final HttpResponse< String > init = post( null, rpc( "initialize", Map.of(
                    "protocolVersion", "2025-03-26", "capabilities", Map.of(),
                    "clientInfo", Map.of( "name", "wikantik-it-private-cluster-dense", "version", "1.0.0" ) ) ) );
            assertEquals( 200, init.statusCode(), "mcp initialize: " + init.body() );
            sessionId = init.headers().firstValue( "Mcp-Session-Id" ).orElse( null );
            post( sessionId, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}" );
        }

        private McpSession( final McpSession same, final String key ) {
            this.endpoint = same.endpoint;
            this.sessionId = same.sessionId;
            this.key = key;
        }

        /** This MCP session, its requests sent with another key. */
        McpSession withKey( final String otherKey ) {
            return new McpSession( this, otherKey );
        }

        String call( final String tool, final Map< String, Object > args ) throws Exception {
            final HttpResponse< String > r = post( sessionId, rpc( "tools/call", Map.of( "name", tool, "arguments", args ) ) );
            for ( final String line : r.body().split( "\n" ) ) {
                if ( line.startsWith( "data:" ) ) {
                    final JsonObject result = JsonParser.parseString( line.substring( 5 ).trim() ).getAsJsonObject();
                    final JsonArray content = result.has( "result" ) ? result.getAsJsonObject( "result" ).getAsJsonArray( "content" ) : null;
                    return content == null || content.isEmpty() ? result.toString()
                            : content.get( 0 ).getAsJsonObject().get( "text" ).getAsString();
                }
            }
            return r.body();
        }

        private String rpc( final String method, final Map< String, Object > params ) {
            final JsonObject o = new JsonObject();
            o.addProperty( "jsonrpc", "2.0" );
            o.addProperty( "id", nextId++ );
            o.addProperty( "method", method );
            o.add( "params", new com.google.gson.Gson().toJsonTree( params ) );
            return o.toString();
        }

        private HttpResponse< String > post( final String session, final String json ) throws Exception {
            final HttpRequest.Builder b = HttpRequest.newBuilder( URI.create( BASE + "/" + endpoint ) )
                    .header( "Content-Type", "application/json" )
                    .header( "Accept", "application/json, text/event-stream" )
                    .POST( HttpRequest.BodyPublishers.ofString( json ) );
            if ( key != null ) {
                b.header( "Authorization", "Bearer " + key );
            }
            if ( session != null ) {
                b.header( "Mcp-Session-Id", session );
            }
            return send( anonymous, b );
        }
    }

    private static CookieHandler secureCookieOverHttp() {
        final CookieManager cm = new CookieManager( null, CookiePolicy.ACCEPT_ALL );
        return new CookieHandler() {
            @Override
            public Map< String, List< String > > get( final URI uri, final Map< String, List< String > > h ) throws IOException {
                return cm.get( URI.create( uri.toString().replaceFirst( "^http:", "https:" ) ), h );
            }

            @Override
            public void put( final URI uri, final Map< String, List< String > > h ) throws IOException {
                cm.put( uri, h );
            }
        };
    }
}
