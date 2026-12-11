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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Malformed values in a page-API JSON body are a 400, never a 500 and never a silently disabled guard
 * (bug hunt 2026-12-10: P3 metadata, P10 expectedVersion, S5 booleans).
 */
class PageApiInputValidationTest {

    private static TestEngine engine;
    private static PageResource servlet;
    private final Gson gson = new Gson();

    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
        servlet = RestTestSupport.initServlet( PageResource::new, engine );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.deleteQuietly( "InputValPut", "InputValPatch", "InputValLock", "InputValRename", "InputValRenamed" );
            engine.stop();
        }
    }

    private JsonObject send( final String method, final String path, final String rawBody ) throws Exception {
        final PageResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages" + path );
        Mockito.doReturn( path ).when( request ).getPathInfo();
        Mockito.doReturn( new BufferedReader( new StringReader( rawBody ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        switch ( method ) {
            case "PUT" -> spy.doPut( request, response );
            case "PATCH" -> spy.doPatch( request, response );
            default -> spy.doPost( request, response );
        }
        return gson.fromJson( sw.toString(), JsonObject.class );
    }

    private static void assert400( final JsonObject res ) {
        assertTrue( res.has( "error" ) && res.get( "error" ).getAsBoolean(), res.toString() );
        assertEquals( 400, res.get( "status" ).getAsInt(), res.toString() );
    }

    // ---- P3

    @ParameterizedTest
    @ValueSource( strings = { "{\"content\":\"x\",\"metadata\":{\"tags\":null}}",
            "{\"content\":\"x\",\"metadata\":{\"cluster\":null,\"type\":null}}",
            "{\"content\":\"x\",\"metadata\":\"s\"}",
            "{\"content\":\"x\",\"metadata\":null}",
            "{\"content\":\"x\",\"metadata\":[1]}" } )
    void putWithMalformedMetadataIs400( final String body ) throws Exception {
        assert400( send( "PUT", "/InputValPut", body ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "{\"metadata\":\"s\"}", "{\"metadata\":null}", "{\"metadata\":{\"tags\":null}}" } )
    void patchWithMalformedMetadataIs400( final String body ) throws Exception {
        engine.saveText( "InputValPatch", "body" );
        assert400( send( "PATCH", "/InputValPatch", body ) );
    }

    // ---- P4

    @Test
    void aSelfReferencingYamlAliasIsNotA500() throws Exception {
        final JsonObject res = send( "PUT", "/InputValPut",
                "{\"content\":\"---\\na: &a [*a]\\n---\\nb\"}" );
        final int status = res.has( "status" ) ? res.get( "status" ).getAsInt() : 200;
        assertTrue( status == 200 || status == 400 || status == 422, res.toString() );
    }

    // ---- P10

    @ParameterizedTest
    @ValueSource( strings = { "\"abc\"", "null", "-5", "1.5", "99999999999", "true", "{}" } )
    void aMalformedExpectedVersionIs400AndWritesNothing( final String value ) throws Exception {
        engine.saveText( "InputValLock", "original" );
        assert400( send( "PUT", "/InputValLock", "{\"content\":\"overwritten\",\"expectedVersion\":" + value + "}" ) );
        assertEquals( "original", engine.getManager( PageManager.class ).getPureText( "InputValLock", -1 ).trim() );
    }

    @Test
    void aMalformedExpectedContentHashIs400() throws Exception {
        engine.saveText( "InputValLock", "original" );
        assert400( send( "PUT", "/InputValLock", "{\"content\":\"overwritten\",\"expectedContentHash\":5}" ) );
    }

    // ---- S5

    @ParameterizedTest
    @ValueSource( strings = { "\"yes\"", "\"x\"", "1", "{}" } )
    void aMalformedChangeReferrersIs400AndRenamesNothing( final String value ) throws Exception {
        engine.saveText( "InputValRename", "x" );
        assert400( send( "POST", "/InputValRename/rename",
                "{\"newName\":\"InputValRenamed\",\"changeReferrers\":" + value + "}" ) );
        assertFalse( engine.getManager( PageManager.class ).pageExists( "InputValRenamed" ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "\"yes\"", "\"x\"", "1" } )
    void aMalformedReplaceMetadataIs400( final String value ) throws Exception {
        assert400( send( "PUT", "/InputValPut",
                "{\"content\":\"x\",\"metadata\":{\"type\":\"a\"},\"replaceMetadata\":" + value + "}" ) );
    }

    @Test
    void wellFormedValuesStillWork() throws Exception {
        final JsonObject res = send( "PUT", "/InputValPut",
                "{\"content\":\"x\",\"metadata\":{\"type\":\"a\"},\"replaceMetadata\":true}" );
        assertTrue( res.get( "success" ).getAsBoolean(), res.toString() );
    }
}
