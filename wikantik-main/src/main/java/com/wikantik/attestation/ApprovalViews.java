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
import com.wikantik.api.providers.PageProvider;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.stream.Collectors;

/**
 * The approval state the read surfaces show (DPA-21), worked out on every read from the `page_body_state` row and the
 * page's records (DPA-20). Each answer is the `approval` object of a surface: `state`, `version` and `at`, for a
 * caller who may see people also `by`, `item` and `url`, and from the calls that say so `changed`. A member without a
 * value is left out, and a page without a record has no object at all.
 *
 * <p>Nothing here may be cached by a caller: what it returns depends on who asks. No call fails: a read that does is
 * logged and the answer holds no approval.</p>
 */
public final class ApprovalViews {

    private static final Logger LOG = LogManager.getLogger( ApprovalViews.class );

    /** `bodyHash`: the hash the state was worked out from. */
    private record Page( String slug, PageApproval approval, String bodyHash ) {
    }

    private final AttestationStore store;
    private final PageManager pages;

    public ApprovalViews( final AttestationStore store, final PageManager pages ) {
        this.store = store;
        this.pages = pages;
    }

    /**
     * For listings: without `changed`, so that no page is read. Two queries for any number of pages.
     *
     * <p>By canonical id: only for a caller that holds the id of the record itself. An answer about a page known
     * by name uses {@link #bySlug}: a copy that keeps another page's id must not show that page's approval.
     *
     * @return the approval object of each of the pages that has a record, by canonical id
     */
    public Map< String, Map< String, Object > > summaries( final Collection< String > canonicalIds,
                                                           final boolean people ) {
        final Map< String, Map< String, Object > > out = new LinkedHashMap<>();
        read( canonicalIds ).forEach( ( id, page ) -> out.put( id, json( page.approval(), people ) ) );
        return out;
    }

    /** As {@link #summaries}, for where the text goes with it: a changed page also names what changed (DPA-21). */
    public Map< String, Map< String, Object > > withChanges( final Collection< String > canonicalIds,
                                                             final boolean people ) {
        final Map< String, Map< String, Object > > out = new LinkedHashMap<>();
        read( canonicalIds ).forEach( ( id, page ) -> out.put( id, full( page, people ) ) );
        return out;
    }

    /** As {@link #withChanges}, for the page now named `slug`. */
    public Optional< Map< String, Object > > forSlug( final String slug, final boolean people ) {
        return Optional.ofNullable( bySlug( List.of( slug ), Set.of( slug ), people ).get( slug ) );
    }

    /**
     * For the answer to a save of the page now named `slug`, to a caller who may edit it: with the people and with
     * what changed. The recorded hash is written after the save, by a step that can fail or be skipped. A state worked
     * out from the hash of an older text would call a changed text approved, so no state is given then.
     *
     * @param storedText the page's text as the save stored it
     * @return empty for a page without a record; an empty object when the page has records and its state is not
     *         known for this text
     */
    public Optional< Map< String, Object > > afterSave( final String slug, final String storedText ) {
        final Page page = readBySlug( List.of( slug ) ).get( slug );
        if ( page == null ) {
            return Optional.empty();
        }
        if ( storedText == null || !BodyHashes.bodyHash( storedText ).equals( page.bodyHash() ) ) {
            LOG.warn( "The recorded body hash of page {} is not that of the text just saved, so the answer to the "
                    + "save gives no approval state", slug );
            return Optional.of( Map.of() );
        }
        return Optional.of( full( page, true ) );
    }

    /**
     * For answers that know their pages by name. One read for all of them; only those in `withText`, whose text goes
     * with the answer, name what changed.
     *
     * @return the approval object of each of the pages that has a record, by the name asked for
     */
    public Map< String, Map< String, Object > > bySlug( final Collection< String > slugs,
                                                        final Set< String > withText, final boolean people ) {
        final Map< String, Map< String, Object > > out = new LinkedHashMap<>();
        readBySlug( slugs ).forEach( ( slug, page ) ->
                out.put( slug, withText.contains( slug ) ? full( page, people ) : json( page.approval(), people ) ) );
        return out;
    }

