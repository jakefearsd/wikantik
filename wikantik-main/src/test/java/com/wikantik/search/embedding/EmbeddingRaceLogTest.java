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
package com.wikantik.search.embedding;

import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The page-save re-embed races a newer save of the same page: the newer save deletes the chunks this re-embed is
 * about to write vectors for, and the upsert fails on the foreign key. That benign race is one line, with the page,
 * the chunk count and the SQLState, and no stack trace; any other write failure keeps its WARN and its stack trace.
 * Neither ever carries the vector or the batch SQL (a 1,024-float vector made each such line about 49 KB).
 */
@RequiresPostgres
class EmbeddingRaceLogTest {

    private static final String MODEL = "qwen3-embedding-0.6b";
    private static final int DIM = 1024;
    private static final List< String > LOGGERS = List.of(
        EmbeddingIndexService.class.getName(), AsyncEmbeddingIndexListener.class.getName() );

    private static DataSource dataSource;
    private TextEmbeddingClient client;
    private String page;
    private Capture capture;

    @BeforeAll
    static void initDataSource() {
        dataSource = PostgresTestDb.createDataSource();
    }

    @BeforeEach
    void setUp() throws SQLException {
        try ( Connection c = dataSource.getConnection(); Statement st = c.createStatement() ) {
            st.execute( "ALTER TABLE content_chunk_embeddings ADD COLUMN IF NOT EXISTS embedding vector(1024)" );
        }
        page = "RacePage" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 8 );
        client = mock( TextEmbeddingClient.class );
        when( client.dimension() ).thenReturn( DIM );
        when( client.modelName() ).thenReturn( MODEL );
        capture = Capture.begin();
    }

    @AfterEach
    void tearDown() throws SQLException {
        capture.end();
        try ( Connection c = dataSource.getConnection();
              PreparedStatement ps = c.prepareStatement( "DELETE FROM kg_content_chunks WHERE page_name = ?" ) ) {
            ps.setString( 1, page );
            ps.executeUpdate();
        }
    }

    @Test
    void theChunksOfANewerSaveRaceIsOneLineWithPageCountAndSqlState() throws Exception {
        final List< UUID > ids = seedChunks( 3 );
        embedThenDeleteChunks( DIM );

        assertThrows( RuntimeException.class, () -> new EmbeddingIndexService( dataSource, client, 32 ).indexChunks( ids, MODEL ) );

        final List< Line > lines = capture.lines();
        assertEquals( 1, lines.size(), "the benign race is a single line: " + lines );
        final Line line = lines.get( 0 );
        assertTrue( line.level().isLessSpecificThan( Level.INFO ), "a benign race is not a warning: " + line );
        assertNull( line.thrown(), "no stack trace for the benign race" );
        assertTrue( line.message().contains( "page=" + page ), line.message() );
        assertTrue( line.message().contains( "chunks=3" ), line.message() );
        assertTrue( line.message().contains( "sqlState=23503" ), line.message() );
        assertCarriesNoVectorOrSql( line );
    }

    @Test
    void theRaceThroughTheAsyncListenerIsStillOneLine() throws Exception {
        final List< UUID > ids = seedChunks( 2 );
        embedThenDeleteChunks( DIM );
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final AsyncEmbeddingIndexListener listener =
            new AsyncEmbeddingIndexListener( new EmbeddingIndexService( dataSource, client, 32 ), MODEL, executor );

        listener.accept( ids );
        executor.shutdown();
        assertTrue( executor.awaitTermination( 30, TimeUnit.SECONDS ) );

        final List< Line > lines = capture.lines();
        assertEquals( 1, lines.size(), "the listener adds nothing for the benign race: " + lines );
        assertNull( lines.get( 0 ).thrown() );
        assertCarriesNoVectorOrSql( lines.get( 0 ) );
    }

    @Test
    void anyOtherWriteFailureKeepsItsWarningAndStackTraceButNoVectorOrSql() throws Exception {
        final List< UUID > ids = seedChunks( 1 );
        // A vector of the wrong dimension fails the vector(1024) cast: a real failure, not the race.
        when( client.embed( ArgumentMatchers.anyList(), ArgumentMatchers.eq( EmbeddingKind.DOCUMENT ) ) )
            .thenAnswer( inv -> {
                final List< String > texts = inv.getArgument( 0 );
                final List< float[] > out = new ArrayList<>();
                for ( int i = 0; i < texts.size(); i++ ) {
                    out.add( new float[] { 0.123456f, 0.654321f, 0.111111f } );
                }
                return out;
            } );

        final RuntimeException thrown = assertThrows( RuntimeException.class,
            () -> new EmbeddingIndexService( dataSource, client, 32 ).indexChunks( ids, MODEL ) );

        final List< Line > lines = capture.lines();
        assertFalse( lines.isEmpty() );
        final Line line = lines.get( 0 );
        assertEquals( Level.WARN, line.level(), line.toString() );
        assertNotNull( line.thrown(), "a real failure keeps its stack trace" );
        assertTrue( line.message().contains( "page=" + page ), line.message() );
        assertTrue( line.message().contains( "sqlState=" ), line.message() );
        for ( final Line l : lines ) {
            assertCarriesNoVectorOrSql( l );
        }
        assertFalse( stackOf( thrown ).contains( "INSERT INTO" ), "the propagated exception carries no batch SQL" );
        assertFalse( stackOf( thrown ).contains( "0.123456" ), "the propagated exception carries no vector" );
    }

    // ---------------------------------------------------------------- helpers

    private static void assertCarriesNoVectorOrSql( final Line line ) {
        final String all = line.message() + ( line.thrown() == null ? "" : stackOf( line.thrown() ) );
        assertFalse( all.contains( "INSERT INTO" ), "no batch SQL in the log: " + abbreviate( all ) );
        assertFalse( all.contains( "::vector" ), "no batch SQL in the log: " + abbreviate( all ) );
        assertFalse( all.contains( "0.123456" ), "no vector in the log: " + abbreviate( all ) );
        assertFalse( all.matches( "(?s).*\\[-?0\\.\\d+,-?0\\.\\d+.*" ), "no vector in the log: " + abbreviate( all ) );
        assertTrue( line.message().length() < 1_000, "the message stays small: " + line.message().length() + " chars" );
    }

    private static String abbreviate( final String s ) {
        return s.length() > 600 ? s.substring( 0, 600 ) + "…" : s;
    }

    private static String stackOf( final Throwable t ) {
        final StringWriter sw = new StringWriter();
        t.printStackTrace( new PrintWriter( sw ) );
        return sw.toString();
    }

    /** The embed call succeeds, and while it runs a newer save of the page deletes its chunks. */
    private void embedThenDeleteChunks( final int dim ) {
        when( client.embed( ArgumentMatchers.anyList(), ArgumentMatchers.eq( EmbeddingKind.DOCUMENT ) ) )
            .thenAnswer( inv -> {
                try ( Connection c = dataSource.getConnection();
                      PreparedStatement ps = c.prepareStatement( "DELETE FROM kg_content_chunks WHERE page_name = ?" ) ) {
                    ps.setString( 1, page );
                    ps.executeUpdate();
                }
                final List< String > texts = inv.getArgument( 0 );
                final List< float[] > out = new ArrayList<>();
                for ( int i = 0; i < texts.size(); i++ ) {
                    final float[] v = new float[ dim ];
                    for ( int j = 0; j < dim; j++ ) {
                        v[ j ] = 0.123456f;
                    }
                    out.add( v );
                }
                return out;
            } );
    }

    private List< UUID > seedChunks( final int n ) throws SQLException {
        final List< UUID > ids = new ArrayList<>();
        try ( Connection c = dataSource.getConnection();
              PreparedStatement ps = c.prepareStatement( "INSERT INTO kg_content_chunks "
                  + "(page_name, chunk_index, text, char_count, token_count_estimate, content_hash) "
                  + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id" ) ) {
            for ( int i = 0; i < n; i++ ) {
                ps.setString( 1, page );
                ps.setInt( 2, i );
                ps.setString( 3, "race chunk #" + i );
                ps.setInt( 4, 12 );
                ps.setInt( 5, 4 );
                ps.setString( 6, "racehash" + i );
                try ( ResultSet rs = ps.executeQuery() ) {
                    rs.next();
                    ids.add( rs.getObject( 1, UUID.class ) );
                }
            }
        }
        return ids;
    }

    record Line( Level level, String message, Throwable thrown ) {}

    /** Captures every line the embedding loggers write at DEBUG and above (TRACE is never on in production). */
    private static final class Capture extends AbstractAppender {

        private final List< Line > lines = new CopyOnWriteArrayList<>();
        private final List< LoggerConfig > touched = new ArrayList<>();
        private final List< Level > previous = new ArrayList<>();
        private final List< Boolean > created = new ArrayList<>();

        private Capture() {
            super( "EmbeddingRaceCapture", null, null, true, Property.EMPTY_ARRAY );
        }

        static Capture begin() {
            final Capture c = new Capture();
            c.start();
            final LoggerContext ctx = ( LoggerContext ) LogManager.getContext( false );
            final Configuration config = ctx.getConfiguration();
            for ( final String name : LOGGERS ) {
                LoggerConfig own = config.getLoggerConfig( name );
                final boolean fresh = !name.equals( own.getName() );
                if ( fresh ) {
                    own = new LoggerConfig( name, Level.ALL, false );
                    config.addLogger( name, own );
                }
                c.touched.add( own );
                c.previous.add( own.getLevel() );
                c.created.add( fresh );
                own.addAppender( c, Level.ALL, null );
                own.setLevel( Level.ALL );
            }
            ctx.updateLoggers();
            return c;
        }

        void end() {
            final LoggerContext ctx = ( LoggerContext ) LogManager.getContext( false );
            for ( int i = 0; i < touched.size(); i++ ) {
                final LoggerConfig own = touched.get( i );
                own.removeAppender( getName() );
                own.setLevel( previous.get( i ) );
                if ( created.get( i ) ) {
                    ctx.getConfiguration().removeLogger( own.getName() );
                }
            }
            ctx.updateLoggers();
            stop();
        }

        @Override
        public void append( final LogEvent event ) {
            if ( event.getLevel().isMoreSpecificThan( Level.DEBUG ) ) {
                lines.add( new Line( event.getLevel(), event.getMessage().getFormattedMessage(), event.getThrown() ) );
            }
        }

        List< Line > lines() {
            return List.copyOf( lines );
        }
    }
}
