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
package com.wikantik.auth.apikeys;

import com.wikantik.jdbc.testing.IsolatedPostgresDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V109 admits the {@code attest} scope in {@code api_keys} and is a no-op when re-applied. */
@RequiresPostgres
class AttestScopeMigrationTest {

    private static final String INSERT = "INSERT INTO api_keys (key_hash, principal_login, scope) "
            + "VALUES ('%s', 'product', '%s')";

    @Test
    void addsAttestKeepsTheOtherScopesAndReapplyIsNoOp() throws Exception {
        try ( IsolatedPostgresDb db = IsolatedPostgresDb.create( 109 );
              Connection c = db.dataSource().getConnection();
              Statement s = c.createStatement() ) {
            assertThrows( SQLException.class, () -> s.execute( INSERT.formatted( "h0", "attest" ) ),
                    "before V109 the constraint refuses 'attest'" );

            final String sql = migration();
            s.execute( sql );
            final String once = constraint( s );
            s.execute( sql );
            assertEquals( once, constraint( s ), "re-apply must leave the constraint as it was" );

            int n = 0;
            for ( final String scope : new String[] { "mcp", "mcp_admin", "mcp_agent", "mcp_read", "tools", "all", "attest" } ) {
                s.execute( INSERT.formatted( "h" + ( ++n ), scope ) );
            }
            assertThrows( SQLException.class, () -> s.execute( INSERT.formatted( "h-bogus", "bogus" ) ) );
        }
    }

    private static String constraint( final Statement s ) throws SQLException {
        try ( ResultSet rs = s.executeQuery(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'api_keys_scope_chk'" ) ) {
            assertTrue( rs.next() );
            return rs.getString( 1 );
        }
    }

    private static String migration() throws IOException {
        Path dir = Paths.get( System.getProperty( "user.dir" ) ).toAbsolutePath();
        while ( dir != null && !Files.isDirectory( dir.resolve( "bin/db/migrations" ) ) ) {
            dir = dir.getParent();
        }
        if ( dir == null ) {
            throw new IllegalStateException( "Could not locate repo root (bin/db/migrations)" );
        }
        return Files.readString( dir.resolve( "bin/db/migrations/V109__api_keys_scope_attest.sql" ) );
    }
}
