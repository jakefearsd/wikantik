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
package com.wikantik.knowledge.briefing;

import com.wikantik.api.briefing.BriefingItem;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.knowledge.bundle.QueryIdentifiers;
import com.wikantik.util.TokenEstimator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;

/**
 * Shared post-assembly ACL gate for the REST and MCP briefing surfaces, and the <b>single source of
 * pin warnings</b>. The assembler is ACL-agnostic (like {@code DefaultBundleAssemblyService}) and emits
 * no {@code "unknown pin: ..."} warnings; this gate owns them entirely, applied AFTER the
 * view filter so restricted pages are indistinguishable from nonexistent ones.
 *
 * <p><b>Existence-oracle defence.</b> Without this gate an anonymous caller could distinguish three
 * outcomes for a guessed page name — viewable / nonexistent / exists-but-restricted — from the
 * warnings, the {@code usedTokens} figure, and warning order/count. This gate collapses them:
 * <ul>
 *   <li><b>Warnings.</b> For each requested pin (in request order, deduped by the caller's raw input
 *       string), emit exactly one {@code "unknown pin: <input>"} unless the pin is <em>satisfied</em>
 *       — i.e. some KEPT (viewable) item matches it by slug or canonical_id. Attribution is by
 *       requested-pin, NOT by dropped-item, so a null-canonicalId index inconsistency on a dropped
 *       item cannot leak (a dropped restricted pin simply has no kept match → warned like any other
 *       unsatisfied pin). Nonexistent, ACL-dropped, and cap-dropped pins are byte-identical here.</li>
 *   <li><b>usedTokens.</b> Recomputed from KEPT content only (kept section texts + kept included-item
 *       bodies; pointer items contribute 0, matching the assembler). The assembler charged a
 *       restricted pin its full body estimate; leaving that in would leak the restricted page's
 *       size.</li>
 *   <li><b>Coverage.</b> {@code coverage} <em>and</em> {@code retrievalCoverage} are recounted over the KEPT
 *       sections. The retrieval backend does not ACL-filter, so the raw retrieval counts and confidence
 *       include pages the caller cannot view; that raw figure belongs to the server-side query log, which
 *       reads it from the briefing <em>before</em> this gate runs.</li>
 * </ul>
 *
 * <p><b>Weak coverage.</b> Sections that hardly match the prompt are not worth an agent's context: when the kept
 * sections' coverage is weak, they become at most {@link #NEAREST} {@code nearest} pointers, as in
 * {@code assemble_bundle}. A section the prompt names (its page, or a record such as {@code SA-92}) stays, and the
 * label is then partial. Decided here, over what the caller may view, so both surfaces agree.</p>
 *
 * <p>Once the gate has thinned the sections, {@code coverage} and {@code retrievalCoverage} report the top
 * similarity of the delivered sections, not of what retrieval found.</p>
 *
 * <p><b>Not masked (conscious accept):</b> cluster-name existence — the assembler's
 * {@code "unknown cluster: ..."} warnings pass through unchanged. Cluster names are lower-sensitivity
 * than page slugs; this is a recorded decision, not a silent gap.</p>
 *
 * <p><b>Also not masked (conscious accept):</b> tier-2 ordering and the {@code cited.max} /
 * {@code elsewhere.max} slots are computed ACL-agnostically, before this gate runs, so a restricted
 * member's links can influence which cited pages appear (and in what order). This is the same class of
 * disclosure as {@code list_clusters} article counts, which already reveal that restricted members
 * exist; a recorded decision, not a silent gap.</p>
 */
public final class BriefingAclGate {

    private BriefingAclGate() {}

    /** Most pointers a briefing with weak coverage gives instead of its sections. */
    static final int NEAREST = 3;

    /** Warning prefix for an unsatisfied pin. */
    static final String UNKNOWN_PIN_PREFIX = "unknown pin: ";

    /**
     * @param original       the ACL-agnostic briefing from the assembler
     * @param requestedPins  the caller's raw pin inputs (slug or canonical_id), in request order
     * @param canView        predicate: may the caller view this page slug?
     * @return a new briefing with non-viewable sections/items dropped, coverage + retrievalCoverage + usedTokens
     *         recomputed over kept content, and one {@code "unknown pin: <input>"} warning per
     *         unsatisfied requested pin
     */
    public static ContextBriefing gate( final ContextBriefing original,
                                        final List< String > requestedPins,
                                        final Predicate< String > canView ) {
        return gate( original, requestedPins, canView, null );
    }

