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
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.knowledge.chunking.ChangeNotes;
import com.wikantik.knowledge.chunking.ChangeNotes.Note;
import com.wikantik.knowledge.currency.PageCurrency;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders a {@link ContextBriefing} to injection-ready markdown: a coverage summary followed by
 * retrieval-driven sections (or, when nothing matched well, links to the nearest ones), standing (full-content) context, the contracts the project cites, the
 * out-of-scope pages found elsewhere in the wiki (grouped by cluster), budget-trimmed pointers, and
 * any assembly warnings. Every heading is omitted when it would be empty. A retrieved section carries what the
 * {@link PageCurrency} given knows about it: its dates in the heading and its change notes above the text.
 */
public final class MarkdownBriefingRenderer {

    private static final String UNCLUSTERED = "(unclustered)";

    private MarkdownBriefingRenderer() {
    }

    /** Renders the briefing after trimming it to its token budget (see {@link BriefingBudgetFitter}). */
    public static String renderFitted( final ContextBriefing briefing ) {
        return render( BriefingBudgetFitter.fit( briefing, MarkdownBriefingRenderer::render ) );
    }

    /** Without change notes and dates. */
    public static String render( final ContextBriefing briefing ) {
        return render( briefing, PageCurrency.NONE );
    }

    public static String render( final ContextBriefing briefing, final PageCurrency currency ) {
        return render( briefing, currency, Map.of() );
    }

    /** @param approvals the `approval` object of each page that has one, by page name; a page says it before its text */
    public static String render( final ContextBriefing briefing, final PageCurrency currency,
                                 final Map< String, Map< String, Object > > approvals ) {
        final StringBuilder sb = new StringBuilder();
        sb.append( "# Wiki context briefing\n" );
        final Tiers tiers = Tiers.of( briefing.items() );
        sb.append( coverageLine( briefing.coverage(), tiers.elsewhere().size() ) ).append( '\n' );

        if ( !briefing.sections().isEmpty() ) {
            sb.append( "\n## Task-relevant sections\n" );
            for ( final BundleSection section : briefing.sections() ) {
                sb.append( '\n' ).append( sectionHeading( section, currency ) ).append( "\n\n" )
                    .append( BriefingApprovalNotes.before( approvals.get( section.slug() ) ) );
                appendSectionBody( sb, section, currency.notes( section.slug(), section.headingPath() ) );
            }
        }

        appendNearest( sb, tiers.nearest(), approvals );
        appendStanding( sb, tiers.standing(), approvals );
        appendCited( sb, tiers.cited(), approvals );
        appendElsewhere( sb, tiers.elsewhere(), approvals );
        appendAvailableOnRequest( sb, tiers.pointers(), approvals );

        if ( !briefing.warnings().isEmpty() ) {
            sb.append( '\n' ).append( "> Briefing warnings: " )
                .append( String.join( "; ", briefing.warnings() ) ).append( '\n' );
        }

        return sb.toString();
    }

    /** The change notes not already in the text, then the text; a superseded section is its notes alone. */
    private static void appendSectionBody( final StringBuilder sb, final BundleSection section, final List< Note > notes ) {
        final boolean superseded = notes.stream().anyMatch( Note::superseded );
        final List< Note > shown = superseded ? notes : ChangeNotes.notIn( section.text(), notes );
        shown.forEach( note -> sb.append( "> " ).append( note.text() ).append( '\n' ) );
        if ( !superseded ) {
            sb.append( shown.isEmpty() ? "" : "\n" ).append( section.text() ).append( '\n' );
        }
    }

    /** The briefing's items split by origin — the one place origin decides which heading an item lands under. */
    private record Tiers( List< BriefingItem > standing, List< BriefingItem > cited,
                          List< BriefingItem > elsewhere, List< BriefingItem > nearest,
                          List< BriefingItem > pointers ) {

        static Tiers of( final List< BriefingItem > items ) {
            final List< BriefingItem > standing = new ArrayList<>();
            final List< BriefingItem > cited = new ArrayList<>();
            final List< BriefingItem > elsewhere = new ArrayList<>();
            final List< BriefingItem > nearest = new ArrayList<>();
            final List< BriefingItem > pointers = new ArrayList<>();
            for ( final BriefingItem item : items ) {
                if ( ItemAssembler.ORIGIN_CITED.equals( item.origin() ) ) {
                    cited.add( item );
                } else if ( ItemAssembler.ORIGIN_ELSEWHERE.equals( item.origin() ) ) {
                    elsewhere.add( item );
                } else if ( ItemAssembler.ORIGIN_NEAREST.equals( item.origin() ) ) {
                    nearest.add( item );
                } else if ( item.included() ) {
                    standing.add( item );
                } else {
                    pointers.add( item );
                }
            }
            return new Tiers( standing, cited, elsewhere, nearest, pointers );
        }
    }

    private static void appendNearest( final StringBuilder sb, final List< BriefingItem > nearest,
                                       final Map< String, Map< String, Object > > approvals ) {
        if ( nearest.isEmpty() ) return;
        sb.append( "\n## Nearest matches\n\nNothing in the wiki matched the prompt well. The closest sections:\n\n" );
        for ( final BriefingItem item : nearest ) {
            sb.append( "- `" ).append( item.slug() ).append( '`' );
            if ( !item.summary().isBlank() ) {
                sb.append( " › " ).append( item.summary() );
            }
            sb.append( BriefingApprovalNotes.after( approvals.get( item.slug() ) ) ).append( '\n' );
        }
    }

    private static void appendStanding( final StringBuilder sb, final List< BriefingItem > standing,
                                        final Map< String, Map< String, Object > > approvals ) {
        if ( standing.isEmpty() ) return;
        sb.append( "\n## Standing context\n" );
        standing.forEach( item -> appendBody( sb, item, approvals ) );
    }

