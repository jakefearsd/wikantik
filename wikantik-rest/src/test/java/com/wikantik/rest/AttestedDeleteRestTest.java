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

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.*;

/** The REST delete calls on an attested page (DPA-25): the page call, the bulk delete and the version purge. */
@RequiresPostgres
class AttestedDeleteRestTest {

    private static final String PAGE = "AttestedRestPage";

    private final Gson gson = new Gson();
    private TestEngine engine;
    private PageManager pages;
    private String cid;

    @BeforeEach
    void setUp() throws Exception {
        AttestationFixture.truncate();
        cid = AttestationFixture.newCanonicalId();
        engine = AttestationFixture.start( true );
        pages = engine.getManager( PageManager.class );
        for ( int i = 1; i <= 4; i++ ) {
            engine.saveText( PAGE, AttestationFixture.page( cid, "Body " + i + "." ) );
        }
    }

    @AfterEach
    void tearDown() {
        AttestationFixture.truncate();
        engine.deleteQuietly( PAGE );
        engine.stop();
    }

    private static void assertNames( final String message ) {
        for ( final String part : new String[] { AttestationFixture.APPROVER, AttestationFixture.ACTED_AT.toString(),
                "version 2", AttestationFixture.SOURCE_ITEM, "administrator", "release" } ) {
            assertTrue( message.contains( part ), "'" + part + "' is missing from: " + message );
        }
    }

    @Test
    void thePageCallAnswers409Attested() throws Exception {
        AttestationFixture.approve( cid, PAGE, 2 );
        final PageResource resource = Mockito.spy( RestTestSupport.initServlet( PageResource::new, engine ) );
        Mockito.doReturn( true ).when( resource ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/" + PAGE );
        Mockito.doReturn( "/" + PAGE ).when( request ).getPathInfo();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter body = new StringWriter();
        Mockito.doReturn( new PrintWriter( body ) ).when( response ).getWriter();

        resource.doDelete( request, response );

        final JsonObject answer = gson.fromJson( body.toString(), JsonObject.class );
        Mockito.verify( response ).setStatus( HttpServletResponse.SC_CONFLICT );
        assertEquals( "attested", answer.get( "reason" ).getAsString(), body.toString() );
        assertNames( answer.get( "message" ).getAsString() );
        assertTrue( pages.pageExists( PAGE ) );
    }

    private JsonObject post( final String path, final String body ) throws Exception {
        final AdminContentResource resource = new AdminContentResource( engine );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/admin/content" + path );
        Mockito.doReturn( path ).when( request ).getPathInfo();
        Mockito.doReturn( new BufferedReader( new StringReader( body ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter answer = new StringWriter();
        Mockito.doReturn( new PrintWriter( answer ) ).when( response ).getWriter();
        resource.doPost( request, response );
        return gson.fromJson( answer.toString(), JsonObject.class );
    }

    @Test
    void theBulkDeleteReportsTheAttestedPageAndDeletesTheRest() throws Exception {
        AttestationFixture.approve( cid, PAGE, 2 );
        engine.saveText( "AttestedRestOther", "Nothing attests this one." );

        final JsonObject answer = post( "/bulk-delete", "{\"pages\":[\"" + PAGE + "\",\"AttestedRestOther\"]}" );

        assertEquals( "[\"AttestedRestOther\"]", answer.get( "deleted" ).toString(), answer.toString() );
        final JsonObject failed = answer.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject();
        assertEquals( PAGE, failed.get( "page" ).getAsString() );
        assertEquals( "attested", failed.get( "reason" ).getAsString() );
        assertNames( failed.get( "error" ).getAsString() );
        assertTrue( pages.pageExists( PAGE ) );
    }

    @Test
    void thePurgeKeepsAttestedVersionsAndReportsThem() throws Exception {
        AttestationFixture.approve( cid, PAGE, 2 );
        final String approved = pages.getPureText( PAGE, 2 );

        final JsonObject answer = post( "/purge-versions", "{\"page\":\"" + PAGE + "\",\"keepLatest\":1}" );

        assertEquals( 2, answer.get( "purged" ).getAsInt(), answer.toString() );
        assertEquals( 1, answer.get( "kept" ).getAsInt(), answer.toString() );
        assertEquals( 2, answer.get( "remaining" ).getAsInt(), answer.toString() );
        assertEquals( approved, pages.getPureText( PAGE, 2 ) );
        assertEquals( 2, pages.getVersionHistory( PAGE ).size() );
    }
}
