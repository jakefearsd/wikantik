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
import com.wikantik.util.TokenEstimator;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Makes a rendered briefing honour its token budget. Assembly charges only section and body text to
 * the budget, so the rendered headings and the pointer lists ("Available on request", "Elsewhere in
 * the wiki", the cited-contract pointers) are free there; this fitter charges them at render time.
 *
 * <p>While the render exceeds {@code budgetTokens} it removes one block at a time, re-rendering after
 * each removal, in this order: the last "Available on request" pointer, the last "Elsewhere in the
 * wiki" pointer, the last cited-contract pointer, the last "Nearest matches" pointer, the last task-relevant section, then the full bodies
 * (cited contracts, then pinned or cluster pages). It stops when the render fits or only the header is
 * left. Run it after {@link BriefingAclGate}, so it never sees content the caller may not view.</p>
 */
public final class BriefingBudgetFitter {

    /** Warning prefix; the dropped-item count and {@code " items dropped"} follow. */
    static final String TRIMMED_PREFIX = "briefing trimmed to fit budget: ";

    /** Warning when even the briefing with nothing in it exceeds the budget. */
    static final String HEADER_ONLY_WARNING = "budget below the briefing header; nothing but the header fits";

    private BriefingBudgetFitter() {
    }

    /**
     * Returns {@code briefing} itself when its render already fits; otherwise a trimmed copy whose
     * {@code usedTokens} is the rendered estimate and which carries the trim warning.
     */
    public static ContextBriefing fit( final ContextBriefing briefing,
                                       final Function< ContextBriefing, String > render ) {
        if ( TokenEstimator.estimate( render.apply( briefing ) ) <= briefing.budgetTokens() ) {
            return briefing;
        }
        final List< BundleSection > sections = new ArrayList<>( briefing.sections() );
        final List< BriefingItem > items = new ArrayList<>( briefing.items() );
        int dropped = 0;
        while ( true ) {
            final ContextBriefing candidate = build( briefing, sections, items, dropped, false );
            final int used = TokenEstimator.estimate( render.apply( candidate ) );
            if ( used <= briefing.budgetTokens() ) {
                return withUsed( candidate, used );
            }
            if ( !dropNext( sections, items ) ) {
                final ContextBriefing headerOnly = build( briefing, sections, items, dropped, true );
                return withUsed( headerOnly, TokenEstimator.estimate( render.apply( headerOnly ) ) );
            }
            dropped++;
        }
    }

    private static boolean isCited( final BriefingItem item ) {
        return ItemAssembler.ORIGIN_CITED.equals( item.origin() );
    }

    private static boolean isElsewhere( final BriefingItem item ) {
        return ItemAssembler.ORIGIN_ELSEWHERE.equals( item.origin() );
    }

    private static boolean isNearest( final BriefingItem item ) {
        return ItemAssembler.ORIGIN_NEAREST.equals( item.origin() );
    }

    /** A pin or cluster-member item, as opposed to one of the other origins. */
    private static boolean isOwn( final BriefingItem item ) {
        return !isCited( item ) && !isElsewhere( item ) && !isNearest( item );
    }

    private static boolean dropNext( final List< BundleSection > sections, final List< BriefingItem > items ) {
        return dropLast( items, item -> !item.included() && isOwn( item ) )
            || dropLast( items, BriefingBudgetFitter::isElsewhere )
            || dropLast( items, item -> isCited( item ) && !item.included() )
            || dropLast( items, BriefingBudgetFitter::isNearest )
            || dropLastSection( sections )
            || dropLast( items, BriefingBudgetFitter::isCited )
            || dropLast( items, item -> item.included() && isOwn( item ) );
    }

    private static boolean dropLastSection( final List< BundleSection > sections ) {
        if ( sections.isEmpty() ) return false;
        sections.remove( sections.size() - 1 );
        return true;
    }

    private static boolean dropLast( final List< BriefingItem > items, final Predicate< BriefingItem > match ) {
        for ( int i = items.size() - 1; i >= 0; i-- ) {
            if ( match.test( items.get( i ) ) ) {
                items.remove( i );
                return true;
            }
        }
        return false;
    }

    private static ContextBriefing build( final ContextBriefing original, final List< BundleSection > sections,
                                          final List< BriefingItem > items, final int dropped,
                                          final boolean headerOnly ) {
        final List< String > warnings = new ArrayList<>( original.warnings() );
        if ( headerOnly ) {
            warnings.add( HEADER_ONLY_WARNING );
        } else if ( dropped > 0 ) {
            warnings.add( TRIMMED_PREFIX + dropped + " items dropped" );
        }
        final BundleCoverage coverage = sections.size() == original.sections().size()
            ? original.coverage() : BundleCoverage.recount( original.coverage(), sections );
        return new ContextBriefing( original.prompt(), sections, coverage, items, warnings,
            original.budgetTokens(), original.usedTokens(), original.retrievalCoverage() );
    }

    private static ContextBriefing withUsed( final ContextBriefing b, final int used ) {
        return new ContextBriefing( b.prompt(), b.sections(), b.coverage(), b.items(), b.warnings(),
            b.budgetTokens(), used, b.retrievalCoverage() );
    }
}
