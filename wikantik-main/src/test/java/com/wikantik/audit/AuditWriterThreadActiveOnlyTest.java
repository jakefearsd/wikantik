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
package com.wikantik.audit;

import static org.awaitility.Awaitility.await;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Audit rows S11 (polling gate: isActive) and S12 (shutdown drain gate: mayWrite). */
class AuditWriterThreadActiveOnlyTest {

    private static AuditEntry entry( final String type ) {
        return AuditEntry.builder().eventTime( Instant.now() ).category( AuditCategory.ADMIN )
                .eventType( type ).actorType( "TEST" ).outcome( AuditOutcome.SUCCESS ).build();
    }

    @Test
    void entriesWaitWhileStandbyAndAreWrittenAfter() throws Exception {
        final InMemoryAuditRepository repo = new InMemoryAuditRepository();
        final DefaultAuditService service = new DefaultAuditService( repo, 100 );
        final AtomicBoolean active = new AtomicBoolean( false );
        for ( int i = 0; i < 10; i++ ) service.record( entry( "e" + i ) );
        final AuditWriterThread writer = new AuditWriterThread( service, repo, active::get, () -> true );
        writer.start();
        try {
            Thread.sleep( 200 ); // sleep kept: negative check, a standby writes nothing
            assertEquals( 0, repo.query( null ).size(), "a standby writes nothing" );
            active.set( true );
            await().atMost( Duration.ofSeconds( 5 ) ).pollInterval( Duration.ofMillis( 10 ) )
                .until( () -> repo.query( null ).size() >= 10 );
            final List< PersistedAuditEntry > rows = repo.query( null );
            assertEquals( 10, rows.size() );
            for ( int i = 0; i < 10; i++ ) assertEquals( "e" + i, rows.get( i ).entry().eventType() );
        } finally {
            writer.shutdownAndDrain( Duration.ofSeconds( 5 ) );
        }
    }

    @Test
    void plannedDrainStillFlushesWhileNotActiveButGuardOpen() {
        final InMemoryAuditRepository repo = new InMemoryAuditRepository();
        final DefaultAuditService service = new DefaultAuditService( repo, 100 );
        for ( int i = 0; i < 5; i++ ) service.record( entry( "d" + i ) );
        final AuditWriterThread writer = new AuditWriterThread( service, repo, () -> false, () -> true );
        writer.start();
        assertTrue( writer.shutdownAndDrain( Duration.ofSeconds( 5 ) ) );
        assertEquals( 5, repo.query( null ).size(), "isActive is false from the start of a drain; mayWrite still lets it flush" );
    }

    @Test
    void shutdownWritesNothingWhileTheGuardIsClosed() {
        final InMemoryAuditRepository repo = new InMemoryAuditRepository();
        final DefaultAuditService service = new DefaultAuditService( repo, 100 );
        for ( int i = 0; i < 5; i++ ) service.record( entry( "s" + i ) );
        final AuditWriterThread writer = new AuditWriterThread( service, repo, () -> false, () -> false );
        writer.start();
        writer.shutdownAndDrain( Duration.ofSeconds( 5 ) );
        assertEquals( 0, repo.query( null ).size() );
    }
}