    /** Cited bodies first, each as a standing-context entry, then the trimmed ones as pointer lines. */
    private static void appendCited( final StringBuilder sb, final List< BriefingItem > cited,
                                     final Map< String, Map< String, Object > > approvals ) {
        if ( cited.isEmpty() ) return;
        sb.append( "\n## Contracts this project cites\n" );
        cited.stream().filter( BriefingItem::included ).forEach( item -> appendBody( sb, item, approvals ) );
        final List< BriefingItem > pointers = cited.stream().filter( item -> !item.included() ).toList();
        if ( !pointers.isEmpty() ) {
            sb.append( '\n' );
            pointers.forEach( item -> sb.append( pointerLine( item, approvals ) ).append( '\n' ) );
        }
    }

    private static void appendElsewhere( final StringBuilder sb, final List< BriefingItem > elsewhere,
                                         final Map< String, Map< String, Object > > approvals ) {
        if ( elsewhere.isEmpty() ) return;
        final Map< String, List< BriefingItem > > byCluster = new LinkedHashMap<>();
        for ( final BriefingItem item : elsewhere ) {
            final String cluster = item.cluster() == null || item.cluster().isBlank() ? UNCLUSTERED : item.cluster();
            byCluster.computeIfAbsent( cluster, k -> new ArrayList<>() ).add( item );
        }
        sb.append( "\n## Elsewhere in the wiki\n\n" );
        byCluster.forEach( ( cluster, members ) -> {
            sb.append( "- **" ).append( cluster ).append( "**\n" );
            members.forEach( item -> sb.append( elsewhereLine( item ) )
                    .append( BriefingApprovalNotes.after( approvals.get( item.slug() ) ) ).append( '\n' ) );
        } );
    }

    private static void appendAvailableOnRequest( final StringBuilder sb, final List< BriefingItem > pointers,
                                                  final Map< String, Map< String, Object > > approvals ) {
        if ( pointers.isEmpty() ) return;
        sb.append( "\n## Available on request\n\n" );
        pointers.forEach( item -> sb.append( pointerLine( item, approvals ) ).append( '\n' ) );
    }

    private static void appendBody( final StringBuilder sb, final BriefingItem item,
                                    final Map< String, Map< String, Object > > approvals ) {
        sb.append( '\n' ).append( "### " ).append( item.title() )
            .append( " (`" ).append( item.slug() ).append( "`)\n\n" )
            .append( BriefingApprovalNotes.before( approvals.get( item.slug() ) ) )
            .append( item.content() ).append( '\n' );
    }

    /**
     * The delivered coverage, then &mdash; only when out-of-scope hits were turned into {@code elsewhere}
     * pointers &mdash; how many further sections they stand for, so a briefing with no delivered sections is
     * not read as "the wiki has nothing on this". The retrieval confidence is deliberately not rendered: it is
     * a server-side figure computed before the ACL gate.
     */
    private static String coverageLine( final BundleCoverage coverage, final int elsewhereCount ) {
        final StringBuilder sb = new StringBuilder( "_Coverage: " ).append( coverage.confidence() )
            .append( " — " ).append( coverage.sectionCount() )
            .append( " sections across " ).append( coverage.distinctPageCount() ).append( " pages. Deepen with " )
            .append( "`assemble_bundle(\"<question>\")`; fetch full pages with `read_pages`." );
        if ( elsewhereCount == 1 ) {
            sb.append( " 1 further section from another project is listed under \"Elsewhere in the wiki\"." );
        } else if ( elsewhereCount > 1 ) {
            sb.append( ' ' ).append( elsewhereCount )
                .append( " further sections from other projects are listed under \"Elsewhere in the wiki\"." );
        }
        return sb.append( '_' ).toString();
    }

    private static String sectionHeading( final BundleSection section, final PageCurrency currency ) {
        final StringBuilder sb = new StringBuilder( "### " ).append( section.slug() );
        if ( !section.headingPath().isEmpty() ) {
            sb.append( " › " ).append( String.join( " › ", section.headingPath() ) );
        }
        final CitationHandle citation = section.citation();
        sb.append( " (" ).append( citation.canonicalId() ).append( " @ v" )
            .append( citation.version() );
        currency.edited( section.slug() ).ifPresent( day -> sb.append( ", edited " ).append( day ) );
        currency.verified( section.slug() ).ifPresent( day -> sb.append( ", verified " ).append( day ) );
        sb.append( ')' );
        return sb.toString();
    }

    /** {@code   - <slug> › <headingPath> (`canonicalId`)}; the heading path and the id are dropped when absent. */
    private static String elsewhereLine( final BriefingItem item ) {
        final StringBuilder sb = new StringBuilder( "  - " ).append( item.slug() );
        final String headingPath = item.summary();
        if ( headingPath != null && !headingPath.isBlank() ) {
            sb.append( " › " ).append( headingPath );
        }
        if ( item.canonicalId() != null ) {
            sb.append( " (`" ).append( item.canonicalId() ).append( "`)" );
        }
        return sb.toString();
    }

    private static String pointerLine( final BriefingItem item, final Map< String, Map< String, Object > > approvals ) {
        final StringBuilder sb = new StringBuilder( "- **" ).append( item.title() )
            .append( "** (`" ).append( item.slug() ).append( "`)" );
        final String summary = item.summary();
        if ( summary != null && !summary.isBlank() ) {
            sb.append( " — " ).append( summary );
        }
        return sb.append( BriefingApprovalNotes.after( approvals.get( item.slug() ) ) ).toString();
    }
}
