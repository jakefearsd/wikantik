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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Session;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the answer to {@code PUT /api/pages/{name}} says about the page's design approval (DPA-51, DPA-53), on an
 * engine wired as at boot with the feature on, and off.
 */
@RequiresPostgres
class SaveApprovalOnRestTest {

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

    /** Saves a page with a canonical id and returns the id. */
    private static String create( final TestEngine on, final String slug ) throws Exception {
        final String id = AttestationFixture.newCanonicalId();
        on.saveText( slug, AttestationFixture.page( id, BODY ) );
        return id;
    }

    private static JsonObject put( final TestEngine on, final String slug, final String text ) throws Exception {
        final JsonObject sent = new JsonObject();
        sent.addProperty( "content", text );
        return send( on, slug, sent, false );
    }

    /** {@code PATCH}: merges {@code field} into the page's frontmatter. */
    private static JsonObject patch( final TestEngine on, final String slug, final String field, final String value )
            throws Exception {
        final JsonObject metadata = new JsonObject();
        metadata.addProperty( field, value );
        final JsonObject sent = new JsonObject();
        sent.add( "metadata", metadata );
        return send( on, slug, sent, true );
    }

    private static JsonObject send( final TestEngine on, final String slug, final JsonObject sent, final boolean patch )
            throws Exception {
        final HttpSession session = mock( HttpSession.class );
        when( session.getId() ).thenReturn( "janne-" + System.nanoTime() );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/" + slug );
        when( request.getPathInfo() ).thenReturn( "/" + slug );
        when( request.getSession() ).thenReturn( session );
        when( request.getSession( anyBoolean() ) ).thenReturn( session );
        final Session wikiSession = SessionMonitor.getInstance( on ).find( session );
        assertTrue( on.getManager( AuthenticationManager.class )
                .login( wikiSession, request, Users.JANNE, Users.JANNE_PASS ) );
        when( request.getReader() ).thenReturn( new BufferedReader( new StringReader( sent.toString() ) ) );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final StringWriter written = new StringWriter();
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        if ( patch ) {
            new PageResource( on ).doPatch( request, response );
        } else {
            new PageResource( on ).doPut( request, response );
        }
        final JsonObject answer = JsonParser.parseString( written.toString() ).getAsJsonObject();
        assertTrue( answer.has( "success" ), answer.toString() );
        return answer;
    }

    private static List< String > warnedFields( final JsonObject answer ) {
        final JsonArray warnings = answer.has( "warnings" ) ? answer.getAsJsonArray( "warnings" ) : new JsonArray();
        return warnings.asList().stream().map( w -> w.getAsJsonObject() )
                .filter( w -> "approval.field".equals( w.get( "code" ).getAsString() ) )
                .map( w -> w.get( "field" ).getAsString() ).toList();
    }

    private static String withField( final String id, final String field ) {
        return "---\ncanonical_id: " + id + "\n" + field + "\n---\n\n" + BODY + "\n";
    }

    @Test
    void aBodySaveToAnApprovedPageAnswersWhatChanged() throws Exception {
        final String id = create( engine, "SaveRestBody" );
        AttestationFixture.approveText( engine, id, "SaveRestBody", 1 );

        final JsonObject answer = put( engine, "SaveRestBody",
                AttestationFixture.page( id, BODY.replace( "One.", "Two." ) ) );

        assertTrue( answer.has( "approval" ), answer.toString() );
        final JsonObject approval = answer.getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", approval.get( "state" ).getAsString(), answer.toString() );
        assertEquals( "OLD-01", approval.getAsJsonArray( "changed" ).get( 0 ).getAsString(), answer.toString() );
        assertEquals( AttestationFixture.APPROVER, approval.get( "by" ).getAsString() );
        assertEquals( AttestationFixture.SOURCE_ITEM, approval.get( "item" ).getAsString() );
        assertEquals( 1, approval.get( "version" ).getAsInt() );
    }

