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
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.filters.PageFilter;
import com.wikantik.filters.FilterManager;
import com.wikantik.jdbc.guard.WriteRefusedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A save that passed {@link HaRoleFilter} while ACTIVE and was then refused by the write guard (the JVM was frozen past
 * its lease deadline) answers 503 with {@code Retry-After: 5}, never 500.
 */
class WriteRefusedAnswerTest {

    private static TestEngine engine;
    private static PageResource servlet;

    @BeforeAll
    static void start() throws Exception {
        engine = TestEngine.build();
        servlet = RestTestSupport.initServlet( PageResource::new, engine );
        engine.getManager( FilterManager.class ).addPageFilter( new PageFilter() {
            @Override
            public String preSave( final Context context, final String content ) {
                final String name = context.getPage().getName();
                if ( name.startsWith( "WriteRefusedFence" ) ) {
                    throw new IllegalStateException( new ProviderException( "save failed",
                            new WriteRefusedException( "page text", "closed" ) ) );
                }
                if ( name.startsWith( "WriteRefusedOther" ) ) {
                    throw new IllegalStateException( new ProviderException( "disk full" ) );
                }
                return content;
            }
        }, 0 );
    }

    @AfterAll
    static void stop() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    private record Answer( HttpServletResponse response, String body ) { }

    private Answer put( final String pageName ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/pages/" + pageName );
        Mockito.doReturn( "/" + pageName ).when( request ).getPathInfo();
        final JsonObject b = new JsonObject();
        b.addProperty( "content", "hello" );
        b.addProperty( "expectedVersion", 0 );
        Mockito.doReturn( new BufferedReader( new StringReader( b.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doPut( request, response );
        return new Answer( response, sw.toString() );
    }

    @Test
    void aSaveRefusedByTheWriteGuardAnswers503RetryAfterNotActiveWriter() throws Exception {
        final Answer a = put( "WriteRefusedFence1" );
        Mockito.verify( a.response() ).setStatus( 503 );
        Mockito.verify( a.response() ).setHeader( "Retry-After", "5" );
        assertTrue( a.body().contains( "\"error\":\"not-active-writer\"" ), a.body() );
        assertTrue( a.body().contains( "\"role\":" ), a.body() );
    }

    @Test
    void anUnrelatedProviderFailureStillAnswers500() throws Exception {
        final Answer a = put( "WriteRefusedOther1" );
        Mockito.verify( a.response() ).setStatus( 500 );
        Mockito.verify( a.response(), Mockito.never() ).setHeader( Mockito.eq( "Retry-After" ), Mockito.anyString() );
        assertEquals( 500, new com.google.gson.Gson().fromJson( a.body(), JsonObject.class ).get( "status" ).getAsInt() );
    }
}
