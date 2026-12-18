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
package com.wikantik.jdbc.testing;

import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

/**
 * A throwaway database inside the shared {@link PostgresTestDb} container, for the rare test that must
 * leave the shared schema untouched: one that alters a constraint, or inserts a row the shared schema
 * refuses. The database is created empty, the real migrations are applied (all of them, or only those
 * below a version), and {@link #close()} drops it. The shared database is never altered.
 */
public final class IsolatedPostgresDb implements AutoCloseable {

    private static final String APP_USER = "test";

    private final String name;
    private final DataSource dataSource;

    private IsolatedPostgresDb( final String name, final DataSource dataSource ) {
        this.name = name;
        this.dataSource = dataSource;
    }

    /** A new database with every migration applied. */
    public static IsolatedPostgresDb create() throws SQLException {
        return create( Integer.MAX_VALUE );
    }

    /** A new database with the migrations whose version is below {@code beforeVersion} applied. */
    public static IsolatedPostgresDb create( final int beforeVersion ) throws SQLException {
        final String dbName = "isolated_" + UUID.randomUUID().toString().replace( "-", "" );
        try ( Connection c = open( null ).getConnection(); Statement st = c.createStatement() ) {
            st.execute( "CREATE DATABASE " + dbName );
        }
        final DataSource ds = open( dbName );
        final IsolatedPostgresDb db = new IsolatedPostgresDb( dbName, ds );
        try {
            final Path dir = MigrationApplier.findRepoRoot().resolve( "bin/db/migrations" );
            final List< Path > migrations = MigrationApplier.listMigrations( dir ).stream()
                .filter( p -> MigrationApplier.versionNumber( p ) < beforeVersion ).toList();
            try ( Connection conn = ds.getConnection() ) {
                for ( final Path file : migrations ) {
                    MigrationApplier.applyFile( conn, file, APP_USER );
                }
            }
        } catch ( final SQLException | RuntimeException e ) {
            try {
                db.close();
            } catch ( final SQLException closeFailure ) {
                e.addSuppressed( closeFailure );
            }
            throw e;
        }
        return db;
    }

    public DataSource dataSource() {
        return dataSource;
    }

    @Override
    public void close() throws SQLException {
        try ( Connection c = open( null ).getConnection(); Statement st = c.createStatement() ) {
            st.execute( "DROP DATABASE IF EXISTS " + name + " WITH (FORCE)" );
        }
    }

    /** A plain (unpooled) data source on the shared container; {@code database} null means the shared database. */
    private static DataSource open( final String database ) {
        final PGSimpleDataSource ds = new PGSimpleDataSource();
        final String url = PostgresTestDb.getJdbcUrl();
        ds.setUrl( database == null ? url : url.replaceFirst( "/[^/?]+(\\?|$)", "/" + database + "$1" ) );
        ds.setUser( PostgresTestDb.getUsername() );
        ds.setPassword( PostgresTestDb.getPassword() );
        return ds;
    }
}