    /**
     * As {@link #gate(ContextBriefing, List, Predicate)}, but a briefing the gate thinned is re-scored by
     * {@code rescore} (kept sections in, coverage out; normally the bundle service's {@code coverageFor}, which
     * applies the configured thresholds). A {@code null} function keeps the default-threshold fallback.
     */
    public static ContextBriefing gate( final ContextBriefing original,
                                        final List< String > requestedPins,
                                        final Predicate< String > canView,
                                        final BiFunction< BundleCoverage, List< BundleSection >, BundleCoverage > rescore ) {
        final List< BundleSection > viewable = original.sections().stream()
                .filter( s -> canView.test( s.slug() ) ).toList();
        final List< BriefingItem > viewableItems = original.items().stream()
                .filter( i -> canView.test( i.slug() ) ).toList();
        final boolean thinned = viewable.size() < original.sections().size();
        final Delivered delivered = deliver( original.prompt(), viewable, viewableItems,
                recount( original.coverage(), viewable, thinned, rescore ) );
        final List< BundleSection > keptSections = delivered.sections();
        final List< BriefingItem > keptItems = delivered.items();
        // The retrieval backend does not ACL-filter, so the raw retrieval coverage counts pages this caller
        // cannot view. Recount it the same way: the raw figure is for the server-side query log only.
        final BundleCoverage retrievalCoverage = recount( original.retrievalCoverage(), viewable, thinned, rescore );

        int usedTokens = 0;
        for ( final BundleSection s : keptSections ) {
            usedTokens += TokenEstimator.estimate( s.text() );
        }
        for ( final BriefingItem i : keptItems ) {
            if ( i.content() != null ) {
                usedTokens += TokenEstimator.estimate( i.content() );
            }
        }

        // Non-pin warnings (cluster, cap, degraded, ...) pass through unchanged; the assembler emits no
        // pin warnings, so pin warnings are appended here in request order.
        final List< String > warnings = new ArrayList<>( original.warnings() );
        final Set< String > seen = new LinkedHashSet<>();
        if ( requestedPins != null ) {
            for ( final String pin : requestedPins ) {
                if ( pin == null || !seen.add( pin ) ) continue;   // dedupe by raw input, keep order
                final boolean satisfied = keptItems.stream().anyMatch(
                        i -> pin.equals( i.slug() ) || pin.equals( i.canonicalId() ) );
                if ( !satisfied ) {
                    warnings.add( UNKNOWN_PIN_PREFIX + pin );
                }
            }
        }

        return new ContextBriefing( original.prompt(), keptSections, delivered.coverage(),
                keptItems, warnings, original.budgetTokens(), usedTokens, retrievalCoverage );
    }

    /** What a briefing carries once the coverage of its sections is known. */
    private record Delivered( List< BundleSection > sections, List< BriefingItem > items, BundleCoverage coverage ) { }

    private static Delivered deliver( final String prompt, final List< BundleSection > sections,
                                      final List< BriefingItem > items, final BundleCoverage coverage ) {
        if ( sections.isEmpty() || !BundleCoverage.WEAK.equals( coverage.confidence() ) ) {
            return new Delivered( sections, items, coverage );
        }
        final List< BundleSection > named = sections.stream().filter( s -> QueryIdentifiers.namesPage( prompt, s.slug() )
                || QueryIdentifiers.namesSection( prompt, s.headingPath() ) ).toList();
        if ( !named.isEmpty() ) {
            return new Delivered( named, items, new BundleCoverage( named.size(), BundleCoverage.distinctPages( named ),
                    coverage.topSimilarity(), BundleCoverage.PARTIAL ) );
        }
        final List< BriefingItem > out = new ArrayList<>( items );
        final Set< String > listed = new LinkedHashSet<>();
        items.stream().filter( BriefingItem::included ).forEach( i -> listed.add( i.slug() ) );
        final int full = listed.size() + NEAREST;
        for ( final BundleSection s : sections ) {
            if ( listed.size() < full && listed.add( s.slug() ) ) {
                out.add( new BriefingItem( s.slug(), s.canonicalId(), s.slug(), String.join( " › ", s.headingPath() ),
                        ItemAssembler.ORIGIN_NEAREST, false, null ) );
            }
        }
        return new Delivered( List.of(), out, BundleCoverage.recount( coverage, List.of() ) );
    }

    /**
     * Recounts over the kept sections. When the gate dropped sections, the top similarity is re-taken from the
     * kept ones too, so a hidden section's similarity cannot lift the label of the visible rest; the gate has no
     * assembly service, so the band uses the default thresholds.
     */
    private static BundleCoverage recount( final BundleCoverage original, final List< BundleSection > kept,
                                           final boolean thinned,
                                           final BiFunction< BundleCoverage, List< BundleSection >, BundleCoverage > rescore ) {
        if ( !thinned || original.topSimilarity() < 0 ) {
            return BundleCoverage.recount( original, kept );
        }
        if ( rescore != null ) {
            return rescore.apply( original, kept );
        }
        final double top = kept.stream().mapToDouble( BundleSection::score ).max().orElse( 0.0 );
        final int n = kept.size();
        final String confidence;
        if ( n == 0 || top < BundleCoverage.DEFAULT_PARTIAL_SIMILARITY ) {
            confidence = BundleCoverage.WEAK;
        } else if ( top >= BundleCoverage.DEFAULT_STRONG_SIMILARITY && n >= 3 ) {
            confidence = BundleCoverage.STRONG;
        } else {
            confidence = BundleCoverage.PARTIAL;
        }
        return new BundleCoverage( n, BundleCoverage.distinctPages( kept ), top, confidence );
    }
}
