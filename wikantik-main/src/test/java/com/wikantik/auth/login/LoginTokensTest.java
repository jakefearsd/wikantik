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
package com.wikantik.auth.login;

import com.wikantik.TestEngine;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class LoginTokensTest {

    @Test
    void noDataSourceMeansNoStore() {
        final TestEngine engine = TestEngine.build();
        try {
            assertTrue( LoginTokens.wire( engine, new Properties(), null ).isEmpty() );
            assertNull( LoginTokens.store( engine ) );
        } finally {
            engine.stop();
        }
    }

    /** A unit-test engine has no JNDI datasource, as a wiki with no database configured has none. */
    @Test
    void aBootWithNoDatabaseSaysOnceThatRememberMeIsOff() {
        try( LogCapture log = new LogCapture( LoginTokens.class, Level.INFO ) ) {
            final TestEngine engine = TestEngine.build();
            try {
                assertNull( LoginTokens.store( engine ) );
                assertEquals( 1, log.at( Level.INFO ).stream()
                        .filter( e -> e.getMessage().getFormattedMessage().contains( "remember-me is off" ) ).count(),
                        "said once at startup: " + log.events() );
            } finally {
                engine.stop();
            }
        }
    }

    @Test
    @RequiresPostgres
    void wiredStoreIsReachableFromTheEngine() {
        final TestEngine engine = TestEngine.build();
        try {
            final Optional< LoginTokenStore > wired = LoginTokens.wire( engine, new Properties(), PostgresTestDb.createDataSource() );
            assertTrue( wired.isPresent() );
            assertSame( wired.get(), LoginTokens.store( engine ) );
        } finally {
            engine.stop();
        }
    }

    /**
     * Audit row B1: on a standby the store is registered (sign-ins read it) but the import of the old cookie files,
     * which writes {@code login_token}, waits for promotion as the task {@code remember-me-import}.
     */
    @Test
    @RequiresPostgres
    void aStandbyDefersTheCookieFileImportToPromotion() throws Exception {
        final javax.sql.DataSource ds = PostgresTestDb.createDataSource();
        final TestEngine engine = TestEngine.build();
        final java.nio.file.Path dir = java.nio.file.Path.of( engine.getWorkDir(), CookieAuthenticationLoginModule.COOKIE_DIR );
        final java.nio.file.Path cookie = dir.resolve( "0f1e2d3c4b5a69788796a5b4c3d2e1f0" );
        try( com.wikantik.ha.StandbyHa.Installed standby = com.wikantik.ha.StandbyHa.install() ) {
            java.nio.file.Files.createDirectories( dir );
            java.nio.file.Files.writeString( cookie, "standby-import-owner" );

            final Optional< LoginTokenStore > wired = LoginTokens.wire( engine, new Properties(), ds );

            assertTrue( wired.isPresent(), "the store is registered on a standby too" );
            assertTrue( java.nio.file.Files.exists( cookie ), "a standby must not import at boot" );
            assertEquals( java.util.List.of( "remember-me-import" ), standby.promotionTasks().names() );

            standby.promotionTasks().runAll();
            assertFalse( java.nio.file.Files.exists( cookie ), "the promotion task imports the file" );
        } finally {
            com.wikantik.jdbc.Jdbc.unguarded( ds ).update( "DELETE FROM login_token WHERE login_name = ?",
                    ps -> ps.setString( 1, "standby-import-owner" ) );
            java.nio.file.Files.deleteIfExists( cookie );
            engine.stop();
        }
    }
}
