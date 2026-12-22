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
import com.wikantik.api.core.Session;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;

/** A metadata PATCH must not overwrite an edit that was saved between its read of the page and its save. */
class PagePatchLostEditTest {

    private static TestEngine engine;
    private static PageResource servlet;

    @BeforeAll
    static void start() throws Exception {
        engine = TestEngine.build( TestEngine.with( "wikantik.pageProvider", "VersioningFileProvider" ) );
        servlet = RestTestSupport.initServlet( PageResource::new, engine );
    }

    @AfterAll
    static void stop() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    private record Reply( HttpServletResponse response, String body ) {}

    private static Reply patch( final String page, final Runnable betweenReadAndSave ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/pages/" + page );
        Mockito.doReturn( "/" + page ).when( request ).getPathInfo();
        final Session session = SessionMonitor.getInstance( engine ).find( request.getSession() );
        engine.getManager( AuthenticationManager.class ).login( session, request, Users.ADMIN, Users.ADMIN_PASS );
        final JsonObject body = new JsonObject();
        final JsonObject metadata = new JsonObject();
        metadata.addProperty( "summary", "Patched summary." );
        body.add( "metadata", metadata );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        new PagePatchHandler( servlet, betweenReadAndSave ).handlePatch( request, response );
        return new Reply( response, sw.toString() );
    }

    private static String stored( final String page ) {
        return engine.getManager( PageManager.class ).getPureText( page, PageProvider.LATEST_VERSION ).replace( "\r\n", "\n" );
    }

    @Test
    void anEditSavedBetweenTheReadAndTheSaveIsKept() throws Exception {
        final String page = "RestPatchLostEdit";
        engine.saveText( page, "---\ntype: article\n---\nFirst body.\n" );
        final AtomicInteger runs = new AtomicInteger();

        final Reply reply = patch( page, () -> {
            if ( runs.getAndIncrement() == 0 ) {
                try {
                    engine.saveText( page, "---\ntype: article\n---\nSecond body, saved by someone else.\n" );
                } catch ( final Exception e ) {
                    throw new IllegalStateException( e );
                }
            }
        } );

        final String after = stored( page );
        assertTrue( after.contains( "Second body, saved by someone else." ), "the concurrent edit was lost:\n" + after + "\n" + reply.body() );
        assertTrue( after.contains( "Patched summary." ), "the patch was not applied:\n" + after );
        assertEquals( 2, runs.get(), "the patch was applied again to the new text" );
    }

    @Test
    void aPatchThatKeepsLosingTheRaceAnswersTheConflictPutAnswers() throws Exception {
        final String page = "RestPatchLostEditAlways";
        engine.saveText( page, "---\ntype: article\n---\nBody 0.\n" );
        final AtomicInteger n = new AtomicInteger();

        final Reply reply = patch( page, () -> {
            try {
                engine.saveText( page, "---\ntype: article\n---\nBody " + n.incrementAndGet() + ".\n" );
            } catch ( final Exception e ) {
                throw new IllegalStateException( e );
            }
        } );

        verify( reply.response() ).setStatus( HttpServletResponse.SC_CONFLICT );
        assertTrue( stored( page ).contains( "Body " + n.get() + "." ), "the last concurrent edit must stand" );
    }

    /** The frontmatter backfill must not overwrite an edit saved between its read of a page and its save. */
    @Test
    void theBackfillKeepsAnEditSavedBetweenItsReadAndItsSave() throws Exception {
        final String page = "RestBackfillLostEdit";
        engine.saveText( page, "Plain body, no frontmatter." );
        final PageManager real = engine.getManager( PageManager.class );
        final PageManager spy = Mockito.spy( real );
        final java.util.concurrent.atomic.AtomicBoolean edited = new java.util.concurrent.atomic.AtomicBoolean();
        Mockito.doAnswer( inv -> {
            final String text = ( String ) inv.callRealMethod();
            final com.wikantik.api.core.Page p = inv.getArgument( 0 );
            if ( page.equals( p.getName() ) && edited.compareAndSet( false, true ) ) {
                engine.saveText( page, "Edited by someone else meanwhile." );
            }
            return text;
        } ).when( spy ).getPureText( Mockito.any( com.wikantik.api.core.Page.class ) );
        final FrontmatterBackfillAdminHandlers h =
                new FrontmatterBackfillAdminHandlers( () -> spy, () -> null, () -> engine );

        final HttpServletResponse start = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( start ).getWriter();
        h.handlePostBackfillFrontmatter( start );
        final long deadline = System.currentTimeMillis() + 60_000;
        boolean running = true;
        while ( running && System.currentTimeMillis() < deadline ) {
            Thread.sleep( 100 );
            final StringWriter sw = new StringWriter();
            final HttpServletResponse st = HttpMockFactory.createHttpResponse();
            Mockito.doReturn( new PrintWriter( sw ) ).when( st ).getWriter();
            h.handleGetBackfillStatus( st );
            running = new com.google.gson.Gson().fromJson( sw.toString(), JsonObject.class ).get( "running" ).getAsBoolean();
        }

        assertTrue( edited.get(), "the concurrent edit was made" );
        assertTrue( stored( page ).contains( "Edited by someone else meanwhile." ),
                "the backfill overwrote a concurrent edit:\n" + stored( page ) );
    }
}
