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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.postgresql.PGConnection;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;

/**
 * A {@link DataSource} that makes the server refuse writes while the {@link WriteGuard} is closed:
 * every lent connection gets {@code SET default_transaction_read_only} matching the guard at that
 * moment. The value is set whenever the server's reported state differs, so a failed reset on return
 * or a session reset can never leak a stale value, and a connection already at the wanted state costs
 * no round trip.
 * The lent connection and its statements are proxies that only count a server refusal (SQLState
 * 25006) before rethrowing it.
 */
public final class GuardedDataSource implements DataSource {

    private static final Logger LOG = LogManager.getLogger( GuardedDataSource.class );

    private static final java.util.concurrent.atomic.AtomicBoolean FALLBACK_LOGGED =
        new java.util.concurrent.atomic.AtomicBoolean();

    private final DataSource raw;
    private final WriteGuard guard;

    public GuardedDataSource( final DataSource raw, final WriteGuard guard ) {
        this.raw = raw;
        this.guard = guard;
    }

    public DataSource raw() {
        return raw;
    }

    public WriteGuard guard() {
        return guard;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return guarded( raw.getConnection() );
    }

    @Override
    public Connection getConnection( final String username, final String password ) throws SQLException {
        return guarded( raw.getConnection( username, password ) );
    }

    private Connection guarded( final Connection conn ) throws SQLException {
        final boolean readOnly = !guard.isOpen();
        try {
            if ( !serverAlreadyAt( conn, readOnly ) ) {
                try ( Statement st = conn.createStatement() ) {
                    st.execute( "SET default_transaction_read_only = " + ( readOnly ? "on" : "off" ) );
                }
                if ( !conn.getAutoCommit() ) {
                    conn.commit();
                }
            }
        } catch ( final SQLException | RuntimeException e ) {
            closeAfterFailedLend( conn, e );
            throw e;
        }
        return ( Connection ) Proxy.newProxyInstance( Connection.class.getClassLoader(),
            new Class< ? >[] { Connection.class }, new ConnectionHandler( conn, readOnly ) );
    }

    /**
     * True only when the server has itself told this physical connection that
     * {@code default_transaction_read_only} already has the wanted value. PostgreSQL reports that
     * setting (a {@code ParameterStatus} message, PostgreSQL 14+) on every change, including
     * {@code RESET} and {@code DISCARD ALL}, and PgJDBC keeps the last value, so reading it costs no
     * round trip and cannot be stale. Anything unknown (older server, a connection that cannot be
     * unwrapped to PgJDBC) answers false and the caller sets the value, the safe direction. The
     * client-side status is trusted because no transaction-mode pooler (PgBouncer) sits in front of
     * the database; behind one the status could lag the real session.
     */
    private static boolean serverAlreadyAt( final Connection conn, final boolean readOnly ) {
        try {
            final PGConnection pg = conn.unwrap( PGConnection.class );
            return ( readOnly ? "on" : "off" ).equals( pg.getParameterStatus( "default_transaction_read_only" ) );
        } catch ( final SQLException | RuntimeException | LinkageError e ) {
            if ( FALLBACK_LOGGED.compareAndSet( false, true ) ) {
                LOG.warn( "GuardedDataSource: cannot read the server-reported read-only state; every lend will SET it (logged once): {}",
                    e.toString(), e );
            }
            return false;
        }
    }

    private static void closeAfterFailedLend( final Connection conn, final Exception cause ) {
        try {
            conn.close();
        } catch ( final SQLException e ) {
            cause.addSuppressed( e );
            LOG.warn( "GuardedDataSource: closing a connection whose guard SET failed also failed: {}", e.getMessage(), e );
        }
    }

    private static boolean isRefusal( final Throwable t ) {
        return t instanceof SQLException s && WriteRefusedException.SQL_STATE.equals( s.getSQLState() );
    }

    private static Object call( final Object target, final Method method, final Object[] args ) throws Throwable {
        try {
            return method.invoke( target, args );
        } catch ( final InvocationTargetException e ) {
            final Throwable cause = e.getCause();
            if ( isRefusal( cause ) ) {
                WriteGuards.countRefusal();
            }
            throw cause;
        }
    }

    private static final class ConnectionHandler implements InvocationHandler {
        private final Connection conn;
        private final boolean setReadOnly;
        private boolean closed;

        ConnectionHandler( final Connection conn, final boolean setReadOnly ) {
            this.conn = conn;
            this.setReadOnly = setReadOnly;
        }

        @Override
        public Object invoke( final Object proxy, final Method method, final Object[] args ) throws Throwable {
            switch ( method.getName() ) {
                case "close":
                    close();
                    return null;
                case "equals":
                    return proxy == args[ 0 ];
                case "hashCode":
                    return System.identityHashCode( proxy );
                case "toString":
                    return "GuardedConnection[" + conn + "]";
                default:
                    break;
            }
            final Object result = call( conn, method, args );
            final Class< ? > type = method.getReturnType();
            if ( result != null && ( type == Statement.class || type == PreparedStatement.class
                                     || type == CallableStatement.class ) ) {
                return Proxy.newProxyInstance( type.getClassLoader(), new Class< ? >[] { type },
                    new StatementHandler( ( Statement ) result ) );
            }
            return result;
        }

        private void close() throws SQLException {
            if ( closed ) {
                return;
            }
            closed = true;
            try {
                if ( setReadOnly && !conn.isClosed() ) {
                    try ( Statement st = conn.createStatement() ) {
                        st.execute( "RESET default_transaction_read_only" );
                    }
                }
            } catch ( final SQLException | RuntimeException e ) {
                LOG.warn( "GuardedDataSource: RESET default_transaction_read_only failed on close: {}", e.getMessage(), e );
            } finally {
                conn.close();
            }
        }
    }

    private static final class StatementHandler implements InvocationHandler {
        private final Statement st;

        StatementHandler( final Statement st ) {
            this.st = st;
        }

        @Override
        public Object invoke( final Object proxy, final Method method, final Object[] args ) throws Throwable {
            switch ( method.getName() ) {
                case "equals":
                    return proxy == args[ 0 ];
                case "hashCode":
                    return System.identityHashCode( proxy );
                case "toString":
                    return "GuardedStatement[" + st + "]";
                default:
                    return call( st, method, args );
            }
        }
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return raw.getLogWriter();
    }

    @Override
    public void setLogWriter( final PrintWriter out ) throws SQLException {
        raw.setLogWriter( out );
    }

    @Override
    public void setLoginTimeout( final int seconds ) throws SQLException {
        raw.setLoginTimeout( seconds );
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return raw.getLoginTimeout();
    }

    @Override
    public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return raw.getParentLogger();
    }

    @Override
    public < T > T unwrap( final Class< T > iface ) throws SQLException {
        return iface.isInstance( this ) ? iface.cast( this ) : raw.unwrap( iface );
    }

    @Override
    public boolean isWrapperFor( final Class< ? > iface ) throws SQLException {
        return iface.isInstance( this ) || raw.isWrapperFor( iface );
    }
}
