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
package com.wikantik.connectors.state;

import com.wikantik.api.connectors.SyncCursor;
import com.wikantik.api.connectors.SyncStateStore;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;

@RequiresPostgres
class JdbcSyncStateStoreTest {

    private DataSource ds;

    @BeforeEach void schema() {
        this.ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "connector_synced_item", "connector_sync_state" );
    }

    @Test void cursorRoundTrips() {
        JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        assertTrue( store.loadCursor( "c1" ).isEmpty() );
        store.saveCursor( "c1", new SyncCursor( "cur-1" ) );
        assertEquals( "cur-1", store.loadCursor( "c1" ).orElseThrow().value() );
        store.saveCursor( "c1", new SyncCursor( "cur-2" ) );        // upsert
        assertEquals( "cur-2", store.loadCursor( "c1" ).orElseThrow().value() );
    }

    @Test void failedPollStoresStatusFailedKeepsCursorAndStampsRunTime() throws Exception {
        JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.saveCursor( "c1", new SyncCursor( "cur-1" ), SyncStateStore.RunStatus.OK );
        assertEquals( "ok", statusOf( "c1" ) );
        store.saveCursor( "c1", new SyncCursor( "cur-1" ), SyncStateStore.RunStatus.FAILED );
        assertEquals( "failed", statusOf( "c1" ) );
        assertEquals( "cur-1", store.loadCursor( "c1" ).orElseThrow().value() );
        store.saveCursor( "c2", null, SyncStateStore.RunStatus.FAILED );   // first ever poll failed: INSERT path
        assertEquals( "failed", statusOf( "c2" ) );
        store.saveCursor( "c1", new SyncCursor( "cur-1" ), SyncStateStore.RunStatus.INCOMPLETE );
        assertEquals( "incomplete", statusOf( "c1" ) );
        store.saveCursor( "c1", new SyncCursor( "cur-2" ) );        // a good run restores ok
        assertEquals( "ok", statusOf( "c1" ) );
    }

    @Test void failedPollIsReadBackAsFailedWithARunTimeSoTheSchedulerBacksOff() {
        new JdbcSyncStateStore( ds ).saveCursor( "c1", null, SyncStateStore.RunStatus.FAILED );
        var status = new com.wikantik.connectors.runtime.ConnectorStatusReader( ds ).read( "c1", "filesystem" );
        assertEquals( "failed", status.lastStatus() );
        assertNotNull( status.lastRun(), "a stamped run time means the connector is not due again until its interval passes" );
    }

    private String statusOf( String id ) throws Exception {
        try ( Connection c = ds.getConnection();
              var ps = c.prepareStatement( "SELECT status FROM connector_sync_state WHERE connector_id=? AND last_run IS NOT NULL" ) ) {
            ps.setString( 1, id );
            try ( var rs = ps.executeQuery() ) { rs.next(); return rs.getString( 1 ); }
        }
    }

    @Test void recordSyncedThenHashKnownUrisPageNameAndRemove() {
        JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.recordSynced( "c1", "file:a.md", "hashA", "PageA", List.of( "group:docs", "user:jo" ) );
        assertEquals( Optional.of( "hashA" ), store.syncedHash( "c1", "file:a.md" ) );
        assertEquals( Optional.of( "PageA" ), store.pageNameFor( "c1", "file:a.md" ) );
        assertEquals( List.of( "file:a.md" ), store.knownUris( "c1" ) );
        store.recordSynced( "c1", "file:a.md", "hashA2", "PageA", List.of() );   // upsert hash
        assertEquals( Optional.of( "hashA2" ), store.syncedHash( "c1", "file:a.md" ) );
        store.removeSynced( "c1", "file:a.md" );
        assertTrue( store.syncedHash( "c1", "file:a.md" ).isEmpty() );
        assertTrue( store.knownUris( "c1" ).isEmpty() );
    }

    @Test void aclRefsRoundTripAsJsonArrayString() throws Exception {
        JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.recordSynced( "c1", "file:a.md", "h", "PageA", List.of( "group:docs", "user:jo" ) );
        try ( Connection c = ds.getConnection();
              var rs = c.createStatement().executeQuery(
                  "SELECT acl_refs FROM connector_synced_item WHERE source_uri='file:a.md'" ) ) {
            rs.next();
            assertEquals( "[\"group:docs\",\"user:jo\"]", rs.getString( 1 ) );   // DoD #4: carried
        }
    }

    @Test void purgeRemovesStateAndItems() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.saveCursor( "c1", new SyncCursor( "cur" ) );
        store.recordSynced( "c1", "u:1", "h", "PageA", List.of() );
        store.recordSynced( "c2", "u:2", "h", "PageB", List.of() );
        store.purge( "c1" );
        assertTrue( store.loadCursor( "c1" ).isEmpty() );
        assertTrue( store.knownUris( "c1" ).isEmpty() );
        assertEquals( List.of( "u:2" ), store.knownUris( "c2" ) );   // untouched
    }

    @Test void itemsListsPageNames() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.recordSynced( "c1", "u:1", "h", "PageA", List.of() );
        final List< SyncStateStore.SyncedItem > items = store.items( "c1" );
        assertEquals( 1, items.size() );
        assertEquals( "PageA", items.get( 0 ).pageName() );
        assertEquals( "u:1", items.get( 0 ).sourceUri() );
        assertNotNull( items.get( 0 ).lastSynced() );
    }

    @Test void savingANullCursorClearsAnExistingOneAndRecordsARowWhenNoneExisted() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.saveCursor( "c1", new SyncCursor( "cur" ) );
        store.saveCursor( "c1", null );
        assertTrue( store.loadCursor( "c1" ).isEmpty(), "a null cursor means 'start over', not 'keep the old one'" );
        store.saveCursor( "fresh", null );                                // INSERT path with a null value
        assertTrue( store.loadCursor( "fresh" ).isEmpty() );
        store.saveCursor( "fresh", new SyncCursor( "x" ) );
        assertEquals( "x", store.loadCursor( "fresh" ).orElseThrow().value() );
    }

    @Test void cursorsAreKeptPerConnector() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.saveCursor( "a", new SyncCursor( "A" ) );
        store.saveCursor( "b", new SyncCursor( "B" ) );
        assertEquals( "A", store.loadCursor( "a" ).orElseThrow().value() );
        assertEquals( "B", store.loadCursor( "b" ).orElseThrow().value() );
    }

    @Test void syncedStateIsKeyedByConnectorAndUri() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.recordSynced( "a", "u:1", "ha", "PageA", List.of() );
        store.recordSynced( "b", "u:1", "hb", "PageB", List.of() );
        assertEquals( Optional.of( "ha" ), store.syncedHash( "a", "u:1" ) );
        assertEquals( Optional.of( "PageB" ), store.pageNameFor( "b", "u:1" ) );
        assertTrue( store.syncedHash( "a", "u:other" ).isEmpty() );
        store.removeSynced( "a", "u:1" );
        assertEquals( Optional.of( "hb" ), store.syncedHash( "b", "u:1" ), "removal is scoped to one connector" );
    }

    @Test void updatingAnItemKeepsOneRowAndMovesThePageName() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.recordSynced( "c1", "u:1", "h1", "Old", List.of() );
        store.recordSynced( "c1", "u:1", "h2", "New", List.of() );
        assertEquals( List.of( "u:1" ), store.knownUris( "c1" ) );
        assertEquals( Optional.of( "New" ), store.pageNameFor( "c1", "u:1" ) );
    }

    @Test void itemsAreListedForOneConnectorOrderedByPageName() {
        final JdbcSyncStateStore store = new JdbcSyncStateStore( ds );
        store.recordSynced( "c1", "u:z", "h", "Zeta", List.of() );
        store.recordSynced( "c1", "u:a", "h", "Alpha", List.of() );
        store.recordSynced( "c2", "u:other", "h", "Other", List.of() );
        assertEquals( List.of( "Alpha", "Zeta" ),
                store.items( "c1" ).stream().map( SyncStateStore.SyncedItem::pageName ).toList() );
        assertTrue( store.items( "nobody" ).isEmpty() );
        assertTrue( store.knownUris( "nobody" ).isEmpty() );
    }

    @Test void toJsonArrayHandlesEmptyNullQuotesAndBackslashes() {
        assertEquals( "[]", JdbcSyncStateStore.toJsonArray( null ) );
        assertEquals( "[]", JdbcSyncStateStore.toJsonArray( List.of() ) );
        assertEquals( "[\"a\"]", JdbcSyncStateStore.toJsonArray( List.of( "a" ) ) );
        assertEquals( "[\"a\",\"b\"]", JdbcSyncStateStore.toJsonArray( List.of( "a", "b" ) ) );
        assertEquals( "[\"say \\\"hi\\\"\",\"c:\\\\dir\"]",
                JdbcSyncStateStore.toJsonArray( List.of( "say \"hi\"", "c:\\dir" ) ) );
    }
}
