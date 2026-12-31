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

import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The read calls of the design approval API (DPA-10 to DPA-13). A page is named by its canonical id; what it is now
 * comes from the page store, where to find it from {@code page_body_state}. No result holds body text (DPA-05): only
 * identifiers, version numbers, hashes, titles and heading texts.
 *
 * <p>One instance serves one request: the pages and states it reads are kept for the length of that request.</p>
 */
public final class PinReads {

    /** A page as it is now. {@code text} is the stored text and never leaves this class in a result. */
    private record Current( String canonicalId, String slug, Integer version, String text, String bodyHash,
                            RequirementSections sections, PageApproval approval ) {
    }

    /** What differs between the approved text and the current one, requirement by requirement. */
    public record Difference( List< String > changed, List< String > added, List< String > removed,
                              boolean outsideRequirements ) {
    }

    /**
     * A page described for pinning (DPA-10).
     *
     * @param difference set only when the text changed since it was approved or built and the approved text is in the
     *                   page's history
     */
    public record Description( String canonicalId, String slug, String title, Integer version, String bodyHash,
                               RequirementSections sections, PageApproval approval, boolean approvedTextAvailable,
                               Difference difference ) {
    }

    /** A caller's pin; {@code requirement} is null for a pin on the whole body. */
    public record Pin( String ref, String canonicalId, String requirement, String hash ) {
    }

    /** The answer to one pin (DPA-12). */
    public enum Result {
        CURRENT, STALE, PAGE_MISSING, SECTION_MISSING, SECTION_AMBIGUOUS
    }

    /** One checked pin. The page's fields are null when it is missing, the hash also when its section is. */
    public record Checked( String ref, Result result, Integer currentVersion, String currentHash,
                           ApprovalState pageState ) {
    }

    /** A page in the change list, with its latest state. */
    public record Change( PageBodyState row, ApprovalState state ) {
    }

    /**
     * A part of the change list.
     *
     * @param next the position to read on from
     * @param more whether rows after {@code next} are already there
     */
    public record Changes( List< Change > changes, long next, boolean more ) {
    }

    private final AttestationStore store;
    private final PageManager pages;
    private final Map< String, Optional< Current > > read = new HashMap<>();

    public PinReads( final AttestationStore store, final PageManager pages ) {
        this.store = store;
        this.pages = pages;
    }

    /** The page's description, or empty when no page has this id. */
    public Optional< Description > describe( final String canonicalId ) {
        return current( canonicalId ).map( this::description );
    }

    /** As {@link #describe}, for the page recorded under {@code slug} (DPA-11). */
    public Optional< Description > describeSlug( final String slug ) {
        return store.bodies().findLiveBySlug( slug ).stream().max( Comparator.comparingLong( PageBodyState::seq ) )
                .flatMap( row -> describe( row.canonicalId().strip() ) );
    }

    public List< Checked > check( final List< Pin > pins ) {
        return pins.stream().map( this::check ).toList();
    }

    /**
     * The pages whose row changed after {@code since}, oldest change first, at most {@code limit}. A deleted page is
     * stated as its records and its last body hash give it.
     */
    public Changes changes( final long since, final int limit ) {
        final List< PageBodyState > rows = store.bodies().changedSince( since, limit + 1 );
        final boolean more = rows.size() > limit;
        final List< PageBodyState > listed = more ? rows.subList( 0, limit ) : rows;
        final Map< String, List< PageAttestation > > records = store.attestations()
                .listForPages( listed.stream().map( r -> r.canonicalId().strip() ).toList() ).stream()
                .collect( Collectors.groupingBy( a -> a.content().canonicalId().strip() ) );
        final List< Change > changes = listed.stream().map( row -> new Change( row, PageApproval
                .from( records.getOrDefault( row.canonicalId().strip(), List.of() ), row.bodyHash() ).state() ) ).toList();
        return new Changes( changes, listed.isEmpty() ? since : listed.get( listed.size() - 1 ).seq(), more );
    }

    /** The position "from now". */
    public long latest() {
        return store.bodies().latestSeq();
    }

    private Optional< Current > current( final String canonicalId ) {
        return read.computeIfAbsent( canonicalId, this::load );
    }

