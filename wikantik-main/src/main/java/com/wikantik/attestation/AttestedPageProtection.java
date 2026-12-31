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
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.page.subsystem.lifecycle.PageDeleteGuard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.List;

/**
 * Refuses to delete an attested page, and to delete or purge an attested version (DPA-25). A record protects while
 * it is {@code approved} or {@code built} and no {@code withdrawn} record takes it back. When the records cannot be
 * read, the delete is refused too.
 */
final class AttestedPageProtection implements PageDeleteGuard {

    private final PageAttestationRepository records;
    private final PageBodyStateRepository bodies;
    private final PageProvider provider;

    AttestedPageProtection( final PageAttestationRepository records, final PageBodyStateRepository bodies,
                            final PageProvider provider ) {
        this.records = records;
        this.bodies = bodies;
        this.provider = provider;
    }

    @Override
    public void beforePageDelete( final String pageName ) throws ProviderException {
        final List< PageAttestation > live = protecting( pageName );
        if ( !live.isEmpty() ) {
            throw refused( "Page '" + pageName + "' cannot be deleted", live );
        }
    }

    @Override
    public void beforeVersionDelete( final String pageName, final int version ) throws ProviderException {
        final List< PageAttestation > live = protecting( pageName );
        if ( live.isEmpty() ) {
            return;
        }
        final int number = version == PageProvider.LATEST_VERSION
                ? provider.getPageInfo( pageName, version ).getVersion()
                : version;
        final List< PageAttestation > ofVersion = live.stream()
                .filter( a -> Integer.valueOf( number ).equals( a.content().version() ) ).toList();
        if ( !ofVersion.isEmpty() ) {
            throw refused( "Version " + number + " of page '" + pageName + "' cannot be deleted or purged", ofVersion );
        }
        // Deleting the only version deletes the page.
        if ( provider.getVersionHistory( pageName ).size() <= 1 ) {
            throw refused( "The only version of page '" + pageName + "' cannot be deleted", live );
        }
    }

    /** The live records of the page now under this name, newest first. */
    private List< PageAttestation > protecting( final String pageName ) throws ProviderException {
        try {
            final List< PageAttestation > own = new ArrayList<>();
            final Map< String, Boolean > elsewhere = new HashMap<>();
            for ( final PageAttestation a : records.listLiveForPage( canonicalIdInText( pageName ), pageName ) ) {
                final String id = a.content().canonicalId().strip();
                if ( !elsewhere.containsKey( id ) ) {
                    elsewhere.put( id, heldByAnotherPage( id, pageName ) );
                }
                if ( !elsewhere.get( id ) ) {
                    own.add( a );
                }
            }
            return own;
        } catch ( final IllegalStateException e ) {
            throw new ProviderException( "Could not check whether page '" + pageName
                    + "' is attested, so nothing was deleted", e );
        }
    }

    /**
     * Whether the id belongs to another page that still exists: then this page is a copy that carries that page's
     * id in its text, and that page's records are not about it.
     */
    private boolean heldByAnotherPage( final String canonicalId, final String pageName ) throws ProviderException {
        final Optional< PageBodyState > row = bodies.find( canonicalId );
        return row.isPresent() && !row.get().deleted() && !row.get().slug().equals( pageName )
                && provider.pageExists( row.get().slug() );
    }

    /** The id the page's current text carries, or {@code null}. It follows the page through a rename. */
    private String canonicalIdInText( final String pageName ) throws ProviderException {
        if ( !provider.pageExists( pageName ) ) {
            return null;
        }
        final String text = provider.getPageText( pageName, PageProvider.LATEST_VERSION );
        final Object id = FrontmatterParser.parse( text ).metadata().get( "canonical_id" );
        return id == null ? null : id.toString().strip();
    }

    private static AttestedPageException refused( final String what, final List< PageAttestation > live ) {
        final PageAttestation newest = live.get( 0 );
        final NewAttestation a = newest.content();
        final String item = a.sourceItem() == null ? "" : " " + a.sourceItem();
        final String more = live.size() == 1 ? "" : " and " + ( live.size() - 1 ) + " more";
        return new AttestedPageException( what + ": it is attested ("
                + ( a.kind() == AttestationKind.BUILT ? "confirmed as built" : "approved" ) + " by " + a.byName()
                + " at " + a.actedAt() + ", version " + a.version() + ", source " + a.sourceProduct() + item + more
                + "). An administrator can release the page on the Attestations admin screen"
                + " (POST /admin/attestations/release); after that it can be deleted." );
    }
}
