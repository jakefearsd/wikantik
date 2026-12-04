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
package com.wikantik.connectors.runtime;

import com.wikantik.api.connectors.DerivedPageSink;
import com.wikantik.api.connectors.SourceConnector;
import com.wikantik.api.connectors.SyncBatch;
import com.wikantik.api.connectors.SyncCursor;
import com.wikantik.api.connectors.SyncStateStore;
import com.wikantik.connectors.SyncOrchestrator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The due tick is a no-op while the container is not active (blue/green stage C, audit row S2). */
class ConnectorRuntimeActiveOnlyTest {

    private final AtomicInteger polls = new AtomicInteger();

    private ConnectorRuntime runtime() {
        final SourceConnector c = new SourceConnector() {
            public String connectorId() { return "c1"; }
            public SyncBatch poll( final SyncCursor cursor ) {
                polls.incrementAndGet();
                return new SyncBatch( List.of(), List.of(), new SyncCursor( "done" ), true );
            }
        };
        final SyncStateStore store = mock( SyncStateStore.class );
        when( store.loadCursor( anyString() ) ).thenReturn( Optional.empty() );
        when( store.syncedHash( anyString(), anyString() ) ).thenReturn( Optional.empty() );
        when( store.knownUris( anyString() ) ).thenReturn( List.of() );
        final ConnectorStatusReader reader = mock( ConnectorStatusReader.class );
        when( reader.read( eq( "c1" ), anyString() ) ).thenReturn( new ConnectorStatus( "c1", "filesystem", null, null, 0 ) );
        return new ConnectorRuntime( new ConnectorRegistry( Map.of( "c1", c ), Map.of( "c1", "filesystem" ) ),
            new SyncOrchestrator( store, mock( DerivedPageSink.class ) ), reader, new RunRecorder() {
                @Override public long start( final String id, final String trigger ) { return -1L; }
                @Override public void finish( final long runId, final com.wikantik.connectors.SyncReport r ) { }
                @Override public void fail( final long runId, final String error ) { }
            }, true );
    }

    @Test
    void doesNothingWhileNotActive() {
        final AtomicBoolean active = new AtomicBoolean( false );
        final ConnectorRuntime rt = runtime();
        rt.dueTick( id -> 1L, active::get );
        assertEquals( 0, polls.get(), "a standby tick must not poll any source" );
    }

    @Test
    void runsWhenActive() {
        final AtomicBoolean active = new AtomicBoolean( false );
        final ConnectorRuntime rt = runtime();
        rt.dueTick( id -> 1L, active::get );
        active.set( true );
        rt.dueTick( id -> 1L, active::get );
        assertEquals( 1, polls.get() );
    }
}
