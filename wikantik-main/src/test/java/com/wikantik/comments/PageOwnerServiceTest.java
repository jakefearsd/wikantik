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
package com.wikantik.comments;

import com.wikantik.api.comments.PageOwnership;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

@RequiresPostgres
class PageOwnerServiceTest {

    private DataSource ds;
    private Set< String > users;
    private PageOwnerService svc;

    @BeforeEach
    void setUp() {
        this.ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "page_owners" );
        this.users = new HashSet<>( List.of( "alice", "bob", "admin" ) );
        this.svc = new PageOwnerService( ds, users::contains, defaultAuthorResolver() );
    }

    private Function< String, Optional< String > > defaultAuthorResolver() {
        return canonicalId -> switch ( canonicalId ) {
            case "CID-A" -> Optional.of( "alice" );
            case "CID-GHOST" -> Optional.of( "ghost" );   // user doesn't exist
            case "CID-NONE" -> Optional.empty();
            default -> Optional.empty();
        };
    }

    @Test
    void getOwner_never_overwrites_an_assigned_owner_when_the_first_read_misses() {
        svc.setOwner( "CID-A", "bob", "admin" );
        final java.util.concurrent.atomic.AtomicBoolean missed = new java.util.concurrent.atomic.AtomicBoolean();
        final PageOwnerService flaky = new PageOwnerService( ds, users::contains, defaultAuthorResolver() ) {
            @Override
            public Optional< PageOwnership > findRaw( final String canonicalId ) {
                // simulates findRaw swallowing a transient SQLException on the first call only
                return missed.compareAndSet( false, true ) ? Optional.empty() : super.findRaw( canonicalId );
            }
        };
        assertEquals( "bob", flaky.getOwner( "CID-A" ) );
        final PageOwnership row = svc.findRaw( "CID-A" ).orElseThrow();
        assertEquals( "bob", row.ownerLogin() );
        assertEquals( "admin", row.assignedBy() );
    }

    @Test
    void getOwner_bootstraps_from_frontmatter_when_author_exists() {
        assertEquals( "alice", svc.getOwner( "CID-A" ) );
        final PageOwnership row = svc.findRaw( "CID-A" ).orElseThrow();
        assertEquals( "alice", row.ownerLogin() );
        assertEquals( "system:bootstrap", row.assignedBy() );
    }

    @Test
    void getOwner_returns_admin_when_bootstrap_author_is_not_a_real_user() {
        assertEquals( "admin", svc.getOwner( "CID-GHOST" ) );
        assertNull( svc.findRaw( "CID-GHOST" ).orElseThrow().ownerLogin() );
    }

    @Test
    void getOwner_returns_admin_when_no_author_at_all() {
        assertEquals( "admin", svc.getOwner( "CID-NONE" ) );
        assertNull( svc.findRaw( "CID-NONE" ).orElseThrow().ownerLogin() );
    }

    @Test
    void getOwner_stores_configured_default_owner_when_author_unresolvable() {
        // A service configured with a default owner ("agents", a real user) must
        // STORE that owner for agent/unresolvable-author pages — not leave NULL —
        // so the data structure is consistent and By-Owner can find them.
        users.add( "agents" );
        final PageOwnerService withDefault =
                new PageOwnerService( ds, users::contains, defaultAuthorResolver(), "agents" );
        assertEquals( "agents", withDefault.getOwner( "CID-GHOST" ) );
        assertEquals( "agents", withDefault.findRaw( "CID-GHOST" ).orElseThrow().ownerLogin(),
                "unresolvable author must be stored as the configured default owner, not NULL" );
    }

    @Test
    void getOwner_stores_default_owner_when_no_author_at_all() {
        users.add( "agents" );
        final PageOwnerService withDefault =
                new PageOwnerService( ds, users::contains, defaultAuthorResolver(), "agents" );
        assertEquals( "agents", withDefault.getOwner( "CID-NONE" ) );
        assertEquals( "agents", withDefault.findRaw( "CID-NONE" ).orElseThrow().ownerLogin() );
    }

    @Test
    void getOwner_still_prefers_a_real_author_over_the_default_owner() {
        users.add( "agents" );
        final PageOwnerService withDefault =
                new PageOwnerService( ds, users::contains, defaultAuthorResolver(), "agents" );
        assertEquals( "alice", withDefault.getOwner( "CID-A" ) );
        assertEquals( "alice", withDefault.findRaw( "CID-A" ).orElseThrow().ownerLogin() );
    }

    @Test
    void getOwner_stores_null_when_default_owner_is_not_a_real_user() {
        // Misconfigured / unseeded default owner must degrade safely to NULL
        // rather than writing a dangling owner_login. Read still falls back to admin.
        final PageOwnerService withMissingDefault =
                new PageOwnerService( ds, users::contains, defaultAuthorResolver(), "agents" );
        assertEquals( "admin", withMissingDefault.getOwner( "CID-NONE" ) );
        assertNull( withMissingDefault.findRaw( "CID-NONE" ).orElseThrow().ownerLogin(),
                "unseeded default owner must not be persisted; row stays NULL" );
    }

    @Test
    void getOwner_returns_admin_when_owner_was_later_deleted() {
        svc.setOwner( "CID-A", "alice", "admin" );
        users.remove( "alice" );
        assertEquals( "admin", svc.getOwner( "CID-A" ) );
    }

    @Test
    void setOwner_records_assigned_by_and_at() {
        svc.setOwner( "CID-A", "bob", "admin" );
        final PageOwnership row = svc.findRaw( "CID-A" ).orElseThrow();
        assertEquals( "bob", row.ownerLogin() );
        assertEquals( "admin", row.assignedBy() );
        assertNotNull( row.assignedAt() );
    }

    @Test
    void setOwner_overwrites_existing_row_assigned_by_and_at() {
        svc.setOwner( "CID-A", "alice", "system:bootstrap" );
        final java.time.Instant first = svc.findRaw( "CID-A" ).orElseThrow().assignedAt();
        // Give Postgres/H2 timestamp resolution a millisecond.
        try { Thread.sleep( 10 ); } catch ( final InterruptedException e ) { Thread.currentThread().interrupt(); } // sleep kept: timestamp ordering
        svc.setOwner( "CID-A", "bob", "admin" );
        final com.wikantik.api.comments.PageOwnership row = svc.findRaw( "CID-A" ).orElseThrow();
        assertEquals( "bob", row.ownerLogin(),
                "second setOwner must overwrite the existing row, not insert a duplicate" );
        assertEquals( "admin", row.assignedBy() );
        assertNotNull( row.assignedAt() );
        // (We don't assert strictly newer than `first` because the resolution at
        // CURRENT_TIMESTAMP can be coarse in H2 — but the overwrite of all three
        // fields proves the ON CONFLICT DO UPDATE branch fired.)
    }

    @Test
    void bulkReassign_moves_all_pages_from_one_owner_to_another() {
        svc.setOwner( "CID-1", "alice", "admin" );
        svc.setOwner( "CID-2", "alice", "admin" );
        svc.setOwner( "CID-3", "bob",   "admin" );
        final int moved = svc.bulkReassign( "alice", "bob", "admin" );
        assertEquals( 2, moved );
        assertEquals( "bob", svc.findRaw( "CID-1" ).orElseThrow().ownerLogin() );
        assertEquals( "bob", svc.findRaw( "CID-2" ).orElseThrow().ownerLogin() );
    }

    @Test
    void orphanByOwner_nulls_out_owner_for_all_their_pages() {
        svc.setOwner( "CID-1", "alice", "admin" );
        svc.setOwner( "CID-2", "alice", "admin" );
        svc.setOwner( "CID-3", "bob",   "admin" );
        final int orphaned = svc.orphanByOwner( "alice", "system:user-deleted:alice" );
        assertEquals( 2, orphaned );
        assertNull( svc.findRaw( "CID-1" ).orElseThrow().ownerLogin() );
        assertNull( svc.findRaw( "CID-2" ).orElseThrow().ownerLogin() );
        assertEquals( "bob", svc.findRaw( "CID-3" ).orElseThrow().ownerLogin() );
    }

    @Test
    void listOrphaned_returns_only_null_owner_rows_paginated() {
        svc.setOwner( "CID-1", "alice", "admin" );
        svc.setOwner( "CID-2", null,    "admin" );
        svc.setOwner( "CID-3", null,    "admin" );
        final List< PageOwnership > orphaned = svc.listOrphaned( 100, 0 );
        assertEquals( 2, orphaned.size() );
        assertEquals( 2, svc.countOrphaned() );
    }

    @Test
    void reassignFromOrphaned_moves_all_null_owner_rows() {
        svc.setOwner( "CID-1", null,    "admin" );
        svc.setOwner( "CID-2", null,    "admin" );
        svc.setOwner( "CID-3", "bob",   "admin" );
        final int moved = svc.reassignFromOrphaned( "alice", "admin" );
        assertEquals( 2, moved );
        assertEquals( "alice", svc.findRaw( "CID-1" ).orElseThrow().ownerLogin() );
        assertEquals( "alice", svc.findRaw( "CID-2" ).orElseThrow().ownerLogin() );
        assertEquals( "bob", svc.findRaw( "CID-3" ).orElseThrow().ownerLogin() );
    }

    @Test
    void listByOwner_returns_owned_pages_paginated() {
        svc.setOwner( "CID-1", "alice", "admin" );
        svc.setOwner( "CID-2", "alice", "admin" );
        svc.setOwner( "CID-3", "bob",   "admin" );
        assertEquals( 2, svc.listByOwner( "alice", 100, 0 ).size() );
        assertEquals( 2, svc.countByOwner( "alice" ) );
    }

    @Test
    void deleteForPage_removes_only_that_pages_ownership_row() {
        svc.setOwner( "CID-GONE", "alice", "admin" );
        svc.setOwner( "CID-KEPT", "bob", "admin" );

        assertEquals( 1, svc.deleteForPage( "CID-GONE" ) );

        assertTrue( svc.findRaw( "CID-GONE" ).isEmpty(), "a deleted page's owner row must not linger" );
        assertEquals( "bob", svc.findRaw( "CID-KEPT" ).orElseThrow().ownerLogin() );
        assertEquals( 0, svc.deleteForPage( "CID-GONE" ), "idempotent" );
    }
}
