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
package com.wikantik.war;

import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@RequiresPostgres
class WikiDatabaseTest {

    private static final String USER = "odd_password_user";
    private static final String PASSWORD = "a&b<c\"d'e$f g\\h${POSTGRES_HOST}";

    @TempDir
    Path base;

    private static void execute( final String sql ) throws Exception {
        try ( Connection c = PostgresTestDb.createDataSource().getConnection(); Statement s = c.createStatement() ) {
            s.execute( sql );
        }
    }

    private String ask( final String... settings ) {
        final URI db = URI.create( PostgresTestDb.getJdbcUrl().substring( "jdbc:".length() ) );
        final String[] all = new String[ settings.length + 3 ];
        all[ 0 ] = "POSTGRES_HOST=" + db.getHost();
        all[ 1 ] = "POSTGRES_PORT=" + db.getPort();
        all[ 2 ] = "POSTGRES_DB=" + db.getPath().substring( 1 );
        System.arraycopy( settings, 0, all, 3, settings.length );
        try ( BareContainer container = BareContainer.start( base, all ) ) {
            return container.get( "/database" );
        }
    }

    @Test
    void theWikisPoolIsInJndiAndTakesAnyPassword() throws Exception {
        execute( "DROP ROLE IF EXISTS " + USER );
        execute( "CREATE ROLE " + USER + " LOGIN PASSWORD '" + PASSWORD.replace( "'", "''" ) + "'" );
        try {
            assertEquals( USER + " max 90 idle 30 wait 5000 test SELECT 1 every 30000",
                    ask( "POSTGRES_USER=" + USER, "POSTGRES_PASSWORD=" + PASSWORD ) );
        } finally {
            execute( "DROP ROLE " + USER );
        }
    }

    @Test
    void aSmallerPoolCanBeAskedFor() {
        assertEquals( PostgresTestDb.getUsername() + " max 10 idle 5 wait 5000 test SELECT 1 every 30000",
                ask( "POSTGRES_USER=" + PostgresTestDb.getUsername(), "POSTGRES_PASSWORD=" + PostgresTestDb.getPassword(),
                        "POSTGRES_POOL_MAX_TOTAL=10", "POSTGRES_POOL_MAX_IDLE=5" ) );
    }

    /** The test database has no TLS, so a connection that insists on it must fail: the options reached the driver. */
    @Test
    void tlsAndOtherDriverOptionsCanBeAdded() {
        final String user = "POSTGRES_USER=" + PostgresTestDb.getUsername();
        final String password = "POSTGRES_PASSWORD=" + PostgresTestDb.getPassword();
        final String refused = ask( user, password, "POSTGRES_URL_OPTIONS=sslmode=require&ApplicationName=wiki" );
        assertTrue( refused.contains( "does not support SSL" ), refused );
        final String plain = ask( user, password, "POSTGRES_URL_OPTIONS=" );
        assertTrue( plain.startsWith( PostgresTestDb.getUsername() + " max 90" ), plain );
    }
}
