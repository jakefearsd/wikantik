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
package com.wikantik.mcp.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.mcp.McpToolRegistry;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What {@code update_page} says about the page's design approval (DPA-51, DPA-53), through the tool the registry
 * builds, on an engine wired as at boot with the feature on, and off.
 */
@RequiresPostgres
class UpdatePageApprovalTest {

    private static final String BODY = "Intro.\n\n### OLD-01: Cents\n\nOne.";

    private static TestEngine engine;

    @BeforeAll
    static void start() {
        AttestationFixture.truncate();
        engine = AttestationFixture.start( true );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    private static String create( final TestEngine on, final String slug ) throws Exception {
        final String id = AttestationFixture.newCanonicalId();
        on.saveText( slug, AttestationFixture.page( id, BODY ) );
        return id;
    }

    private static JsonObject update( final TestEngine on, final String slug, final Map< String, Object > change ) {
        final McpTool tool = new McpToolRegistry( on ).authorConfigurableTools().stream()
                .filter( t -> UpdatePageTool.TOOL_NAME.equals( t.name() ) ).findFirst().orElseThrow();
        final Map< String, Object > arguments = new LinkedHashMap<>( change );
        arguments.put( "slug", slug );
        arguments.put( "expectedContentHash", McpToolUtils.computeContentHash(
                on.getManager( PageManager.class ).getPureText( slug, PageProvider.LATEST_VERSION ) ) );
        final McpSchema.CallToolResult result = tool.execute( arguments );
        final JsonObject answer = JsonParser.parseString(
                ( (McpSchema.TextContent) result.content().get( 0 ) ).text() ).getAsJsonObject();
        assertTrue( answer.has( "updated" ) && answer.get( "updated" ).getAsBoolean(), answer.toString() );
        return answer;
    }

    private static List< String > warnedFields( final JsonObject answer ) {
        final JsonArray warnings = answer.has( "frontmatterWarnings" )
                ? answer.getAsJsonArray( "frontmatterWarnings" ) : new JsonArray();
        return warnings.asList().stream().map( w -> w.getAsJsonObject() )
                .filter( w -> "approval.field".equals( w.get( "code" ).getAsString() ) )
                .map( w -> w.get( "field" ).getAsString() ).toList();
    }

    @Test
    void aBodySaveToAnApprovedPageAnswersWhatChanged() throws Exception {
        final String id = create( engine, "SaveMcpBody" );
        AttestationFixture.approveText( engine, id, "SaveMcpBody", 1 );

        final JsonObject answer = update( engine, "SaveMcpBody",
                Map.of( "content", BODY.replace( "One.", "Two." ) ) );

        assertTrue( answer.has( "approval" ), answer.toString() );
        final JsonObject approval = answer.getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", approval.get( "state" ).getAsString(), answer.toString() );
        assertEquals( "OLD-01", approval.getAsJsonArray( "changed" ).get( 0 ).getAsString(), answer.toString() );
        assertEquals( AttestationFixture.APPROVER, approval.get( "by" ).getAsString() );
        assertEquals( AttestationFixture.SOURCE_ITEM, approval.get( "item" ).getAsString() );
    }

    @Test
    void aFrontmatterOnlySaveToAnApprovedPageAnswersApproved() throws Exception {
        final String id = create( engine, "SaveMcpFrontmatter" );
        AttestationFixture.approveText( engine, id, "SaveMcpFrontmatter", 1 );

        final JsonObject answer = update( engine, "SaveMcpFrontmatter",
                Map.of( "metadata", Map.of( "title", "Renamed" ) ) );

        assertTrue( answer.has( "approval" ), answer.toString() );
        assertEquals( "approved", answer.getAsJsonObject( "approval" ).get( "state" ).getAsString(), answer.toString() );
    }

    @Test
    void aSaveToAPageWithoutAnApprovalCarriesNone() throws Exception {
        create( engine, "SaveMcpNone" );

        assertFalse( update( engine, "SaveMcpNone", Map.of( "content", "Other." ) ).has( "approval" ) );
    }

    @Test
    void anApprovalFieldInTheFrontmatterOfAnAttestedPageIsSavedWithAWarning() throws Exception {
        final String id = create( engine, "SaveMcpField" );
        AttestationFixture.approveText( engine, id, "SaveMcpField", 1 );

        final JsonObject answer = update( engine, "SaveMcpField",
                Map.of( "metadata", Map.of( "approved_version", 1 ) ) );

        assertEquals( List.of( "approved_version" ), warnedFields( answer ), answer.toString() );
    }

    @Test
    void anApprovalFieldOnAPageWithoutAnAttestationGivesNoWarning() throws Exception {
        create( engine, "SaveMcpFieldNone" );

        assertEquals( List.of(), warnedFields( update( engine, "SaveMcpFieldNone",
                Map.of( "metadata", Map.of( "approved_version", 1 ) ) ) ) );
    }

    @Test
    void withTheFeatureOffASaveSaysNothingAboutApproval() throws Exception {
        final TestEngine off = AttestationFixture.start( false );
        try {
            final String id = create( off, "SaveMcpOff" );
            AttestationFixture.approve( id, "SaveMcpOff", 1 );

            final JsonObject answer = update( off, "SaveMcpOff", Map.of( "metadata", Map.of( "approved_version", 1 ) ) );

            assertFalse( answer.has( "approval" ), answer.toString() );
            assertEquals( List.of(), warnedFields( answer ) );
        } finally {
            off.stop();
        }
    }
}
