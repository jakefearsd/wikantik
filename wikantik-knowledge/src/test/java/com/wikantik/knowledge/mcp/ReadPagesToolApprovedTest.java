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
package com.wikantik.knowledge.mcp;

import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.jdbc.testing.RequiresPostgres;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** `read_pages` with `approved: true` (DPA-22), on a real engine and page history. */
@RequiresPostgres
class ReadPagesToolApprovedTest {

    private static final String PAGE = "ReadApprovedPage";
    private static final String OTHER = "ReadApprovedOtherPage";

    private TestEngine engine;
    private String id;

    @BeforeEach
    void setUp() {
        AttestationFixture.truncate();
        id = AttestationFixture.newCanonicalId();
    }

    @AfterEach
    void tearDown() {
        engine.deleteQuietly( PAGE, OTHER );
        engine.stop();
    }

    private void start( final boolean enabled ) {
        engine = AttestationFixture.start( enabled );
    }

    private void save( final String slug, final String canonicalId, final String body ) throws Exception {
        engine.saveText( slug, AttestationFixture.page( canonicalId, body ) );
    }

    private void threeVersions() throws Exception {
        save( PAGE, id, "First text." );
        save( PAGE, id, "Second text." );
        save( PAGE, id, "Third text." );
    }

    private ReadPagesTool tool( final PageViewGate gate ) {
        final Supplier< AttestationStore > store = () -> engine.getManager( AttestationStore.class );
        return new ReadPagesTool( engine.getManager( PageManager.class ), null, gate, () -> null, store );
    }

    private static String text( final ReadPagesTool tool, final Map< String, Object > arguments ) {
        return ( ( McpSchema.TextContent ) tool.execute( arguments ).content().get( 0 ) ).text();
    }

    private String approved( final ReadPagesTool tool, final String... slugs ) {
        return text( tool, Map.of( "slugs", List.of( slugs ), "approved", true ) );
    }

    private String approved( final String... slugs ) {
        return approved( tool( PageViewGate.ALLOW_ALL ), slugs );
    }

    private static String refused( final String slug, final String reason ) {
        return "{\"pages\":[{\"slug\":\"" + slug + "\",\"error\":\"" + reason + "\"}]}";
    }

    @Test
    void servesTheTextOfTheNewestApprovalThatIsNotWithdrawn() throws Exception {
        start( true );
        threeVersions();
        AttestationFixture.approveText( engine, id, PAGE, 1 );
        final long second = AttestationFixture.approveText( engine, id, PAGE, 2 );

        final String newest = approved( PAGE );
        assertTrue( newest.startsWith( "{\"pages\":[{\"slug\":\"" + PAGE
                + "\",\"approved\":true,\"version\":2,\"currentVersion\":3,\"content\":" ), newest );
        assertTrue( newest.contains( "Second text." ) && !newest.contains( "Third text." ), newest );

        AttestationFixture.withdraw( second, id, PAGE );
        final String older = approved( PAGE );
        assertTrue( older.contains( "\"version\":1,\"currentVersion\":3" ), older );
        assertTrue( older.contains( "First text." ) && !older.contains( "Second text." ), older );
    }

    @Test
    void aVersionWithAnotherHashGivesNoText() throws Exception {
        start( true );
        threeVersions();
        AttestationFixture.approve( id, PAGE, 2 ); // records the hash v1:test

        assertEquals( refused( PAGE, "approved_text_unavailable" ), approved( PAGE ) );
    }

    @Test
    void aVersionThatIsNotInTheHistoryGivesNoText() throws Exception {
        start( true );
        threeVersions();
        AttestationFixture.approve( id, PAGE, 99 );

        assertEquals( refused( PAGE, "approved_text_unavailable" ), approved( PAGE ) );
    }

    @Test
    void aPageWithoutALiveApprovalGivesNoText() throws Exception {
        start( true );
        threeVersions();
        assertEquals( refused( PAGE, "not_approved" ), approved( PAGE ) );

        AttestationFixture.withdraw( AttestationFixture.approveText( engine, id, PAGE, 2 ), id, PAGE );
        assertEquals( refused( PAGE, "not_approved" ), approved( PAGE ) );
    }

    @Test
    void eachPageOfABatchIsAnsweredByItsOwnRecords() throws Exception {
        start( true );
        threeVersions();
        save( OTHER, AttestationFixture.newCanonicalId(), "Never approved." );
        AttestationFixture.approveText( engine, id, PAGE, 1 );

        final String answer = approved( PAGE, OTHER, "ReadApprovedMissing" );
        assertTrue( answer.contains( "First text." ), answer );
        assertTrue( answer.contains( "{\"slug\":\"" + OTHER + "\",\"error\":\"not_approved\"}" ), answer );
        assertTrue( answer.contains( "{\"slug\":\"ReadApprovedMissing\",\"error\":\"not_found\"}" ), answer );
        assertFalse( answer.contains( "Never approved." ), answer );
    }