    private Optional< Current > load( final String canonicalId ) {
        final Optional< PageBodyState > row = store.bodies().find( canonicalId ).filter( r -> !r.deleted() );
        if ( row.isEmpty() ) {
            return Optional.empty();
        }
        final String slug = row.get().slug();
        final Page page;
        final String text;
        try {
            if ( !pages.pageExists( slug ) ) {
                return Optional.empty();
            }
            page = pages.getPageInfo( slug, PageProvider.LATEST_VERSION );
            text = page == null ? null : pages.getPageText( slug, page.getVersion() );
        } catch ( final ProviderException e ) {
            throw unreadable( slug, e );
        }
        if ( text == null ) {
            throw unreadable( slug, null );
        }
        final String bodyHash = BodyHashes.bodyHash( text );
        return Optional.of( new Current( canonicalId, slug, page.getVersion() > 0 ? page.getVersion() : null, text,
                bodyHash, BodyHashes.requirementSections( text ),
                PageApproval.from( store.attestations().listForPage( canonicalId ), bodyHash ) ) );
    }

    private Description description( final Current page ) {
        final Object title = FrontmatterParser.parse( page.text() ).metadata().get( "title" );
        final Optional< String > approved = approvedText( page );
        final ApprovalState state = page.approval().state();
        final boolean changed = state == ApprovalState.CHANGED_SINCE_APPROVAL
                || state == ApprovalState.CHANGED_SINCE_BUILT;
        return new Description( page.canonicalId(), page.slug(),
                title == null || title.toString().isBlank() ? page.slug() : title.toString(), page.version(),
                page.bodyHash(), page.sections(), page.approval(), approved.isPresent(),
                changed ? approved.map( text -> difference( text, page ) ).orElse( null ) : null );
    }

    /**
     * The approved text from the page's history, when the version the approval names still holds the text it hashed
     * (DPA-08, DPA-22).
     */
    private Optional< String > approvedText( final Current page ) {
        final PageAttestation approved = page.approval().approved();
        if ( approved == null || approved.content().version() == null ) {
            return Optional.empty();
        }
        final String text;
        try {
            if ( !pages.pageExists( page.slug(), approved.content().version() ) ) {
                return Optional.empty();
            }
            text = pages.getPageText( page.slug(), approved.content().version() );
        } catch ( final ProviderException e ) {
            throw unreadable( page.slug(), e );
        }
        return text != null && BodyHashes.bodyHash( text ).equals( approved.content().bodyHash() )
                ? Optional.of( text ) : Optional.empty();
    }

    /**
     * A page that is there and cannot be read fails the call. Answering from the page manager's forgiving reads
     * would report a design as missing or changed because of a disk error.
     */
    private static IllegalStateException unreadable( final String slug, final ProviderException cause ) {
        return new IllegalStateException( "page " + slug + " could not be read", cause );
    }

    private static Difference difference( final String approvedText, final Current page ) {
        final Map< String, List< String > > before = hashesById( BodyHashes.requirementSections( approvedText ) );
        final Map< String, List< String > > now = hashesById( page.sections() );
        return new Difference(
                before.keySet().stream().filter( id -> now.containsKey( id ) && !before.get( id ).equals( now.get( id ) ) )
                        .toList(),
                only( now.keySet(), before.keySet() ), only( before.keySet(), now.keySet() ),
                !BodyHashes.outsideRequirementsHash( approvedText )
                        .equals( BodyHashes.outsideRequirementsHash( page.text() ) ) );
    }

    /** The hashes of the sections under each identifier, identifiers in page order. */
    private static Map< String, List< String > > hashesById( final RequirementSections sections ) {
        return sections.sections().stream().collect( Collectors.groupingBy( RequirementSection::id,
                java.util.LinkedHashMap::new, Collectors.mapping( RequirementSection::hash, Collectors.toList() ) ) );
    }

    private static List< String > only( final Set< String > in, final Set< String > notIn ) {
        return in.stream().filter( id -> !notIn.contains( id ) ).toList();
    }

    private Checked check( final Pin pin ) {
        final Optional< Current > found = current( pin.canonicalId() );
        if ( found.isEmpty() ) {
            return new Checked( pin.ref(), Result.PAGE_MISSING, null, null, null );
        }
        final Current page = found.get();
        if ( pin.requirement() == null ) {
            return compared( pin, page, page.bodyHash() );
        }
        final RequirementSections.Lookup section = page.sections().lookup( pin.requirement() );
        if ( section instanceof RequirementSections.Found one ) {
            return compared( pin, page, one.section().hash() );
        }
        return new Checked( pin.ref(), section instanceof RequirementSections.Ambiguous
                ? Result.SECTION_AMBIGUOUS : Result.SECTION_MISSING, page.version(), null, page.approval().state() );
    }

    private static Checked compared( final Pin pin, final Current page, final String hash ) {
        return new Checked( pin.ref(), Objects.equals( pin.hash(), hash ) ? Result.CURRENT : Result.STALE,
                page.version(), hash, page.approval().state() );
    }
}