    @Test
    void aFrontmatterOnlySaveToAnApprovedPageAnswersApproved() throws Exception {
        final String id = create( engine, "SaveRestFrontmatter" );
        AttestationFixture.approveText( engine, id, "SaveRestFrontmatter", 1 );

        final JsonObject answer = put( engine, "SaveRestFrontmatter", withField( id, "title: Renamed" ) );

        assertTrue( answer.has( "approval" ), answer.toString() );
        assertEquals( "approved", answer.getAsJsonObject( "approval" ).get( "state" ).getAsString(), answer.toString() );
        assertFalse( answer.getAsJsonObject( "approval" ).has( "changed" ) );
    }

    @Test
    void aSaveToAPageWithoutAnApprovalCarriesNone() throws Exception {
        final String id = create( engine, "SaveRestNone" );
        assertFalse( put( engine, "SaveRestNone", AttestationFixture.page( id, "Other." ) ).has( "approval" ) );

        // A page whose only approval was taken back has none that counts.
        final String withdrawn = create( engine, "SaveRestWithdrawn" );
        AttestationFixture.withdraw( AttestationFixture.approveText( engine, withdrawn, "SaveRestWithdrawn", 1 ),
                withdrawn, "SaveRestWithdrawn" );
        assertFalse( put( engine, "SaveRestWithdrawn", AttestationFixture.page( withdrawn, "Other." ) )
                .has( "approval" ) );
    }

    @Test
    void anApprovalFieldInTheFrontmatterOfAnAttestedPageIsSavedWithAWarning() throws Exception {
        final String id = create( engine, "SaveRestField" );
        AttestationFixture.approveText( engine, id, "SaveRestField", 1 );

        final JsonObject answer = put( engine, "SaveRestField", withField( id,
                "approved_version: 1\napproved_by: Me\napproved_at: 2026-01-01\napproved_how: chat\nstatus: active" ) );

        assertEquals( List.of( "approved_version", "approved_by", "approved_at", "approved_how" ),
                warnedFields( answer ), answer.toString() );
        final String message = answer.getAsJsonArray( "warnings" ).toString();
        assertTrue( message.contains( "`approval` object" ), message );
    }

    @Test
    void anApprovalFieldOnAPageWithoutAnAttestationGivesNoWarning() throws Exception {
        final String id = create( engine, "SaveRestFieldNone" );

        assertEquals( List.of(),
                warnedFields( put( engine, "SaveRestFieldNone", withField( id, "approved_version: 1" ) ) ) );
    }

    @Test
    void aMetadataPatchToAnApprovedPageAnswersApprovedAndWarnsOfAnApprovalField() throws Exception {
        final String id = create( engine, "SaveRestPatch" );
        AttestationFixture.approveText( engine, id, "SaveRestPatch", 1 );

        final JsonObject answer = patch( engine, "SaveRestPatch", "approved_version", "1" );

        assertTrue( answer.has( "approval" ), answer.toString() );
        assertEquals( "approved", answer.getAsJsonObject( "approval" ).get( "state" ).getAsString(), answer.toString() );
        assertEquals( List.of( "approved_version" ), warnedFields( answer ), answer.toString() );
    }

    @Test
    void aMetadataPatchToAPageWithoutAnAttestationSaysNothingAboutApproval() throws Exception {
        create( engine, "SaveRestPatchNone" );

        final JsonObject answer = patch( engine, "SaveRestPatchNone", "approved_version", "1" );

        assertFalse( answer.has( "approval" ), answer.toString() );
        assertFalse( answer.has( "warnings" ) && !warnedFields( answer ).isEmpty(), answer.toString() );
    }

    @Test
    void withTheFeatureOffASaveSaysNothingAboutApproval() throws Exception {
        final TestEngine off = AttestationFixture.start( false );
        try {
            final String id = create( off, "SaveRestOff" );
            AttestationFixture.approve( id, "SaveRestOff", 1 );

            final JsonObject answer = put( off, "SaveRestOff", withField( id, "approved_version: 1" ) );

            assertFalse( answer.has( "approval" ), answer.toString() );
            assertEquals( List.of(), warnedFields( answer ) );
        } finally {
            off.stop();
        }
    }
}
