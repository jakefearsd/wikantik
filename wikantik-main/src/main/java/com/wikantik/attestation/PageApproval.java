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

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A page's approval state, worked out from its attestations and the hash of its current body (DPA-20); nothing of it
 * is stored.
 *
 * <p>A record that a {@code withdrawn} record names does not count, for good: withdrawing the withdrawal does not bring
 * it back. A {@code built} record stands under the approval that was in force when it was written, and counts only
 * while that approval does: taking the approval back ends it too, without a record of its own. Only {@code built}
 * records newer than the deciding approval count. While there is such a record, the page is {@code built} when one of
 * them has the current hash and {@code changed_since_built} otherwise, also when the current text is the approved one
 * again.</p>
 *
 * @param state    the state
 * @param approved the newest approval that counts, or null
 * @param built    the {@code built} record behind {@code built} or {@code changed_since_built}, or null
 */
public record PageApproval( ApprovalState state, PageAttestation approved, PageAttestation built ) {

    /**
     * The records of one page that count, newest first: every approval that no withdrawal names, and every
     * {@code built} record that no withdrawal names and whose approval counts. These decide the state and protect the
     * page and their versions (DPA-25).
     *
     * @param records every record of the page, in any order
     */
    public static List< PageAttestation > counting( final List< PageAttestation > records ) {
        final Map< Long, Long > withdrawnBy = new HashMap<>();
        for ( final PageAttestation r : records ) {
            if ( r.content().kind() == AttestationKind.WITHDRAWN && r.content().withdraws() != null ) {
                withdrawnBy.put( r.content().withdraws(), r.id() );
            }
        }
        final List< PageAttestation > approvals = records.stream()
                .filter( r -> r.content().kind() == AttestationKind.APPROVED )
                .sorted( Comparator.comparingLong( PageAttestation::id ).reversed() ).toList();
        return records.stream()
                .filter( r -> !withdrawnBy.containsKey( r.id() ) )
                .filter( r -> r.content().kind() == AttestationKind.APPROVED
                        || r.content().kind() == AttestationKind.BUILT && standsUnderALiveApproval( r, approvals, withdrawnBy ) )
                .sorted( Comparator.comparingLong( PageAttestation::id ).reversed() ).toList();
    }

    /**
     * Whether the approval in force when {@code built} was written still counts. That approval is the newest one older
     * than the record which no withdrawal older than the record had taken back.
     */
    private static boolean standsUnderALiveApproval( final PageAttestation built, final List< PageAttestation > newestFirst,
                                                     final Map< Long, Long > withdrawnBy ) {
        return newestFirst.stream()
                .filter( a -> a.id() < built.id() )
                .filter( a -> !withdrawnBy.containsKey( a.id() ) || withdrawnBy.get( a.id() ) > built.id() )
                .findFirst()
                .filter( a -> !withdrawnBy.containsKey( a.id() ) )
                .isPresent();
    }

    /**
     * @param records         every record of the page, in any order
     * @param currentBodyHash the hash of the page's current body
     */
    public static PageApproval from( final List< PageAttestation > records, final String currentBodyHash ) {
        final List< PageAttestation > newestFirst = counting( records );
        final PageAttestation approved = newestFirst.stream()
                .filter( r -> r.content().kind() == AttestationKind.APPROVED ).findFirst().orElse( null );
        if ( approved == null ) {
            return new PageApproval( ApprovalState.DRAFT, null, null );
        }
        final List< PageAttestation > builds = newestFirst.stream()
                .filter( r -> r.content().kind() == AttestationKind.BUILT && r.id() > approved.id() ).toList();
        if ( builds.isEmpty() ) {
            return new PageApproval( approved.content().bodyHash().equals( currentBodyHash )
                    ? ApprovalState.APPROVED : ApprovalState.CHANGED_SINCE_APPROVAL, approved, null );
        }
        return builds.stream().filter( r -> r.content().bodyHash().equals( currentBodyHash ) ).findFirst()
                .map( r -> new PageApproval( ApprovalState.BUILT, approved, r ) )
                .orElseGet( () -> new PageApproval( ApprovalState.CHANGED_SINCE_BUILT, approved, builds.get( 0 ) ) );
    }
}
