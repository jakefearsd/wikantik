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

import java.time.Duration;
import static org.awaitility.Awaitility.await;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Audit row S15: the last-used touch is dropped at submit while the container is not active. */
@RequiresPostgres
class ApiKeyServiceActiveOnlyTest {

    private ApiKeyService service;

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "api_keys" );
        service = new ApiKeyService( PostgresTestDb.createDataSource() );
    }

    private java.time.Instant lastUsed( final int id ) {
        return service.list().stream().filter( r -> r.id() == id ).findFirst().orElseThrow().lastUsedAt();
    }

    @Test
    void doesNothingWhileNotActive() throws Exception {
        final AtomicBoolean active = new AtomicBoolean( false );
        service.setTouchGate( active::get );
        final ApiKeyService.Generated g = service.generate( "alice", "laptop", ApiKeyService.Scope.TOOLS, "admin" );
        service.verify( g.plaintext() );
        Thread.sleep( 300 ); // sleep kept: negative check, a standby never writes last_used_at
        assertNull( lastUsed( g.record().id() ), "a standby verifies the key but never writes last_used_at" );
    }

    @Test
    void runsWhenActive() throws Exception {
        final ApiKeyService.Generated g = service.generate( "bob", "laptop", ApiKeyService.Scope.TOOLS, "admin" );
        service.setTouchGate( () -> true );
        service.verify( g.plaintext() );
        await().atMost( Duration.ofSeconds( 5 ) ).pollInterval( Duration.ofMillis( 10 ) )
                .until( () -> lastUsed( g.record().id() ) != null );
        assertNotNull( lastUsed( g.record().id() ) );
    }
}