    @Test
    void aHeadingSelectsFromTheApprovedTextAndAccessRulesAreStripped() throws Exception {
        start( true );
        save( PAGE, id, "[{ALLOW view All}]\n\n## Rule\n\nOld rule.\n" );
        save( PAGE, id, "## Rule\n\nNew rule.\n" );
        AttestationFixture.approveText( engine, id, PAGE, 1 );

        final String whole = approved( PAGE );
        assertTrue( whole.contains( "Old rule." ) && !whole.contains( "ALLOW" ), whole );

        final String section = text( tool( PageViewGate.ALLOW_ALL ),
                Map.of( "slugs", List.of( PAGE ), "approved", true, "heading", "Rule" ) );
        assertTrue( section.contains( "\"version\":1" ) && section.contains( "\"heading\":\"Rule\"" ), section );
        assertTrue( section.contains( "Old rule." ) && !section.contains( "New rule." ), section );
    }

    @Test
    void withTheFeatureOffEveryPageAnswersAttestationsOff() throws Exception {
        start( false );
        threeVersions();
        AttestationFixture.approveText( engine, id, PAGE, 1 );
        save( OTHER, AttestationFixture.newCanonicalId(), "Other." );

        assertEquals( "{\"pages\":[{\"slug\":\"" + PAGE + "\",\"error\":\"attestations_off\"},"
                + "{\"slug\":\"" + OTHER + "\",\"error\":\"attestations_off\"}]}", approved( PAGE, OTHER ) );
    }

    @Test
    void aCallWithoutApprovedAnswersAsBeforeAndReadsNoRecords() throws Exception {
        start( true );
        save( PAGE, id, "First text." );
        AttestationFixture.approveText( engine, id, PAGE, 1 );
        save( PAGE, id, "Second text." );
        final PageManager pages = engine.getManager( PageManager.class );
        final ReadPagesTool tool = new ReadPagesTool( pages, null, PageViewGate.ALLOW_ALL, () -> null, () -> {
            throw new AssertionError( "the attestation store must not be asked" );
        } );
        final String expected = "{\"pages\":[{\"slug\":\"" + PAGE + "\",\"content\":"
                + KnowledgeMcpUtils.GSON.toJson( pages.getPureText( PAGE, -1 ) )
                + "},{\"slug\":\"Gone\",\"error\":\"not_found\"}]}";

        assertEquals( expected, text( tool, Map.of( "slugs", List.of( PAGE, "Gone" ) ) ) );
        assertEquals( expected, text( tool, Map.of( "slugs", List.of( PAGE, "Gone" ), "approved", false ) ) );
    }

    @Test
    void aHiddenPrivatePageDoesNotSayWhetherItIsApproved() throws Exception {
        final Properties privateCluster = new Properties();
        privateCluster.setProperty( "wikantik.access.privateClusters", "read-approved-private" );
        engine = AttestationFixture.start( true, privateCluster );
        final String otherId = AttestationFixture.newCanonicalId();
        for ( final String[] page : new String[][] { { PAGE, id }, { OTHER, otherId } } ) {
            engine.saveText( page[ 0 ], "---\ncanonical_id: " + page[ 1 ]
                    + "\ncluster: read-approved-private\n---\n\nSecret text.\n" );
        }
        AttestationFixture.approveText( engine, id, PAGE, 1 );
        final ReadPagesTool guest = tool( KnowledgeMcpInitializer.guestViewGate( engine ) );

        assertEquals( refused( PAGE, "not_found" ), approved( guest, PAGE ) );
        assertEquals( refused( OTHER, "not_found" ), approved( guest, OTHER ) );
        assertEquals( refused( PAGE, "not_found" ), text( guest, Map.of( "slugs", List.of( PAGE ) ) ) );

        final Map< String, Object > both = new LinkedHashMap<>();
        both.put( "slugs", List.of( PAGE ) );
        both.put( "approved", true );
        final var agent = KnowledgeMcpInitializer.toolViews( engine, engine.getManager( PageManager.class ),
                KnowledgeToolDeps.builder().pageManager( engine.getManager( PageManager.class ) )
                        .ctxService( org.mockito.Mockito.mock( com.wikantik.api.knowledge.ContextRetrievalService.class ) )
                        .attestations( () -> engine.getManager( AttestationStore.class ) ) )
                .pick( ReadPagesTool.TOOL_NAME, CallerView.AGENT );
        assertTrue( text( ( ReadPagesTool ) agent, both ).contains( "Secret text." ) );
    }

    @Test
    void approvedMustBeABoolean() {
        start( true );
        assertTrue( tool( PageViewGate.ALLOW_ALL )
                .execute( Map.of( "slugs", List.of( PAGE ), "approved", "true" ) ).isError() );
    }

    @Test
    void theDefinitionAndTheServerInstructionsNameTheArgument() {
        start( false );
        final McpSchema.Tool definition = tool( PageViewGate.ALLOW_ALL ).definition();
        final Map< ?, ? > property = ( Map< ?, ? > ) ToolSchemas.properties( definition.inputSchema() ).get( "approved" );
        assertEquals( "boolean", property.get( "type" ) );
        assertEquals( List.of( "slugs" ), ToolSchemas.required( definition.inputSchema() ) );
        for ( final String word : new String[] { "approved: true", "not_approved", "approved_text_unavailable",
                "attestations_off", "currentVersion" } ) {
            assertTrue( definition.description().contains( word ), word );
        }
        assertTrue( KnowledgeMcpInitializer.serverInstructions().contains( "approved: true" ) );
    }
}
