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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code POST /api/frontmatter/validate} must not tell a caller whether a page they may not view exists. */
class FrontmatterValidateResourceAccessTest {

    private static TestEngine engine;
    private static FrontmatterValidateResource servlet;

    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
        engine.saveText( "FmValSecretPage", "[{ALLOW view Admin}]\nrestricted" );
        engine.saveText( "FmValOpenPage", "open" );
        servlet = RestTestSupport.initServlet( FrontmatterValidateResource::new, engine );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    private record Answer( int status, String body ) {}

    private Answer post( final String json ) throws Exception {
        final HttpSession session = Mockito.mock( HttpSession.class );
        Mockito.doReturn( "anon-" + System.nanoTime() ).when( session ).getId();
        final HttpServletRequest req = HttpMockFactory.createHttpRequest( "/api/frontmatter/validate" );
        Mockito.doReturn( session ).when( req ).getSession();
        Mockito.doReturn( session ).when( req ).getSession( Mockito.anyBoolean() );
        Mockito.doReturn( new BufferedReader( new StringReader( json ) ) ).when( req ).getReader();
        final HttpServletResponse resp = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( resp ).getWriter();
        servlet.doPost( req, resp );
        final ArgumentCaptor< Integer > status = ArgumentCaptor.forClass( Integer.class );
        Mockito.verify( resp, Mockito.atMost( 1 ) ).setStatus( status.capture() );
        return new Answer( status.getAllValues().isEmpty() ? 200 : status.getValue(), sw.toString() );
    }

    private static String related( final String page ) {
        return "{\"frontmatter\":\"related: [" + page + "]\"}";
    }

    @Test
    void aRestrictedPageResolvesLikeAMissingOne() throws Exception {
        final Answer missing = post( related( "FmValNoSuchPage" ) );
        final Answer restricted = post( related( "FmValSecretPage" ) );
        assertEquals( missing.status(), restricted.status() );
        assertEquals( missing.body().replace( "FmValNoSuchPage", "<p>" ),
                restricted.body().replace( "FmValSecretPage", "<p>" ),
                "a page the caller may not view must be reported exactly as a missing one" );
    }

    @Test
    void aViewablePageStillResolves() throws Exception {
        final Answer open = post( related( "FmValOpenPage" ) );
        final Answer missing = post( related( "FmValNoSuchPage" ) );
        assertEquals( 0, JsonParser.parseString( open.body() ).getAsJsonObject().getAsJsonArray( "violations" ).size(),
                "a viewable page is not flagged: " + open.body() );
        assertTrue( JsonParser.parseString( missing.body() ).getAsJsonObject().getAsJsonArray( "violations" ).size() > 0,
                "a missing page is flagged: " + missing.body() );
    }

    @Test
    void aNonStringFrontmatterIsABadRequestNotAServerError() throws Exception {
        for ( final String json : new String[] { "{\"frontmatter\":[\"a\",\"b\"]}", "{\"frontmatter\":{\"a\":1}}" } ) {
            final Answer a = post( json );
            final JsonObject o = JsonParser.parseString( a.body() ).getAsJsonObject();
            assertEquals( 400, o.get( "status" ).getAsInt(), json );
        }
    }
}
