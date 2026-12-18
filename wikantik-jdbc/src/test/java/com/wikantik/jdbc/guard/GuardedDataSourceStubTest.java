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

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GuardedDataSource against scripted stub connections (no database): what it delegates, what it sets, what it does
 * when the server or the connection misbehaves, and how its proxies behave as ordinary objects.
 */
class GuardedDataSourceStubTest {

    private final AtomicBoolean open = new AtomicBoolean( true );
    private final WriteGuard guard = new WriteGuard() {
        @Override public boolean isOpen() { return open.get(); }
        @Override public String describe() { return "stub guard"; }
    };

    /** Everything the stub connection and its statements were asked to do, in order. */
    private final List< String > calls = new ArrayList<>();
    private boolean failExecute;
    private boolean failClose;
    private boolean autoCommit = true;
    private boolean connectionClosed;
    private String lastUser;

    private Statement stubStatement( final Class< ? > type ) {
        return ( Statement ) Proxy.newProxyInstance( type.getClassLoader(), new Class< ? >[] { type }, ( p, m, a ) -> {
            switch ( m.getName() ) {
                case "execute":
                    calls.add( "execute:" + a[ 0 ] );
                    if ( failExecute ) {
                        throw new SQLException( "set refused" );
                    }
                    return true;
                case "executeUpdate":
                    throw new SQLException( "read-only", "25006" );
                case "toString":
                    return "stub-" + type.getSimpleName();
                case "hashCode":
                    return 7;
                case "equals":
                    return p == a[ 0 ];
                default:
                    return null;
            }
        } );
    }

    private Connection stubConnection() {
        return ( Connection ) Proxy.newProxyInstance( Connection.class.getClassLoader(),
            new Class< ? >[] { Connection.class }, ( p, m, a ) -> {
                switch ( m.getName() ) {
                    case "unwrap":
                        throw new SQLException( "no unwrap" );
                    case "createStatement":
                        return stubStatement( Statement.class );
                    case "prepareStatement":
                        return stubStatement( PreparedStatement.class );
                    case "prepareCall":
                        return stubStatement( CallableStatement.class );
                    case "getAutoCommit":
                        return autoCommit;
                    case "commit":
                        calls.add( "commit" );
                        return null;
                    case "isClosed":
                        return connectionClosed;
                    case "close":
                        calls.add( "close" );
                        connectionClosed = true;
                        if ( failClose ) {
                            throw new SQLException( "close failed" );
                        }
                        return null;
                    case "toString":
                        return "stub-conn";
                    case "isValid":
                        return Boolean.TRUE;
                    default:
                        return null;
                }
            } );
    }

    private DataSource rawStub( final PrintWriter writer ) {
        return ( DataSource ) Proxy.newProxyInstance( DataSource.class.getClassLoader(),
            new Class< ? >[] { DataSource.class }, ( p, m, a ) -> {
                switch ( m.getName() ) {
                    case "getConnection":
                        lastUser = a == null ? null : ( String ) a[ 0 ];
                        return stubConnection();
                    case "getLogWriter":
                        return writer;
                    case "setLogWriter":
                        calls.add( "setLogWriter" );
                        return null;
                    case "setLoginTimeout":
                        calls.add( "setLoginTimeout:" + a[ 0 ] );
                        return null;
                    case "getLoginTimeout":
                        return 17;
                    case "getParentLogger":
                        return java.util.logging.Logger.getLogger( "stub-parent" );
                    case "unwrap":
                        return a[ 0 ] == String.class ? "unwrapped" : null;
                    case "isWrapperFor":
                        return a[ 0 ] == String.class;
                    default:
                        return null;
                }
            } );
    }

    @Test
    void credentialedLendPassesTheCredentialsThroughAndStillSetsTheGuard() throws SQLException {
        open.set( false );
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        try ( Connection c = g.getConnection( "alice", "pw" ) ) {
            assertEquals( "alice", lastUser );
            assertTrue( calls.contains( "execute:SET default_transaction_read_only = on" ), calls.toString() );
        }
        assertTrue( calls.contains( "execute:RESET default_transaction_read_only" ), calls.toString() );
    }

    @Test
    void accessorsAndDataSourceSettingsDelegateToTheRawDataSource() throws SQLException {
        final PrintWriter writer = new PrintWriter( new StringWriter() );
        final DataSource raw = rawStub( writer );
        final GuardedDataSource g = new GuardedDataSource( raw, guard );
        assertSame( raw, g.raw() );
        assertSame( guard, g.guard() );
        assertSame( writer, g.getLogWriter() );
        g.setLogWriter( writer );
        g.setLoginTimeout( 9 );
        assertEquals( 17, g.getLoginTimeout() );
        assertEquals( "stub-parent", g.getParentLogger().getName() );
        assertTrue( calls.contains( "setLogWriter" ) && calls.contains( "setLoginTimeout:9" ), calls.toString() );
    }

    @Test
    void unwrapAndWrapperForAnswerForItselfAndOtherwiseAskTheRawDataSource() throws SQLException {
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        assertSame( g, g.unwrap( GuardedDataSource.class ) );
        assertSame( g, g.unwrap( DataSource.class ) );
        assertEquals( "unwrapped", g.unwrap( String.class ) );
        assertTrue( g.isWrapperFor( DataSource.class ) );
        assertTrue( g.isWrapperFor( String.class ) );
        assertFalse( g.isWrapperFor( Integer.class ) );
    }

