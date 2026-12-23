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
import com.wikantik.api.core.Engine;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The visibility aggregates are memoised in the store, so every request must reach the same store: a repeated read
 * hits the memo, and an ingest (a different servlet, a different request) invalidates the memo the readers use.
 */
@RequiresPostgres
class InsightsSharedStoreTest {

    private static DataSource ds;

    @BeforeAll
    static void initDataSource() {
        ds = PostgresTestDb.createDataSource();
    }

    private com.wikantik.jdbc.guard.WriteGuards.Installed guard;

    private static com.wikantik.jdbc.guard.WriteGuard openButNotTheOpenSingleton() {
        final com.wikantik.jdbc.guard.WriteGuard g = mock( com.wikantik.jdbc.guard.WriteGuard.class );
        when( g.isOpen() ).thenReturn( true );
        return g;
    }

    @org.junit.jupiter.api.AfterEach
    void release() {
        guard.close();
        com.wikantik.insights.JdbcInsightsStore.release( ds );   // the memo must not leak into the next test
        com.wikantik.insights.JdbcInsightsStore.open( ds );
    }

    @BeforeEach
    void clean() {
        guard = com.wikantik.jdbc.guard.WriteGuards.install( openButNotTheOpenSingleton() );   // non-OPEN guard, writes allowed: lease mode
        PostgresTestDb.truncate( "search_visibility_snapshot" );
    }

    private static final class Reader extends InsightsResource {
        Reader() { super( null ); }
        @Override DataSource dataSource() { return com.wikantik.jdbc.guard.WriteGuards.wrap( ds ); }   // a new wrapper per lookup, as in lease mode
    }

    private static final class Ingester extends InsightsIngestResource {
        Ingester( final Engine engine ) { super( engine ); }
        @Override DataSource dataSource() { return com.wikantik.jdbc.guard.WriteGuards.wrap( ds ); }   // a new wrapper per lookup, as in lease mode
    }

    private static final class Body extends ServletInputStream {
        private final ByteArrayInputStream in;
        Body( final String s ) { in = new ByteArrayInputStream( s.getBytes( StandardCharsets.UTF_8 ) ); }
        @Override public boolean isFinished() { return in.available() == 0; }
        @Override public boolean isReady() { return true; }
        @Override public void setReadListener( final ReadListener l ) { /* unused */ }
        @Override public int read() { return in.read(); }
    }

    private static JsonObject ingest( final String engineName, final int impressions ) throws Exception {
        final Engine engine = mock( Engine.class );
        when( engine.getWikiProperties() ).thenReturn( new Properties() );
        final Ingester servlet = new Ingester( engine );
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        final StringWriter out = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( out ) );
        when( req.getInputStream() ).thenReturn( new Body( "{\"engine\":\"" + engineName + "\",\"site\":\"wiki.wikantik.com\","
            + "\"snapshot_date\":\"" + LocalDate.now() + "\",\"by_page\":[{\"key\":\"/wiki/A\",\"impressions\":" + impressions
            + ",\"clicks\":1,\"position\":3.0}]}" ) );
        servlet.doPost( req, resp );
        return JsonParser.parseString( out.toString() ).getAsJsonObject();
    }

    private static JsonObject acquisition() throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        final StringWriter out = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( out ) );
        new Reader().doGet( req, resp );   // a new servlet instance per call: only a shared store can memoise
        return JsonParser.parseString( out.toString() ).getAsJsonObject();
    }

    @Test
    void twoRequestsComputeTheAggregateOnceAndAnIngestShowsAtOnce() throws Exception {
        assertEquals( 1, ingest( "google", 100 ).get( "rows_upserted" ).getAsInt() );
        assertEquals( 100, acquisition().getAsJsonArray( "engines" ).get( 0 ).getAsJsonObject().get( "impressions" ).getAsInt() );

        try ( Connection c = ds.getConnection(); Statement st = c.createStatement() ) {
            st.execute( "UPDATE search_visibility_snapshot SET impressions = 900" );   // behind the store's back
        }
        assertEquals( 100, acquisition().getAsJsonArray( "engines" ).get( 0 ).getAsJsonObject().get( "impressions" ).getAsInt(),
            "the second request is served from the memo (one computation)" );

        ingest( "bing", 7 );   // a different servlet instance and request: must invalidate what the reader memoised

        final var engines = acquisition().getAsJsonArray( "engines" );
        assertEquals( 2, engines.size(), "a request after an ingest sees the new numbers" );
        assertEquals( 900, engines.get( 1 ).getAsJsonObject().get( "impressions" ).getAsInt() );
    }
}
