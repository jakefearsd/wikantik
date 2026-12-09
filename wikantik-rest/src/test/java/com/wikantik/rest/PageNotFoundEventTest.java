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

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code GET /api/pages/{name}} emits {@code page_not_found} for a missing latest page, not for other outcomes. */
class PageNotFoundEventTest {

    private static TestEngine engine;
    private static PageResource servlet;

    @BeforeAll
    static void start() throws Exception {
        engine = TestEngine.build();
        engine.saveText( "ReaderEventPresent", "Hello.\n" );
        servlet = RestTestSupport.initServlet( PageResource::new, engine );
    }

    @AfterAll
    static void stop() {
        if ( engine != null ) {
            engine.deleteQuietly( "ReaderEventPresent" );
            engine.stop();
        }
    }

    private static List< Map< String, String > > read( final String page, final String version, final String referer )
            throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/" + page );
        Mockito.doReturn( "/" + page ).when( request ).getPathInfo();
        Mockito.doReturn( "/api/pages/" + page ).when( request ).getRequestURI();
        Mockito.doReturn( version ).when( request ).getParameter( "version" );
        Mockito.doReturn( referer ).when( request ).getHeader( "Referer" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();
        return ReaderEventCapture.capture( () -> servlet.doGet( request, response ) );
    }

    @Test
    void aMissingPageEmitsPageNotFound() throws Exception {
        final List< Map< String, String > > out = read( "ReaderEventMissing", null, "https://example.com/from" );
        assertEquals( 1, out.size(), out.toString() );
        final Map< String, String > e = out.get( 0 );
        assertEquals( "page_not_found", e.get( "event.action" ) );
        assertEquals( "ReaderEventMissing", e.get( "wiki.page" ) );
        assertEquals( "/api/pages/ReaderEventMissing", e.get( "url.path" ) );
        assertEquals( "https://example.com/from", e.get( "http.request.referrer" ) );
    }

    @Test
    void anExistingPageEmitsNothing() throws Exception {
        assertTrue( read( "ReaderEventPresent", null, null ).isEmpty() );
    }

    @Test
    void aMissingSpecificVersionEmitsNothing() throws Exception {
        assertTrue( read( "ReaderEventPresent", "99", null ).isEmpty() );
    }
}