    private Map< String, Page > readBySlug( final Collection< String > slugs ) {
        final Set< String > names = slugs.stream().filter( s -> s != null && !s.isBlank() )
                .collect( Collectors.toCollection( LinkedHashSet::new ) );
        if ( names.isEmpty() ) {
            return Map.of();
        }
        try {
            final Map< String, PageBodyState > rows = store.bodies().findLiveBySlugs( names ).stream()
                    .collect( Collectors.toMap( PageBodyState::slug, row -> row,
                            BinaryOperator.maxBy( Comparator.comparingLong( PageBodyState::seq ) ) ) );
            final Map< String, List< PageAttestation > > records = records(
                    rows.values().stream().map( row -> row.canonicalId().strip() ).toList() );
            final Map< String, Page > out = new LinkedHashMap<>();
            for ( final String name : names ) {
                final PageBodyState row = rows.get( name );
                final List< PageAttestation > own = row == null ? null : records.get( row.canonicalId().strip() );
                if ( own != null ) {
                    out.put( name, new Page( row.slug(), PageApproval.from( own, row.bodyHash() ), row.bodyHash() ) );
                }
            }
            return out;
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not read the approval state of the pages {}, so none is shown: {}", names,
                    e.getMessage(), e );
            return Map.of();
        }
    }

    private Map< String, List< PageAttestation > > records( final Collection< String > canonicalIds ) {
        return canonicalIds.isEmpty() ? Map.of() : store.attestations().listForPages( canonicalIds ).stream()
                .collect( Collectors.groupingBy( a -> a.content().canonicalId().strip() ) );
    }

    private Map< String, Page > read( final Collection< String > canonicalIds ) {
        final Set< String > ids = canonicalIds.stream().filter( id -> id != null && !id.isBlank() )
                .collect( Collectors.toCollection( LinkedHashSet::new ) );
        if ( ids.isEmpty() ) {
            return Map.of();
        }
        try {
            final Map< String, List< PageAttestation > > records = records( ids );
            if ( records.isEmpty() ) {
                return Map.of();
            }
            final Map< String, Page > out = new LinkedHashMap<>();
            for ( final PageBodyState row : store.bodies().findByIds( records.keySet() ) ) {
                final String id = row.canonicalId().strip();
                if ( !row.deleted() ) {
                    out.put( id, new Page( row.slug(), PageApproval.from( records.get( id ), row.bodyHash() ), row.bodyHash() ) );
                }
            }
            return out;
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not read the approval state of {} pages, so none is shown: {}", ids.size(),
                    e.getMessage(), e );
            return Map.of();
        }
    }

    private Map< String, Object > full( final Page page, final boolean people ) {
        final Map< String, Object > json = json( page.approval(), people );
        final ApprovalState state = page.approval().state();
        if ( state == ApprovalState.CHANGED_SINCE_APPROVAL || state == ApprovalState.CHANGED_SINCE_BUILT ) {
            changed( page ).ifPresent( ids -> json.put( "changed", ids ) );
        }
        return json;
    }

    /**
     * The requirements that differ from the approved text: changed, added and removed ones. Empty when the approved
     * text is not available (DPA-22).
     */
    private Optional< List< String > > changed( final Page page ) {
        try {
            final Optional< String > approved =
                    PinReads.approvedText( pages, page.slug(), page.approval().approved() );
            if ( approved.isEmpty() ) {
                return Optional.empty();
            }
            final String current = pages.getPageText( page.slug(), PageProvider.LATEST_VERSION );
            if ( current == null ) {
                LOG.warn( "Page {} could not be read, so its changed requirements are not listed", page.slug() );
                return Optional.empty();
            }
            final PinReads.Difference difference = PinReads.difference( approved.get(), current );
            final List< String > ids = new ArrayList<>( difference.changed() );
            ids.addAll( difference.added() );
            ids.addAll( difference.removed() );
            return Optional.of( ids );
        } catch ( final ProviderException | RuntimeException e ) {
            LOG.warn( "Could not compare page {} with its approved text, so its changed requirements are not listed: {}",
                    page.slug(), e.getMessage(), e );
            return Optional.empty();
        }
    }

    private static Map< String, Object > json( final PageApproval approval, final boolean people ) {
        final Map< String, Object > json = new LinkedHashMap<>();
        json.put( "state", approval.state().wire() );
        if ( approval.approved() == null ) {
            return json;
        }
        final NewAttestation approved = approval.approved().content();
        put( json, "version", approved.version() );
        put( json, "at", approved.actedAt().toString() );
        if ( people ) {
            put( json, "by", approved.byName() );
            put( json, "item", approved.sourceItem() );
            put( json, "url", approved.sourceUrl() );
        }
        return json;
    }

    private static void put( final Map< String, Object > json, final String name, final Object value ) {
        if ( value != null ) {
            json.put( name, value );
        }
    }
}
