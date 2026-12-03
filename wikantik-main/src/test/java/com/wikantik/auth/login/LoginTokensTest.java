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
}
