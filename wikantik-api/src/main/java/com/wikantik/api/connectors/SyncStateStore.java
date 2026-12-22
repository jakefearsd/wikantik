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
package com.wikantik.api.connectors;

import java.util.List;
import java.util.Optional;

/**
 * Persists per-connector cursors and per-item sync state. Implemented in wikantik-connectors.
 *
 * <p>No method throws: a storage failure is logged, and a read then answers as if nothing was recorded.</p>
 */
public interface SyncStateStore {
    /** @return the persisted cursor; empty when none was saved or the last one saved was {@code null} */
    Optional< SyncCursor > loadCursor( String connectorId );

    /** Saves the cursor and stamps the run time; {@code null} clears the cursor, so the next poll is a full sync. */
    void saveCursor( String connectorId, SyncCursor cursor );

    /** How the last poll of a connector went; {@link #wireValue()} is what is stored and shown as the status. */
    enum RunStatus {
        /** The listing was complete. */
        OK( "ok" ),
        /** Documents were read, but the listing was not complete (over its cap, an unreadable file): nothing is removed. */
        INCOMPLETE( "incomplete" ),
        /** The poll read nothing (source unreachable, credential missing). */
        FAILED( "failed" );

        private final String wireValue;

        RunStatus( final String wireValue ) { this.wireValue = wireValue; }

        public String wireValue() { return wireValue; }
    }

    /**
     * As {@link #saveCursor(String, SyncCursor)}, but records how the poll went, so the admin status does
     * not show a connector that could not read its source as healthy. The run time is still stamped, so
     * the scheduler waits the connector's interval before retrying instead of retrying every tick. A store
     * that keeps no status keeps the default, which ignores {@code status}.
     */
    default void saveCursor( final String connectorId, final SyncCursor cursor, final RunStatus status ) {
        saveCursor( connectorId, cursor );
    }

    /** @return the content hash recorded for the item, or empty if it was never synced */
    Optional< String > syncedHash( String connectorId, String sourceUri );

    /** Records that the item was written as {@code pageName}, adding it or replacing the earlier record. */
    void recordSynced( String connectorId, String sourceUri, String contentHash,
                       String pageName, List< String > aclRefs );

    /** @return the page the item was written as, or empty if it was never synced */
    Optional< String > pageNameFor( String connectorId, String sourceUri );

    /** @return the source URIs of every synced item of the connector; a new list the caller may modify */
    List< String > knownUris( String connectorId );

    /** Forgets one item; the derived page is not touched. */
    void removeSynced( String connectorId, String sourceUri );

    /** Forgets everything recorded for the connector: its items and its cursor. */
    void purge( String connectorId );

    /** @return the connector's synced items ordered by page name */
    List< SyncedItem > items( String connectorId );

    /** One synced item as recorded by {@link #recordSynced}, for admin "pages" listings. */
    record SyncedItem( String sourceUri, String pageName, java.time.Instant lastSynced ) {}
}