    @Test
    void aFailedGuardSetClosesTheConnectionAndRethrowsTheOriginalFailure() {
        failExecute = true;
        open.set( false );
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        final SQLException e = assertThrows( SQLException.class, g::getConnection );
        assertEquals( "set refused", e.getMessage() );
        assertTrue( connectionClosed, "a connection whose guard SET failed must not be lent or leaked" );
        assertEquals( 0, e.getSuppressed().length );
    }

    @Test
    void aFailedCloseAfterAFailedGuardSetIsRecordedAsSuppressedOnTheOriginalFailure() {
        failExecute = true;
        failClose = true;
        open.set( false );
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        final SQLException e = assertThrows( SQLException.class, g::getConnection );
        assertEquals( "set refused", e.getMessage() );
        assertEquals( 1, e.getSuppressed().length );
        assertEquals( "close failed", e.getSuppressed()[ 0 ].getMessage() );
    }

    @Test
    void aNonAutoCommitConnectionCommitsTheGuardSetBeforeItIsLent() throws SQLException {
        autoCommit = false;
        open.set( false );
        new GuardedDataSource( rawStub( null ), guard ).getConnection();
        assertEquals( List.of( "execute:SET default_transaction_read_only = on", "commit" ), calls );
    }

    @Test
    void closingTwiceClosesThePhysicalConnectionOnceAndResetsOnce() throws SQLException {
        open.set( false );
        final Connection c = new GuardedDataSource( rawStub( null ), guard ).getConnection();
        calls.clear();
        c.close();
        c.close();
        assertEquals( List.of( "execute:RESET default_transaction_read_only", "close" ), calls );
    }

    @Test
    void closingAnAlreadyClosedPhysicalConnectionSkipsTheResetButStillCloses() throws SQLException {
        open.set( false );
        final Connection c = new GuardedDataSource( rawStub( null ), guard ).getConnection();
        calls.clear();
        connectionClosed = true;
        c.close();
        assertEquals( List.of( "close" ), calls );
    }

    @Test
    void anOpenGuardLendIsNotResetOnClose() throws SQLException {
        final Connection c = new GuardedDataSource( rawStub( null ), guard ).getConnection();
        calls.clear();
        c.close();
        assertEquals( List.of( "close" ), calls );
    }

    @Test
    void aLentConnectionAndItsStatementsAreOrdinaryObjectsForEqualsHashCodeAndToString() throws SQLException {
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        final Connection c = g.getConnection();
        final Connection other = g.getConnection();
        assertEquals( c, c );
        assertNotEquals( c, other );
        assertEquals( System.identityHashCode( c ), c.hashCode() );
        assertEquals( "GuardedConnection[stub-conn]", c.toString() );

        final Statement st = c.createStatement();
        final Statement st2 = c.createStatement();
        assertEquals( st, st );
        assertNotEquals( st, st2 );
        assertEquals( System.identityHashCode( st ), st.hashCode() );
        assertEquals( "GuardedStatement[stub-Statement]", st.toString() );
    }

    @Test
    void preparedAndCallableStatementsAreWrappedSoTheirRefusalsAreCounted() throws SQLException {
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        final Connection c = g.getConnection();
        final long before = WriteGuards.refusals();
        for ( final Statement st : new Statement[] { c.createStatement(), c.prepareStatement( "x" ), c.prepareCall( "y" ) } ) {
            assertThrows( SQLException.class, () -> st.executeUpdate( "z" ) );
        }
        assertEquals( before + 3, WriteGuards.refusals() );
    }

    @Test
    void aFailureWithAnotherSqlStateIsRethrownButNotCounted() throws SQLException {
        final GuardedDataSource g = new GuardedDataSource( rawStub( null ), guard );
        final Connection c = g.getConnection();
        failExecute = true;
        final long before = WriteGuards.refusals();
        final SQLException e = assertThrows( SQLException.class, () -> c.createStatement().execute( "boom" ) );
        assertEquals( "set refused", e.getMessage() );
        assertEquals( before, WriteGuards.refusals() );
    }

    @Test
    void theSingleModeGuardIsOpenAndDescribesItself() throws WriteRefusedException {
        assertTrue( WriteGuard.OPEN.isOpen() );
        assertEquals( "open", WriteGuard.OPEN.describe() );
        assertEquals( "WriteGuard.OPEN", WriteGuard.OPEN.toString() );
        WriteGuard.OPEN.check( "anything" );
    }

    @Test
    void aClosedGuardCheckRefusesAndCountsWithTheStatementAndState() {
        final long before = WriteGuards.refusals();
        open.set( false );
        final WriteRefusedException e = assertThrows( WriteRefusedException.class, () -> guard.check( "INSERT x" ) );
        assertTrue( e.getMessage().contains( "INSERT x" ) && e.getMessage().contains( "stub guard" ), e.getMessage() );
        assertEquals( before + 1, WriteGuards.refusals() );
    }
}
