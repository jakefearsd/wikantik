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

import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The approved text of a page, read from the page's history at the version its approval names and proven by the
 * approval's hash (DPA-08, DPA-22, DPA-23).
 *
 * @param reason  why there is no text, or null when there is
 * @param text    the whole stored text at that version, frontmatter included; null when there is a reason
 * @param version the version the text was found at; 0 when there is a reason
 */
public record ApprovedText( Reason reason, String text, int version ) {

    /** Why a page has no approved text to give. */
    public enum Reason {
        /** No approval, or every approval is withdrawn. */
        NOT_APPROVED,
        /** The history does not hold the version the approval names, or holds another text there. */
        UNAVAILABLE
    }

    /** How the text an attestation names stands against the page's history (DPA-40). */
    public enum TextStatus {
        /** The version is there and its body has the record's hash. */
        PRESENT,
        /** The history does not hold the version. */
        MISSING,
        /** The version is there with another body. */
        DIFFERS;

        /** The lower-case name used in JSON and in the filter. */
        public String wire() {
            return name().toLowerCase( Locale.ROOT );
        }
    }

    /**
     * What became of the text {@code record} names, on the page now named {@code slug}. Call it for a record that
     * names a text ({@code approved}, {@code built}) on a page that exists.
     *
     * @throws ProviderException when the page is there and cannot be read
     */
    public static TextStatus status( final PageManager pages, final String slug, final PageAttestation record )
            throws ProviderException {
        final Integer version = record.content().version();
        if ( version == null || !pages.pageExists( slug, version ) ) {
            return TextStatus.MISSING;
        }
        return textAt( pages, slug, record ) != null ? TextStatus.PRESENT : TextStatus.DIFFERS;
    }

    /** The stored text at the record's version when its body has the record's hash, else null. */
    private static String textAt( final PageManager pages, final String slug, final PageAttestation record )
            throws ProviderException {
        final String text = pages.getPageText( slug, record.content().version() );
        return text != null && BodyHashes.bodyHash( text ).equals( record.content().bodyHash() ) ? text : null;
    }

    /**
     * The approved text of the page now named {@code slug}.
     *
     * @param approved the approval that counts, or null when there is none
     * @throws ProviderException when the page is there and cannot be read: that is no answer about the text
     */
    public static ApprovedText read( final PageManager pages, final String slug, final PageAttestation approved )
            throws ProviderException {
        if ( approved == null ) {
            return none( Reason.NOT_APPROVED );
        }
        final Integer version = approved.content().version();
        if ( version == null || !pages.pageExists( slug, version ) ) {
            return none( Reason.UNAVAILABLE );
        }
        final String text = textAt( pages, slug, approved );
        return text != null ? new ApprovedText( null, text, version ) : none( Reason.UNAVAILABLE );
    }

    /**
     * The approval that counts (see {@link PageApproval}) for each of the named pages that has one, in two reads
     * however many pages there are. A name with no live {@code page_body_state} row, or no approval, is left out.
     */
    public static Map< String, PageAttestation > approvals( final AttestationStore store,
                                                            final Collection< String > slugs ) {
        // Two rows under one name: the one that changed last is the page, as in PinReads.describeSlug.
        final Map< String, String > idsBySlug = store.bodies().findLiveBySlugs( slugs ).stream()
                .sorted( Comparator.comparingLong( PageBodyState::seq ) )
                .collect( Collectors.toMap( PageBodyState::slug, row -> row.canonicalId().strip(), ( a, b ) -> b ) );
        final Map< String, List< PageAttestation > > records = store.attestations().listForPages( idsBySlug.values() )
                .stream().collect( Collectors.groupingBy( a -> a.content().canonicalId().strip() ) );
        final Map< String, PageAttestation > approvals = new LinkedHashMap<>();
        idsBySlug.forEach( ( slug, id ) -> {
            // Which approval counts does not depend on the current body's hash; only the state does.
            final PageAttestation approved = PageApproval.from( records.getOrDefault( id, List.of() ), "" ).approved();
            if ( approved != null ) {
                approvals.put( slug, approved );
            }
        } );
        return approvals;
    }

    private static ApprovedText none( final Reason reason ) {
        return new ApprovedText( reason, null, 0 );
    }
}
