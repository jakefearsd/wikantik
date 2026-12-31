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
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.page.subsystem.lifecycle.PageLifecycle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What an administrator sees of the attestations and may delete (DPA-40, DPA-42). A release is a write:
 * {@link AttestationWrites#release}.
 */
public final class AttestationAdmin {

    /** How many records a computed filter reads at a time. */
    private static final int BATCH = 200;

    private final AttestationStore store;
    private final PageManager pages;
    private final AttestationWrites writes;

    public AttestationAdmin( final AttestationStore store, final PageManager pages, final PageLifecycle lifecycle ) {
        this.store = store;
        this.pages = pages;
        this.writes = new AttestationWrites( store, pages, lifecycle );
    }

    /**
     * What to list. {@code orphaned} and {@code textStatus} are worked out from the page store, not the database: a
     * null one does not narrow.
     */
    public record Query( AttestationFilter filter, Boolean orphaned, ApprovedText.TextStatus textStatus, int limit,
                         long offset ) {
    }

    /**
     * A record with the current condition of its page.
     *
     * @param pageName       the page's name now, or the recorded one when it is gone
     * @param currentVersion null when the page is gone
     * @param textStatus     null for a record that names no text ({@code withdrawn})
     */
    public record Row( PageAttestation attestation, boolean pageExists, String pageName, Integer currentVersion,
                       ApprovedText.TextStatus textStatus ) {
    }

    /** @param more whether there is a record after these */
    public record Listing( List< Row > rows, boolean more ) {
    }

    /**
     * What a delete did.
     *
     * @param pageExists true when nothing was deleted because the page is there
     * @param pageName   the page's name, or null when nothing is recorded for the id
     */
    public record Deletion( boolean pageExists, int deleted, String pageName ) {
    }

    /**
     * Records newest first, those of gone pages included. With {@code orphaned} or {@code textStatus} set, records
     * are read and judged one by one from the newest until the window is full: {@code textStatus} costs a page read
     * for each record looked at, up to all records the other filters keep.
     *
     * @throws IllegalStateException when the records or a page cannot be read
     */
    public Listing list( final Query query ) {
        // Without a computed filter the database can skip to the offset itself.
        final boolean computed = query.orphaned() != null || query.textStatus() != null;
        final Window window = new Window( query, computed ? query.offset() : 0 );
        final int batch = computed ? BATCH : window.wanted;
        long from = computed ? 0 : query.offset();
        while ( !window.full() ) {
            final List< PageAttestation > records = store.attestations().listAll( query.filter(), batch, from );
            records.forEach( window::offer );
            if ( !computed || records.size() < batch ) {
                break;
            }
            from += records.size();
        }
        return window.listing();
    }

    /** The rows of one call as they are gathered: the matches to skip, then one more than asked for. */
    private final class Window {

        private final Query query;
        private final int wanted;
        private long skip;
        private final List< Row > rows = new ArrayList<>();
        private final Map< String, Optional< String > > names = new HashMap<>();

        private Window( final Query query, final long skip ) {
            this.query = query;
            this.wanted = query.limit() + 1;
            this.skip = skip;
        }

        private boolean full() {
            return rows.size() >= wanted;
        }

        /** Keeps the record when it matches and lies in the window. */
        private void offer( final PageAttestation record ) {
            if ( full() ) {
                return;
            }
            final Optional< String > name = names.computeIfAbsent( record.content().canonicalId().strip(),
                    AttestationAdmin.this::currentName );
            if ( query.orphaned() != null && query.orphaned() == name.isPresent() ) {
                return;
            }
            // The page is read only for a record the filter judges by its text, or one that is kept.
            final ApprovedText.TextStatus status = query.textStatus() != null || skip == 0
                    ? textStatus( name, record ) : null;
            if ( query.textStatus() != null && status != query.textStatus() ) {
                return;
            }
            if ( skip > 0 ) {
                skip--;
                return;
            }
            rows.add( new Row( record, name.isPresent(), name.orElse( record.content().slug() ),
                    name.map( AttestationAdmin.this::currentVersion ).orElse( null ), status ) );
        }

        private Listing listing() {
            final boolean more = rows.size() > query.limit();
            return new Listing( List.copyOf( more ? rows.subList( 0, query.limit() ) : rows ), more );
        }
    }

    /**
     * Deletes every record of a page that no longer exists, under the lock of the name it had (DPA-42).
     *
     * @throws IllegalStateException when the records cannot be read or deleted
     */
    public Deletion deleteRecordsOfGonePage( final String canonicalId ) {
        return writes.underRecordedName( canonicalId, slug -> {
            final Optional< String > name = currentName( canonicalId );
            return name.isPresent() ? new Deletion( true, 0, name.get() )
                    : new Deletion( false, store.attestations().deleteAll( canonicalId ), slug );
        } ).orElseGet( () -> new Deletion( false, 0, null ) );
    }

    /**
     * The name of the page with this id when it still stands. The body row's "deleted" flag is not believed on its
     * own: a text that lost its id on disk, a restored file or an index that has not caught up all leave a page
     * standing behind a row that says gone, and its records still protect it. So every name the id has or had is
     * looked at, and a page found under one is the page unless its text names another id (the name was reused).
     */
    private Optional< String > currentName( final String canonicalId ) {
        for ( final String name : store.attestations().namesOf( canonicalId ) ) {
            try {
                if ( pages.pageExists( name ) && !carriesAnotherId( name, canonicalId ) ) {
                    return Optional.of( name );
                }
            } catch ( final ProviderException e ) {
                throw unreadable( name, e );
            }
        }
        return Optional.empty();
    }

    private boolean carriesAnotherId( final String name, final String canonicalId ) throws ProviderException {
        final String text = pages.getPageText( name, PageProvider.LATEST_VERSION );
        final Object id = text == null ? null : FrontmatterParser.parse( text ).metadata().get( "canonical_id" );
        return id != null && !id.toString().isBlank() && !id.toString().strip().equals( canonicalId.strip() );
    }

    private Integer currentVersion( final String name ) {
        try {
            final int version = pages.getPageInfo( name, PageProvider.LATEST_VERSION ).getVersion();
            return version > 0 ? version : null;
        } catch ( final ProviderException e ) {
            throw unreadable( name, e );
        }
    }

    private ApprovedText.TextStatus textStatus( final Optional< String > name, final PageAttestation record ) {
        if ( record.content().kind() == AttestationKind.WITHDRAWN ) {
            return null;
        }
        if ( name.isEmpty() ) {
            return ApprovedText.TextStatus.MISSING;
        }
        try {
            return ApprovedText.status( pages, name.get(), record );
        } catch ( final ProviderException e ) {
            throw unreadable( name.get(), e );
        }
    }

    private static IllegalStateException unreadable( final String name, final ProviderException cause ) {
        return new IllegalStateException( "page " + name + " could not be read", cause );
    }
}
