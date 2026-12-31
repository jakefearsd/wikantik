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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.ApprovedText;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.PageAttestation;

import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * What a {@code read_pages} call with {@code approved: true} knows before it reads the pages, and the approved text
 * it then gives for each (DPA-22).
 *
 * @param off    the attestation feature is off
 * @param bySlug the approval that counts, for each viewable page that has one
 */
record ApprovedReads( boolean off, Map< String, PageAttestation > bySlug ) {

    /**
     * The text to give for one page, or the reason there is none.
     *
     * @param error the reason code for the entry, or null when there is text
     * @param text  the approved text; null when there is an error
     */
    record Found( String error, String text ) {
    }

    /** Only the pages the caller may view are asked for. A null store means the feature is off. */
    static ApprovedReads of( final Supplier< AttestationStore > attestations, final Set< String > visible ) {
        final AttestationStore store = attestations.get();
        return store == null ? new ApprovedReads( true, Map.of() )
                : new ApprovedReads( false, ApprovedText.approvals( store, visible ) );
    }

    /**
     * The approved text of {@code slug}; on success {@code entry} says that it is the approved text, at which
     * version it was found, and what the current version is. Never the current text.
     */
    Found read( final PageManager pages, final String slug, final int currentVersion,
                final Map< String, Object > entry ) throws ProviderException {
        if ( off ) {
            return new Found( "attestations_off", null );
        }
        final ApprovedText found = ApprovedText.read( pages, slug, bySlug.get( slug ) );
        if ( found.reason() != null ) {
            return new Found( found.reason() == ApprovedText.Reason.NOT_APPROVED
                    ? "not_approved" : "approved_text_unavailable", null );
        }
        entry.put( "approved", true );
        entry.put( "version", found.version() );
        entry.put( "currentVersion", currentVersion );
        return new Found( null, found.text() );
    }
}
