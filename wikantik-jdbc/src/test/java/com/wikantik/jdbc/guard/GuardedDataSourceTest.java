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
package com.wikantik.jdbc.guard;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PooledTestDataSource;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@RequiresPostgres
class GuardedDataSourceTest {

    private static final String INSERT =
        "INSERT INTO login_token(token_hash, login_name, origin, expires) VALUES(?, 'u', 'password', now() + interval '1 day')";
    private static final String HASH = "a".repeat( 64 );

    private final AtomicBoolean open = new AtomicBoolean( true );
    private final WriteGuard guard = new WriteGuard() {
        @Override public boolean isOpen() { return open.get(); }
        @Override public String describe() { return "test guard " + open.get(); }
    };
    private DataSource raw;
    private GuardedDataSource guarded;
    private Jdbc jdbc;

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "login_token" );
        raw = PostgresTestDb.createDataSource();
        open.set( true );
        guarded = new GuardedDataSource( raw, guard );
        jdbc = new Jdbc( guarded );
    }

    private int insert( final Jdbc j, final Connection c ) throws SQLException {
        return j.update( c, INSERT, ps -> ps.setString( 1, HASH ) );
    }

    private long count() throws SQLException {
        return new Jdbc( raw ).queryOne( "SELECT count(*) FROM login_token", ps -> { }, rs -> rs.getLong( 1 ) ).orElseThrow();
    }

    @Test
    void closedGuardConnectionRefusesInsert() {
        open.set( false );
        final SQLException e = assertThrows( SQLException.class, () -> jdbc.withConnection( c -> {
            try ( Statement st = c.createStatement() ) {
                st.executeUpdate( "INSERT INTO login_token(token_hash, login_name, origin, expires) VALUES('"
                    + HASH + "', 'u', 'password', now())" );
            }
            return null;
        } ) );
        assertEquals( "25006", e.getSQLState() );
    }

    @Test
    void closedGuardRefusesInsertReturningThroughQuery() {
        open.set( false );
        final SQLException e = assertThrows( SQLException.class, () -> jdbc.query(
            "INSERT INTO login_token(token_hash, login_name, origin, expires) VALUES(?, 'u', 'password', now()) RETURNING token_hash",
            ps -> ps.setString( 1, HASH ), rs -> rs.getString( 1 ) ) );
        assertEquals( "25006", e.getSQLState() );
    }

    @Test
    void closedGuardRefusesInsertReturningKeyAndBatchReturningKeys() {
        open.set( false );
        final long before = WriteGuards.refusals();
        assertThrows( WriteRefusedException.class, () -> jdbc.insertReturningKey( INSERT,
            ps -> ps.setString( 1, HASH ), rs -> rs.getString( 1 ) ) );
        assertThrows( WriteRefusedException.class, () -> jdbc.batchReturningKeys( INSERT,
            List.of( ps -> ps.setString( 1, HASH ) ), rs -> rs.getString( 1 ) ) );
        assertEquals( before + 2, WriteGuards.refusals() );
    }

    @Test
    void closedGuardStillReads() throws SQLException {
        open.set( false );
        assertEquals( 0L, jdbc.queryOne( "SELECT count(*) FROM login_token", ps -> { }, rs -> rs.getLong( 1 ) ).orElseThrow() );
    }

    @Test
    void connectionLentAfterGuardOpensWrites() throws SQLException {
        open.set( false );
        guarded.getConnection().close();
        open.set( true );
        assertEquals( 1, jdbc.update( INSERT, ps -> ps.setString( 1, HASH ) ) );
    }

    @Test
    void jdbcRefusesWriteAfterDeadlineOnConnectionLentBefore() throws SQLException {
        open.set( true );
        assertThrows( WriteRefusedException.class, () -> jdbc.inTransaction( c -> {
            open.set( false );
            return insert( jdbc, c );
        } ) );
        assertEquals( 0L, count() );
    }

    @Test
    void unguardedJdbcIsNeverRefused() throws SQLException {
        open.set( false );
        final Jdbc unguarded = Jdbc.unguarded( guarded );
        final int n = unguarded.inTransaction( c -> {
            unguarded.execute( c, "SET TRANSACTION READ WRITE" );
            return insert( unguarded, c );
        } );
        assertEquals( 1, n );
    }

    @Test
    void lendSetsReadWriteEvenIfPreviousResetFailed() throws SQLException {
        final PooledTestDataSource pool = new PooledTestDataSource( raw );
        final GuardedDataSource g = new GuardedDataSource( pool, guard );
        open.set( false );
        final Connection c = g.getConnection();
        c.setAutoCommit( false );
        assertThrows( SQLException.class, () -> {
            try ( Statement st = c.createStatement() ) {
                st.execute( "SELECT 1/0" );
            }
        } );
        c.close(); // RESET fails inside the aborted transaction; the close still happens
        open.set( true );
        assertEquals( 1, new Jdbc( g ).update( INSERT, ps -> ps.setString( 1, HASH ) ) );
        assertEquals( 1, pool.physicalConnectionsOpened() );
    }
}
