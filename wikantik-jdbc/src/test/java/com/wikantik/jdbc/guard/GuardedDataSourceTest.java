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
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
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

    /** Hands back one physical connection on every lend; on return it rolls back but never resets session state. */
    private static DataSource keepingPool( final DataSource physical, final Connection[] holder ) {
        return new javax.sql.DataSource() {
            @Override public Connection getConnection() throws SQLException {
                if ( holder[ 0 ] == null ) holder[ 0 ] = physical.getConnection();
                final Connection real = holder[ 0 ];
                return ( Connection ) Proxy.newProxyInstance( Connection.class.getClassLoader(),
                    new Class< ? >[] { Connection.class }, ( p, m, a ) -> {
                        if ( m.getName().equals( "close" ) ) {
                            if ( !real.getAutoCommit() ) { real.rollback(); real.setAutoCommit( true ); }
                            return null;
                        }
                        try { return m.invoke( real, a ); } catch ( final InvocationTargetException e ) { throw e.getCause(); }
                    } );
            }
            @Override public Connection getConnection( final String u, final String pw ) { throw new UnsupportedOperationException(); }
            @Override public java.io.PrintWriter getLogWriter() { return null; }
            @Override public void setLogWriter( final java.io.PrintWriter out ) { }
            @Override public void setLoginTimeout( final int seconds ) { }
            @Override public int getLoginTimeout() { return 0; }
            @Override public java.util.logging.Logger getParentLogger() { return null; }
            @Override public < T > T unwrap( final Class< T > iface ) { throw new UnsupportedOperationException(); }
            @Override public boolean isWrapperFor( final Class< ? > iface ) { return false; }
        };
    }

    private static String readOnlySetting( final Connection c ) throws SQLException {
        try ( Statement st = c.createStatement(); var rs = st.executeQuery( "SHOW default_transaction_read_only" ) ) {
            rs.next();
            return rs.getString( 1 );
        }
    }

    @Test
    void cleanCloseResetsReadOnlyOnThePhysicalConnection() throws SQLException {
        final Connection[] holder = new Connection[ 1 ];
        final GuardedDataSource g = new GuardedDataSource( keepingPool( raw, holder ), guard );
        open.set( false );
        try ( Connection c = g.getConnection() ) {
            assertEquals( "on", readOnlySetting( c ) );
        }
        assertEquals( "off", readOnlySetting( holder[ 0 ] ) );
        holder[ 0 ].close();
    }

    @Test
    void lendSetsReadWriteEvenIfPreviousResetFailed() throws SQLException {
        final Connection[] holder = new Connection[ 1 ];
        final GuardedDataSource g = new GuardedDataSource( keepingPool( raw, holder ), guard );
        open.set( false );
        final Connection c = g.getConnection();
        c.setAutoCommit( false );
        assertThrows( SQLException.class, () -> {
            try ( Statement st = c.createStatement() ) {
                st.execute( "SELECT 1/0" );
            }
        } );
        c.close(); // RESET fails inside the aborted transaction; the session stays read-only
        assertEquals( "on", readOnlySetting( holder[ 0 ] ) );
        open.set( true );
        assertEquals( 1, new Jdbc( g ).update( INSERT, ps -> ps.setString( 1, HASH ) ) );
        holder[ 0 ].close();
    }

    @Test
    void connectionLentAfterGuardOpensWritesOnAConnectionLeftReadOnly() throws SQLException {
        final Connection[] holder = new Connection[ 1 ];
        final DataSource pool = keepingPool( raw, holder );
        open.set( false );
        final Connection c = pool.getConnection();
        try ( Statement st = c.createStatement() ) {
            st.execute( "SET default_transaction_read_only = on" );
        }
        c.close();
        open.set( true );
        assertEquals( 1, new Jdbc( new GuardedDataSource( pool, guard ) ).update( INSERT, ps -> ps.setString( 1, HASH ) ) );
        holder[ 0 ].close();
    }

    /** Like {@link #keepingPool} but every executed statement text is recorded in {@code sql}. */
    private static DataSource countingPool( final DataSource physical, final Connection[] holder, final List< String > sql ) {
        final DataSource inner = keepingPool( physical, holder );
        return new DelegatingPool( inner ) {
            @Override public Connection getConnection() throws SQLException {
                final Connection c = inner.getConnection();
                return ( Connection ) Proxy.newProxyInstance( Connection.class.getClassLoader(),
                    new Class< ? >[] { Connection.class }, ( p, m, a ) -> {
                        try {
                            final Object r = m.invoke( c, a );
                            if ( r instanceof Statement st && m.getName().equals( "createStatement" ) ) {
                                return Proxy.newProxyInstance( Statement.class.getClassLoader(),
                                    new Class< ? >[] { Statement.class }, ( p2, m2, a2 ) -> {
                                        if ( m2.getName().startsWith( "execute" ) && a2 != null && a2[ 0 ] instanceof String q ) {
                                            sql.add( q );
                                        }
                                        try { return m2.invoke( st, a2 ); } catch ( final InvocationTargetException e ) { throw e.getCause(); }
                                    } );
                            }
                            return r;
                        } catch ( final InvocationTargetException e ) { throw e.getCause(); }
                    } );
            }
        };
    }

    private abstract static class DelegatingPool implements DataSource {
        private final DataSource d;
        DelegatingPool( final DataSource d ) { this.d = d; }
        @Override public Connection getConnection( final String u, final String pw ) { throw new UnsupportedOperationException(); }
        @Override public java.io.PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter( final java.io.PrintWriter out ) { }
        @Override public void setLoginTimeout( final int seconds ) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public java.util.logging.Logger getParentLogger() { return null; }
        @Override public < T > T unwrap( final Class< T > iface ) throws SQLException { return d.unwrap( iface ); }
        @Override public boolean isWrapperFor( final Class< ? > iface ) throws SQLException { return d.isWrapperFor( iface ); }
    }

    private static long guardSets( final List< String > sql ) {
        return sql.stream().filter( q -> q.startsWith( "SET default_transaction_read_only" ) ).count();
    }

    @Test
    void connectionBorrowedTwiceWithGuardUnchangedSendsNoSet() throws SQLException {
        final Connection[] holder = new Connection[ 1 ];
        final List< String > sql = new java.util.ArrayList<>();
        final GuardedDataSource g = new GuardedDataSource( countingPool( raw, holder, sql ), guard );
        open.set( true );
        g.getConnection().close();
        g.getConnection().close();
        assertEquals( 0L, guardSets( sql ), sql.toString() );
        holder[ 0 ].close();
    }

    @Test
    void guardClosedBetweenBorrowsMakesNextBorrowReadOnlyAndWriteFails() throws SQLException {
        final Connection[] holder = new Connection[ 1 ];
        final List< String > sql = new java.util.ArrayList<>();
        final GuardedDataSource g = new GuardedDataSource( countingPool( raw, holder, sql ), guard );
        open.set( true );
        g.getConnection().close();
        open.set( false );
        final long before = guardSets( sql );
        try ( Connection c = g.getConnection() ) {
            assertEquals( "on", readOnlySetting( c ) );
            final SQLException e = assertThrows( SQLException.class, () -> new Jdbc( g ).update( c, INSERT, ps -> ps.setString( 1, HASH ) ) );
            assertEquals( "25006", e.getSQLState() );
        }
        assertEquals( before + 1, guardSets( sql ) );
        holder[ 0 ].close();
    }

    @Test
    void connectionWhoseSessionStateWasChangedUnderTheGuardIsStillCorrect() throws SQLException {
        final Connection[] holder = new Connection[ 1 ];
        final GuardedDataSource g = new GuardedDataSource( keepingPool( raw, holder ), guard );
        open.set( true );
        g.getConnection().close();
        // something outside the guard flips the session read-only; the guard is open, so the next lend must be writable
        try ( Statement st = holder[ 0 ].createStatement() ) {
            st.execute( "SET default_transaction_read_only = on" );
        }
        assertEquals( 1, new Jdbc( g ).update( INSERT, ps -> ps.setString( 1, HASH ) ) );
        // a full session reset, then a closed guard: must be read-only again
        try ( Statement st = holder[ 0 ].createStatement() ) {
            st.execute( "DISCARD ALL" );
        }
        open.set( false );
        try ( Connection c = g.getConnection() ) {
            assertEquals( "on", readOnlySetting( c ) );
        }
        holder[ 0 ].close();
    }

    /** Wraps every lent connection so that {@code unwrap} fails with the given throwable. */
    private static DataSource unwrapFailingPool( final DataSource inner, final Throwable failure ) {
        return new DelegatingPool( inner ) {
            @Override public Connection getConnection() throws SQLException {
                final Connection c = inner.getConnection();
                return ( Connection ) Proxy.newProxyInstance( Connection.class.getClassLoader(),
                    new Class< ? >[] { Connection.class }, ( p, m, a ) -> {
                        if ( m.getName().equals( "unwrap" ) ) { throw failure; }
                        try { return m.invoke( c, a ); } catch ( final InvocationTargetException e ) { throw e.getCause(); }
                    } );
            }
        };
    }

    @Test
    void unknownReportedStateFallsBackToSetWhenUnwrapFailsWithSqlOrLinkageError() throws SQLException {
        for ( final Throwable failure : new Throwable[] { new SQLException( "no unwrap" ),
                                                          new NoClassDefFoundError( "org/postgresql/PGConnection" ) } ) {
            final Connection[] holder = new Connection[ 1 ];
            final List< String > sql = new java.util.ArrayList<>();
            final GuardedDataSource g = new GuardedDataSource(
                unwrapFailingPool( countingPool( raw, holder, sql ), failure ), guard );
            open.set( false );
            try ( Connection c = g.getConnection() ) {
                assertEquals( "on", readOnlySetting( c ) );
            }
            open.set( true );
            try ( Connection c = g.getConnection() ) {
                assertEquals( "off", readOnlySetting( c ) );
            }
            assertEquals( 2L, guardSets( sql ), failure + " " + sql );
            holder[ 0 ].close();
        }
    }
}
