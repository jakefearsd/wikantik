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

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static com.wikantik.attestation.ApprovalState.APPROVED;
import static com.wikantik.attestation.ApprovalState.BUILT;
import static com.wikantik.attestation.ApprovalState.CHANGED_SINCE_APPROVAL;
import static com.wikantik.attestation.ApprovalState.CHANGED_SINCE_BUILT;
import static com.wikantik.attestation.ApprovalState.DRAFT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The state of a page, worked out from its attestations and the hash of its current body (DPA-20). */
class PageApprovalTest {

    private static final String A = "v1:a";
    private static final String B = "v1:b";

    private static PageAttestation record( final long id, final AttestationKind kind, final String hash,
                                           final Long withdraws ) {
        return new PageAttestation( id, Instant.EPOCH, new NewAttestation( kind, "c", "S", 1, hash, withdraws, "Dana",
                null, null, Instant.EPOCH, "p", null, null, "o", "k" + id, "r" ) );
    }

    private static PageAttestation approved( final long id, final String hash ) {
        return record( id, AttestationKind.APPROVED, hash, null );
    }

    private static PageAttestation built( final long id, final String hash ) {
        return record( id, AttestationKind.BUILT, hash, null );
    }

    private static PageAttestation withdrawn( final long id, final long target ) {
        return record( id, AttestationKind.WITHDRAWN, null, target );
    }

    private static PageApproval of( final String current, final PageAttestation... records ) {
        return PageApproval.from( List.of( records ), current );
    }

    private static void assertState( final ApprovalState state, final String current, final PageAttestation... records ) {
        assertEquals( state, of( current, records ).state() );
    }

    @Test
    void noApprovalIsDraft() {
        assertState( DRAFT, A );
        assertState( DRAFT, A, built( 1, A ) );
        assertState( DRAFT, A, record( 1, AttestationKind.UNKNOWN, A, null ) );
        assertNull( of( A ).approved() );
        assertNull( of( A ).built() );
    }

    @Test
    void theNewestApprovalDecidesAndAnUndoneChangeReturnsToApproved() {
        assertState( APPROVED, A, approved( 1, A ) );
        assertState( CHANGED_SINCE_APPROVAL, B, approved( 1, A ) );
        assertState( APPROVED, A, approved( 1, A ) );
        // newest by id, whatever order the records arrive in
        assertState( CHANGED_SINCE_APPROVAL, A, approved( 1, A ), approved( 2, B ) );
        assertEquals( 2, of( A, approved( 2, B ), approved( 1, A ) ).approved().id() );
    }

    @Test
    void aWithdrawnRecordDoesNotCount() {
        assertState( DRAFT, A, approved( 1, A ), withdrawn( 2, 1 ) );
        assertState( APPROVED, A, approved( 1, A ), approved( 2, B ), withdrawn( 3, 2 ) );
        assertState( APPROVED, A, approved( 1, A ), built( 2, A ), withdrawn( 3, 2 ) );
        assertNull( of( A, approved( 1, A ), built( 2, A ), withdrawn( 3, 2 ) ).built() );
    }

    @Test
    void aBuiltRecordNewerThanTheApprovalMakesItBuilt() {
        assertState( BUILT, A, approved( 1, A ), built( 2, A ) );
        assertState( BUILT, B, approved( 1, A ), built( 2, B ) );
        assertState( CHANGED_SINCE_BUILT, B, approved( 1, A ), built( 2, A ) );
        // the text is the approved one again, but not the one confirmed as built
        assertState( CHANGED_SINCE_BUILT, A, approved( 1, A ), built( 2, B ) );
        // one of several built records has the current text
        assertState( BUILT, A, approved( 1, A ), built( 2, A ), built( 3, B ) );
        assertEquals( 2, of( A, approved( 1, A ), built( 2, A ), built( 3, B ) ).built().id() );
    }

    @Test
    void aBuiltRecordOlderThanTheApprovalIsIgnored() {
        assertState( APPROVED, B, approved( 1, A ), built( 2, A ), approved( 3, B ) );
        assertNull( of( B, approved( 1, A ), built( 2, A ), approved( 3, B ) ).built() );
    }

    @Test
    void withdrawingAnApprovalEndsTheBuiltRecordWrittenUnderIt() {
        // B was approved and confirmed as built; that approval is taken back, the older approval of A stands again
        final PageAttestation[] records = { approved( 1, A ), approved( 2, B ), built( 3, B ), withdrawn( 4, 2 ) };
        assertState( CHANGED_SINCE_APPROVAL, B, records );
        assertState( APPROVED, A, records );
        assertNull( of( B, records ).built() );
        assertEquals( 1, of( B, records ).approved().id() );
        // and with no older approval the page is a draft
        assertState( DRAFT, A, approved( 1, A ), built( 2, A ), withdrawn( 3, 1 ) );
    }

    @Test
    void aBuiltRecordWrittenAfterAnEarlierWithdrawalStandsUnderTheApprovalThenInForce() {
        // the approval of B was already taken back when A was confirmed as built, so that record belongs to A's approval
        assertState( BUILT, A, approved( 1, A ), approved( 2, B ), withdrawn( 3, 2 ), built( 4, A ) );
    }

    @Test
    void aBuiltRecordCountsAgainWhenTheApprovalThatReplacedItsOwnIsWithdrawn() {
        final PageAttestation[] records = { approved( 1, A ), built( 2, A ), approved( 3, B ), withdrawn( 4, 3 ) };
        assertState( BUILT, A, records );
        assertEquals( 2, of( A, records ).built().id() );
    }

    @Test
    void theRecordsThatCountAreTheLiveApprovalsAndTheBuiltRecordsUnderThem() {
        assertEquals( List.of(), ids( PageApproval.counting( List.of( approved( 1, A ), built( 2, A ), withdrawn( 3, 1 ) ) ) ) );
        assertEquals( List.of( 2L, 1L ), ids( PageApproval.counting( List.of( approved( 1, A ), built( 2, A ) ) ) ) );
        assertEquals( List.of( 1L ), ids( PageApproval.counting(
                List.of( approved( 1, A ), approved( 2, B ), built( 3, B ), withdrawn( 4, 2 ) ) ) ) );
        assertEquals( List.of( 1L ), ids( PageApproval.counting( List.of( approved( 1, A ), built( 2, A ), withdrawn( 3, 2 ) ) ) ) );
        // a built record with no approval before it never counted for anything
        assertEquals( List.of( 2L ), ids( PageApproval.counting( List.of( built( 1, A ), approved( 2, A ) ) ) ) );
    }

    private static List< Long > ids( final List< PageAttestation > records ) {
        return records.stream().map( PageAttestation::id ).toList();
    }

    @Test
    void theStatesAreSpelledAsTheApiSpellsThem() {
        assertEquals( "draft,approved,changed_since_approval,built,changed_since_built",
                String.join( ",", java.util.Arrays.stream( ApprovalState.values() ).map( ApprovalState::wire ).toList() ) );
    }
}
