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
package com.wikantik.attestation;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@RequiresPostgres
class PageBodyStateRepositoryTest {

    private static final String A = "01BODYSTATE000000000000001";
    private static final String B = "01BODYSTATE000000000000002";

    private PageBodyStateRepository repo;

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "page_body_state" );
        repo = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
    }

    private PageBodyState row( final String page ) {
        return repo.find( page ).orElseThrow();
    }

    @Test
    void theFirstWriteCreatesTheRow() {
        assertEquals( Optional.empty(), repo.find( A ) );
        assertTrue( repo.write( A, "Design", 1, "v1:one", false ) );

        final PageBodyState state = row( A );
        assertEquals( new PageBodyState( A, state.seq(), "Design", 1, "v1:one", state.changedAt(), false ), state );
        assertEquals( state.seq(), repo.latestSeq() );
    }

    @Test
    void aNewHashTakesANewSeq() {
        repo.write( A, "Design", 1, "v1:one", false );
        final long first = row( A ).seq();

        assertTrue( repo.write( A, "Design", 2, "v1:two", false ) );
        assertTrue( row( A ).seq() > first );
        assertEquals( "v1:two", row( A ).bodyHash() );
    }

    @Test
    void aSlugOrVersionOnlyChangeIsStoredAndKeepsSeq() {
        repo.write( A, "Design", 1, "v1:one", false );
        final PageBodyState first = row( A );

        assertFalse( repo.write( A, "Renamed", 2, "v1:one", false ) );
        assertEquals( new PageBodyState( A, first.seq(), "Renamed", 2, "v1:one", first.changedAt(), false ), row( A ) );
    }

    @Test
    void deletingAndCreatingAgainEachTakeANewSeq() {
        repo.write( A, "Design", 1, "v1:one", false );
        final long first = row( A ).seq();

        assertTrue( repo.write( A, "Design", null, null, true ) );
        final PageBodyState gone = row( A );
        assertTrue( gone.deleted() && gone.seq() > first );
        assertEquals( null, gone.version() );
        assertFalse( repo.write( A, "Design", null, null, true ) );

        assertTrue( repo.write( A, "Design", 1, "v1:one", false ) );
        assertTrue( row( A ).seq() > gone.seq() );
    }

    @Test
    void bumpMovesAnExistingRowOnly() {
        assertFalse( repo.bump( A ) );
        repo.write( A, "Design", 1, "v1:one", false );
        final PageBodyState first = row( A );

        assertTrue( repo.bump( A ) );
        assertTrue( row( A ).seq() > first.seq() );
        assertEquals( "v1:one", row( A ).bodyHash() );
    }

    @Test
    void changesComeInSeqOrderOncePerPageAfterTheCursor() {
        assertEquals( 0, repo.latestSeq() );
        repo.write( A, "A", 1, "v1:one", false );
        final long cursor = repo.latestSeq();
        repo.write( B, "B", 1, "v1:one", false );
        repo.write( A, "A", 2, "v1:two", false );
        repo.write( A, "A", 3, "v1:three", false );

        assertEquals( List.of( row( B ), row( A ) ), repo.changedSince( cursor, 10 ) );
        assertEquals( List.of( row( B ) ), repo.changedSince( cursor, 1 ) );
        assertEquals( List.of(), repo.changedSince( repo.latestSeq(), 10 ) );
    }

    /** Two running wikis share the database: a later seq must not commit before an earlier one. */
    @Test
    void aSeqIsTakenOnlyWhileNoOtherWriterHoldsOneUncommitted() throws Exception {
        final Jdbc jdbc = new Jdbc( PostgresTestDb.createDataSource() );
        final CompletableFuture< Boolean > write = jdbc.inTransaction( conn -> {
            jdbc.query( conn, "SELECT pg_advisory_xact_lock(hashtext('wikantik.page_body_state.seq'))",
                    SqlBinder.NONE, rs -> Boolean.TRUE );
            final CompletableFuture< Boolean > pending =
                    CompletableFuture.supplyAsync( () -> repo.write( A, "A", 1, "v1:one", false ) );
            assertThrows( TimeoutException.class, () -> pending.get( 700, TimeUnit.MILLISECONDS ) );
            return pending;
        } );
        assertTrue( write.get( 10, TimeUnit.SECONDS ) );
    }
}
