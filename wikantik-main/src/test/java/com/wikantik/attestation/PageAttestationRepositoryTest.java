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

import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@RequiresPostgres
class PageAttestationRepositoryTest {

    private static final String PAGE = "01ATTESTREPO00000000000001";
    private static final String OTHER = "01ATTESTREPO00000000000002";

    private PageAttestationRepository repo;
    private PageBodyStateRepository states;

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "page_attestations", "page_body_state" );
        repo = new PageAttestationRepository( PostgresTestDb.createDataSource() );
        states = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
    }

    static NewAttestation approval( final String page, final String key, final String requestHash ) {
        return new NewAttestation( AttestationKind.APPROVED, page, "Design", 9, "v1:b21c", null, "Dana Okafor",
                "kc:internal:8d1f", "looks right", Instant.parse( "2027-01-04T10:30:00Z" ), "wikantikwork", "PLAT-3",
                "https://work.example.com/PLAT-3", "work-key", key, requestHash );
    }

    private static NewAttestation withdrawal( final String page, final long target, final String key ) {
        return new NewAttestation( AttestationKind.WITHDRAWN, page, "Design", null, null, target, "Dana Okafor",
                null, null, Instant.parse( "2027-01-05T10:30:00Z" ), "wikantikwork", null, null, "work-key", key,
                "c".repeat( 64 ) );
    }

    private PageAttestation recorded( final NewAttestation a ) {
        return ( ( RecordOutcome.Recorded ) repo.record( a ) ).attestation();
    }

    private long seqOf( final String page ) {
        return states.find( page ).orElseThrow().seq();
    }

    @Test
    void aRecordReadsBackAsWritten() {
        final NewAttestation content = approval( PAGE, "k1", "a".repeat( 64 ) );
        final PageAttestation stored = recorded( content );

        assertEquals( content, stored.content() );
        assertTrue( stored.recordedAt() != null && stored.id() > 0 );
        assertEquals( Optional.of( stored ), repo.findById( stored.id() ) );
        assertEquals( Optional.of( stored ), repo.findByIdempotencyKey( "work-key", "k1" ) );
        assertEquals( Optional.empty(), repo.findByIdempotencyKey( "another-owner", "k1" ) );
    }

    @Test
    void recordingBumpsThePagesSeqAndCreatesAMissingRow() {
        recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );
        final PageBodyState created = states.find( PAGE ).orElseThrow();
        assertEquals( "Design", created.slug() );
        assertEquals( 9, created.version() );
        assertEquals( "v1:b21c", created.bodyHash() );

        states.write( PAGE, "Renamed", 12, "v1:other", false );
        final long before = seqOf( PAGE );
        recorded( approval( PAGE, "k2", "b".repeat( 64 ) ) );

        final PageBodyState after = states.find( PAGE ).orElseThrow();
        assertTrue( after.seq() > before );
        assertEquals( "Renamed", after.slug(), "a record never rewrites what the page is now" );
        assertEquals( "v1:other", after.bodyHash() );
    }

    @Test
    void theSameKeyAndContentReturnsTheFirstRecordAndWritesNothing() {
        final PageAttestation first = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );
        final long seq = seqOf( PAGE );

        assertEquals( new RecordOutcome.Repeated( first ), repo.record( approval( PAGE, "k1", "a".repeat( 64 ) ) ) );
        assertEquals( List.of( first ), repo.listForPage( PAGE ) );
        assertEquals( seq, seqOf( PAGE ) );
    }

    @Test
    void theSameKeyWithOtherContentIsAConflictAndWritesNothing() {
        final PageAttestation first = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );

        assertEquals( new RecordOutcome.Conflict( first.id() ),
                repo.record( approval( OTHER, "k1", "b".repeat( 64 ) ) ) );
        assertEquals( List.of(), repo.listForPage( OTHER ) );
        assertEquals( Optional.empty(), states.find( OTHER ) );
    }

    @Test
    void aWithdrawalPointsAtItsTargetAndOnlyOneIsKept() {
        final PageAttestation approved = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );
        final long seq = seqOf( PAGE );
        final PageAttestation withdrawn = recorded( withdrawal( PAGE, approved.id(), "w1" ) );

        assertTrue( seqOf( PAGE ) > seq );
        assertEquals( Optional.of( approved ), repo.findById( withdrawn.content().withdraws() ) );
        assertEquals( Optional.of( withdrawn ), repo.findWithdrawalOf( approved.id() ) );
        assertEquals( Optional.empty(), repo.findWithdrawalOf( withdrawn.id() ) );
        assertEquals( new RecordOutcome.Repeated( withdrawn ), repo.record( withdrawal( PAGE, approved.id(), "w1" ) ) );
        assertEquals( new RecordOutcome.AlreadyWithdrawn( withdrawn.id() ),
                repo.record( withdrawal( PAGE, approved.id(), "w2" ) ) );
    }

    @Test
    void aWithdrawalMustNameARecordOfTheSamePage() {
        final PageAttestation approved = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );

        assertThrows( IllegalArgumentException.class, () -> repo.record( withdrawal( OTHER, approved.id(), "w1" ) ) );
        assertThrows( IllegalArgumentException.class, () -> repo.record( withdrawal( PAGE, 999L, "w2" ) ) );
        assertEquals( List.of( approved ), repo.listAll( AttestationFilter.ALL, 10, 0 ) );
    }

    @Test
    void anUnknownKindIsNeverWritten() {
        final NewAttestation a = approval( PAGE, "k1", "a".repeat( 64 ) );
        final NewAttestation unknown = new NewAttestation( AttestationKind.UNKNOWN, PAGE, a.slug(), 9, a.bodyHash(),
                null, a.byName(), null, null, a.actedAt(), a.sourceProduct(), null, null, a.keyOwner(), "k1",
                a.requestHash() );
        assertThrows( IllegalArgumentException.class, () -> repo.record( unknown ) );
        assertEquals( AttestationKind.UNKNOWN, AttestationKind.fromWire( "rejected" ) );
    }

    @Test
    void listsAreNewestFirstPagedAndFiltered() {
        final PageAttestation one = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );
        final PageAttestation two = recorded( approval( OTHER, "k2", "a".repeat( 64 ) ) );
        final PageAttestation three = recorded( withdrawal( PAGE, one.id(), "w1" ) );

        assertEquals( List.of( three, one ), repo.listForPage( PAGE ) );
        assertEquals( List.of( three ), repo.listForPage( PAGE, 1 ) );
        assertEquals( List.of( three, two ), repo.listAll( AttestationFilter.ALL, 2, 0 ) );
        assertEquals( List.of( one ), repo.listAll( AttestationFilter.ALL, 2, 2 ) );
        assertEquals( List.of( two ), repo.listAll( new AttestationFilter( OTHER, null, null ), 10, 0 ) );
        assertEquals( List.of( three ),
                repo.listAll( new AttestationFilter( PAGE, AttestationKind.WITHDRAWN, "wikantikwork" ), 10, 0 ) );
        assertEquals( List.of(), repo.listAll( new AttestationFilter( null, null, "wikantik" ), 10, 0 ) );
    }

    @Test
    void thePageFilterTakesAnIdTheCurrentNameOrTheRecordedName() {
        final PageAttestation one = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );
        states.write( PAGE, "Renamed", 12, "v1:other", false );

        assertEquals( List.of( one ), repo.listAll( new AttestationFilter( "Renamed", null, null ), 10, 0 ) );
        assertEquals( List.of( one ), repo.listAll( new AttestationFilter( "Design", null, null ), 10, 0 ) );
        assertEquals( List.of( one ), repo.listAll( new AttestationFilter( PAGE, null, null ), 10, 0 ) );
        assertEquals( List.of(), repo.listAll( new AttestationFilter( "Other", null, null ), 10, 0 ) );
    }

    @Test
    void severalRecordsAreWrittenTogetherAndRepeatsAreLeftOut() {
        final List< PageAttestation > written = repo.recordAll( List.of( approval( PAGE, "k1", "a".repeat( 64 ) ),
                approval( PAGE, "k2", "b".repeat( 64 ) ) ) );

        assertEquals( 2, written.size() );
        assertEquals( List.of(), repo.recordAll( List.of( approval( PAGE, "k1", "a".repeat( 64 ) ) ) ) );
        assertEquals( 2, repo.listForPage( PAGE ).size() );
    }

    @Test
    void deleteAllRemovesOnlyThatPagesRecordsWithdrawalsIncluded() {
        final PageAttestation one = recorded( approval( PAGE, "k1", "a".repeat( 64 ) ) );
        final PageAttestation two = recorded( approval( OTHER, "k2", "a".repeat( 64 ) ) );
        recorded( withdrawal( PAGE, one.id(), "w1" ) );

        assertEquals( 2, repo.deleteAll( PAGE ) );
        assertEquals( List.of( two ), repo.listAll( AttestationFilter.ALL, 10, 0 ) );
        assertEquals( 0, repo.deleteAll( PAGE ) );
    }
}
