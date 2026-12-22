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
package com.wikantik.api.pagegraph;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Agent-facing, machine-queryable projection of wiki structure. Maintained
 * incrementally via {@code WikiPageEvent} subscriptions and rebuilt from
 * frontmatter on startup. Callers should treat every result as potentially
 * stale by {@link IndexHealth#lagSeconds} seconds — the service will surface
 * lag rather than return wrong data.
 *
 * <p>Pages without {@code canonical_id} frontmatter are still indexed: their ID is
 * synthesised, held in memory only, and counted in {@code unclaimedCanonicalIds}. The save
 * path enforces the id — see {@code docs/wikantik-pages/StructuralSpineDesign.md}.</p>
 *
 * <p>Queries answer from an immutable projection that a rebuild or page change replaces as a whole, so a result
 * never shows a half-applied change. Returned lists are immutable unless said otherwise.</p>
 */
public interface StructuralIndexService {

    /** @return a summary of every cluster that has members or a hub, sorted by cluster path */
    List< ClusterSummary > listClusters();

    /**
     * @param name a cluster path
     * @return the cluster's details, or empty when no page is a member of it
     */
    Optional< ClusterDetails > getCluster( String name );

    /**
     * @param minPages minimum pages per tag; a value below 1 counts as 1
     * @return the tag dictionary, most used tag first, ties by tag name
     */
    List< TagSummary > listTags( int minPages );

    /**
     * The tag dictionary counted over only the pages {@code visible} accepts, so a restricted page's tags (frontmatter or
     * inline) never reach a caller who cannot view it. Counts and sample ids are computed over the visible pages alone.
     *
     * @param minPages minimum pages per tag
     * @param visible  whether the caller may view a page
     */
    default List< TagSummary > listTags( final int minPages, final java.util.function.Predicate< PageDescriptor > visible ) {
        return TagAggregation.summaries( sitemap().pages().stream().filter( visible ).toList(), minPages );
    }

    /** @return the pages of that type, in no promised order; empty if none */
    List< PageDescriptor > listPagesByType( PageType type );

    /**
     * @param filter the criteria; see {@link StructuralFilter} for how its limit and cursor page through the result
     * @return the matching pages ordered by canonical id, at most {@code filter.limit()} of them
     */
    List< PageDescriptor > listPagesByFilter( StructuralFilter filter );

    /** @return every indexed page, ordered by slug, stamped with the time of the call */
    Sitemap sitemap();

    /** @return the page with that canonical id, or empty */
    Optional< PageDescriptor > getByCanonicalId( String canonicalId );

    /** @return the slug (page name) of the page with that canonical id, or empty */
    Optional< String > resolveSlugFromCanonicalId( String canonicalId );

    /** @return the canonical id of the page with that slug, or empty */
    Optional< String > resolveCanonicalIdFromSlug( String slug );

    /* --------------------------------------------------- Lifecycle */

    /** Rebuilds the projection from the authoritative frontmatter source. Blocks until complete. */
    void rebuild();

    /** @return the index's current health; a snapshot, not a live view */
    IndexHealth health();

    /**
     * Conflicts surfaced by the most recent rebuild — pages with a missing
     * canonical_id, relations whose target didn't resolve, etc. Admin-facing
     * endpoints expose this list under {@code /admin/page-graph/conflicts}.
     * Returns an immutable snapshot; safe to retain across calls.
     */
    List< StructuralConflict > conflicts();

    /**
     * Resolved verification metadata for {@code canonicalId} — the verifier and
     * timestamp from frontmatter, plus the rule-engine's confidence. Returns
     * {@link Optional#empty()} when no entry exists for the page; callers should
     * treat that as equivalent to {@link Verification#unverified()}.
     *
     * <p>The {@code /for-agent} projection consumes it as a first-class signal.</p>
     */
    Optional< Verification > verificationOf( String canonicalId );

    /**
     * Aggregate verification-confidence mix across all pages in the index.
     * The authoritative/provisional/stale tallies count every page (pages
     * with no verification row fold in as {@link Verification#unverified()},
     * which is PROVISIONAL), so those three sum to the total page count.
     * {@code noVerification} separately counts pages whose
     * {@link #verificationOf(String)} is empty.
     *
     * <p>Default implementation derived from {@link #sitemap} (every page; a
     * {@link #listPagesByFilter} call is capped at 1000) + {@link #verificationOf};
     * the single source of truth for the tally used
     * by {@code /admin/verification} and the admin overview dashboard.</p>
     */
    default VerificationCounts verificationCounts() {
        int authoritative = 0;
        int provisional = 0;
        int stale = 0;
        int noVerification = 0;
        for ( final PageDescriptor p : sitemap().pages() ) {
            final Optional< Verification > found = verificationOf( p.canonicalId() );
            if ( found.isEmpty() ) {
                noVerification++;
            }
            final Confidence c = found.orElseGet( Verification::unverified ).confidence();
            switch ( c ) {
                case AUTHORITATIVE -> authoritative++;
                case PROVISIONAL   -> provisional++;
                case STALE         -> stale++;
            }
        }
        return new VerificationCounts( authoritative, provisional, stale, noVerification );
    }

    /**
     * Title/alias lookup over the current projection; empty while the index is still warming
     * (no rebuild has completed yet) or for implementations that don't maintain one.
     */
    default java.util.Optional< PageTitleLookup > titleLookup() {
        return java.util.Optional.empty();
    }

    /** Snapshot of the current projection used by metrics and admin UIs. Stable for the duration of the call. */
    StructuralProjectionSnapshot snapshot();

    /** Immutable snapshot — exposed for observability but not for mutation. */
    interface StructuralProjectionSnapshot {
        int pageCount();
        int clusterCount();
        int tagCount();
        Instant generatedAt();

        /** Strictly increases on every rebuild and every incremental page change; lets caches validate cheaply. */
        long revision();
    }
}
