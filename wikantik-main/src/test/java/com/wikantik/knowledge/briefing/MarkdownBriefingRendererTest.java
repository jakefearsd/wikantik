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
import com.wikantik.knowledge.currency.PageCurrency;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkdownBriefingRendererTest {

    @Test
    void rendersFullBriefing() {
        final CitationHandle citation = new CitationHandle(
            "deploy-guide", 7, List.of( "Setup" ), "<section text>", "sha256:abc" );
        final BundleSection section = new BundleSection(
            "deploy-guide", "DeployGuide", List.of( "Setup" ), "<section text>", 0.91, citation );
        final BundleCoverage coverage = new BundleCoverage( 2, 2, 0.91, BundleCoverage.STRONG );
        final BriefingItem included = new BriefingItem(
            "BillingProcess", "billing-process", "Billing Process", "", "pin", true, "<page body>" );
        final BriefingItem pointer = new BriefingItem(
            "Q3Goals", "q3-goals", "Q3 Goals", "One-line summary here.", "pin", false, null );
        final ContextBriefing briefing = new ContextBriefing(
            "what is the deploy process", List.of( section ), coverage,
            List.of( included, pointer ), List.of( "unknown pin: Nope" ), 4000, 1200 );

        final String expected = """
            # Wiki context briefing
            _Coverage: strong — 2 sections across 2 pages. Deepen with `assemble_bundle("<question>")`; fetch full pages with `read_pages`._

            ## Task-relevant sections

            ### DeployGuide › Setup (deploy-guide @ v7)

            <section text>

            ## Standing context

            ### Billing Process (`BillingProcess`)

            <page body>

            ## Available on request

            - **Q3 Goals** (`Q3Goals`) — One-line summary here.

            > Briefing warnings: unknown pin: Nope
            """;

        assertEquals( expected, MarkdownBriefingRenderer.render( briefing ) );
    }

    private static PageCurrency currencyOf( final String pageText ) {
        final com.wikantik.api.core.Page page = org.mockito.Mockito.mock( com.wikantik.api.core.Page.class );
        org.mockito.Mockito.when( page.getLastModified() ).thenReturn(
                java.util.Date.from( java.time.Instant.parse( "2026-12-27T10:00:00Z" ) ) );
        final com.wikantik.api.managers.PageManager pages = org.mockito.Mockito.mock( com.wikantik.api.managers.PageManager.class );
        org.mockito.Mockito.when( pages.getPageWithoutMetadata( org.mockito.ArgumentMatchers.eq( "Log" ),
                org.mockito.ArgumentMatchers.anyInt() ) ).thenReturn( page );
        org.mockito.Mockito.when( pages.getPureText( org.mockito.ArgumentMatchers.eq( "Log" ),
                org.mockito.ArgumentMatchers.anyInt() ) ).thenReturn( pageText );
        final com.wikantik.api.pagegraph.StructuralIndexService index =
                org.mockito.Mockito.mock( com.wikantik.api.pagegraph.StructuralIndexService.class );
        org.mockito.Mockito.when( index.resolveCanonicalIdFromSlug( "Log" ) ).thenReturn( java.util.Optional.of( "01LOG" ) );
        org.mockito.Mockito.when( index.verificationOf( "01LOG" ) ).thenReturn( java.util.Optional.of(
                new com.wikantik.api.pagegraph.Verification( java.time.Instant.parse( "2026-10-24T08:00:00Z" ), "alice", null, null ) ) );
        return PageCurrency.of( pages, index, () -> null );
    }

    private static ContextBriefing logBriefing( final int budget, final String... texts ) {
        final List< BundleSection > sections = java.util.Arrays.stream( texts ).map( text -> new BundleSection( "01LOG", "Log",
                List.of( "SA-86" ), text, 0.9, new CitationHandle( "01LOG", 103, List.of( "SA-86" ), text, "h" ) ) ).toList();
        return new ContextBriefing( "q", sections, new BundleCoverage( sections.size(), 1, 0.9, BundleCoverage.STRONG ),
                List.of(), List.of(), budget, 0 );
    }

    @Test
    void aChangedSectionShowsItsNoteAboveTheTextAndItsDatesInTheHeading() {
        final String rendered = MarkdownBriefingRenderer.render( logBriefing( 4000, "A later part." ),
                currencyOf( "## SA-86\n\n> **Changed by SA-87**: moved.\n\nBody.\n" ) );

        assertTrue( rendered.endsWith( """
            ### Log › SA-86 (01LOG @ v103, edited 2026-12-27, verified 2026-10-24)

            > Changed by SA-87: moved.

            A later part.
            """ ), rendered );
    }

    @Test
    void aSupersededSectionShowsOnlyItsNote() {
        final String rendered = MarkdownBriefingRenderer.render( logBriefing( 4000, "Wrong by now." ),
                currencyOf( "## SA-86\n\n> **Superseded by SA-87**\n\nWrong by now.\n" ) );

        assertTrue( rendered.endsWith( "verified 2026-10-24)\n\n> Superseded by SA-87\n" ), rendered );
    }

    /** The notes count towards the budget: the fit measures the same text that is sent. */
    @Test
    void aBriefingWithNotesStaysWithinItsBudget() {
        final PageCurrency currency = currencyOf( "## SA-86\n\n> **Changed by SA-87**: " + "word ".repeat( 60 ) + "\n\nBody.\n" );
        final java.util.function.Function< ContextBriefing, String > render = b -> MarkdownBriefingRenderer.render( b, currency );
        final ContextBriefing briefing = logBriefing( 300, "one ".repeat( 40 ), "two ".repeat( 40 ), "three ".repeat( 40 ) );

        final ContextBriefing fitted = BriefingBudgetFitter.fit( briefing, render );

        assertTrue( BriefingBudgetFitter.fit( briefing, MarkdownBriefingRenderer::render ).sections().size() > fitted.sections().size(),
                "positive control: without the notes more sections fit" );
        assertTrue( fitted.sections().size() > 0, "positive control: something fits" );
        assertTrue( com.wikantik.util.TokenEstimator.estimate( render.apply( fitted ) ) <= 300, render.apply( fitted ) );
    }

    /** The pins-only briefing of {@link #rendersFullBriefing()}, with its pre-tier-headings expected output. */
    @Test
    void omitsNewHeadingsWhenEmpty() {
        final CitationHandle citation = new CitationHandle(
            "deploy-guide", 7, List.of( "Setup" ), "<section text>", "sha256:abc" );
        final BundleSection section = new BundleSection(
            "deploy-guide", "DeployGuide", List.of( "Setup" ), "<section text>", 0.91, citation );
        final BundleCoverage coverage = new BundleCoverage( 2, 2, 0.91, BundleCoverage.STRONG );
        final BriefingItem included = new BriefingItem(
            "BillingProcess", "billing-process", "Billing Process", "", "pin", true, "<page body>" );
        final BriefingItem pointer = new BriefingItem(
            "Q3Goals", "q3-goals", "Q3 Goals", "One-line summary here.", "pin", false, null );
        final ContextBriefing briefing = new ContextBriefing(
            "what is the deploy process", List.of( section ), coverage,
            List.of( included, pointer ), List.of( "unknown pin: Nope" ), 4000, 1200 );

        // Copied verbatim from rendersFullBriefing before the cited/elsewhere tiers were added.
        final String expected = """
            # Wiki context briefing
            _Coverage: strong — 2 sections across 2 pages. Deepen with `assemble_bundle("<question>")`; fetch full pages with `read_pages`._

            ## Task-relevant sections

            ### DeployGuide › Setup (deploy-guide @ v7)

            <section text>

            ## Standing context

            ### Billing Process (`BillingProcess`)

            <page body>

            ## Available on request

            - **Q3 Goals** (`Q3Goals`) — One-line summary here.

            > Briefing warnings: unknown pin: Nope
            """;

        final String rendered = MarkdownBriefingRenderer.render( briefing );

        assertEquals( expected, rendered );
        assertFalse( rendered.contains( "Contracts this project cites" ) );
        assertFalse( rendered.contains( "Elsewhere in the wiki" ) );
    }

    @Test
    void rendersCitedUnderOwnHeading() {
        final BriefingItem member = new BriefingItem(
            "RollerMcp", "01RollerMcp", "Roller MCP", "", "cluster", true, "<member body>", null );
        final BriefingItem citedBody = new BriefingItem(
            "TelemetryContract", "01TelemetryContract", "Telemetry Contract", "Contract.",
            "cited", true, "<contract body>", "simple-agility" );
        final BriefingItem citedPointer = new BriefingItem(
            "CommerceDataFlow", "01CommerceDataFlow", "Commerce Data Flow", "Data flow.",
            "cited", false, null, "simple-agility" );
        final BriefingItem memberPointer = new BriefingItem(
            "RollerSpec", "01RollerSpec", "Roller Spec", "The spec.", "cluster", false, null, null );
        final ContextBriefing briefing = new ContextBriefing(
            null, List.of(), BundleCoverage.empty(),
            List.of( member, citedBody, citedPointer, memberPointer ), List.of(), 4000, 100 );

        final String expected = """
            # Wiki context briefing
            _Coverage: unknown — 0 sections across 0 pages. Deepen with `assemble_bundle("<question>")`; fetch full pages with `read_pages`._

            ## Standing context

            ### Roller MCP (`RollerMcp`)

            <member body>

            ## Contracts this project cites

            ### Telemetry Contract (`TelemetryContract`)

            <contract body>

            - **Commerce Data Flow** (`CommerceDataFlow`) — Data flow.

            ## Available on request

            - **Roller Spec** (`RollerSpec`) — The spec.
            """;

        assertEquals( expected, MarkdownBriefingRenderer.render( briefing ) );
    }

    @Test
    void rendersCitedPointersWithoutBodiesUnderTheSameHeading() {
        final BriefingItem citedPointer = new BriefingItem(
            "CommerceDataFlow", "01CommerceDataFlow", "Commerce Data Flow", "",
            "cited", false, null, "simple-agility" );
        final ContextBriefing briefing = new ContextBriefing(
            null, List.of(), BundleCoverage.empty(), List.of( citedPointer ), List.of(), 4000, 0 );

        final String expected = """
            # Wiki context briefing
            _Coverage: unknown — 0 sections across 0 pages. Deepen with `assemble_bundle("<question>")`; fetch full pages with `read_pages`._

            ## Contracts this project cites

            - **Commerce Data Flow** (`CommerceDataFlow`)
            """;

        assertEquals( expected, MarkdownBriefingRenderer.render( briefing ) );
    }

    @Test
    void rendersElsewhereGroupedByCluster() {
        final BriefingItem first = elsewhere( "CommerceDataFlow", "01CommerceDataFlow", "Setup", "simple-agility" );
        final BriefingItem second = elsewhere( "Phase7Plan", "01Phase7Plan", "Plan › Risks", "stockroom" );
        final BriefingItem third = elsewhere( "Q3Goals", "01Q3Goals", "Goals", "simple-agility" );
        final BriefingItem unclustered = elsewhere( "Rogue", "01Rogue", "Loose", null );
        final BriefingItem bare = elsewhere( "NoHeading", null, "", "stockroom" );
        final ContextBriefing briefing = new ContextBriefing(
            "q", List.of(), BundleCoverage.empty(),
            List.of( first, second, third, unclustered, bare ), List.of(), 4000, 0 );

        final String expected = """
            # Wiki context briefing
            _Coverage: unknown — 0 sections across 0 pages. Deepen with `assemble_bundle("<question>")`; fetch full pages with `read_pages`. 5 further sections from other projects are listed under "Elsewhere in the wiki"._

            ## Elsewhere in the wiki

            - **simple-agility**
              - CommerceDataFlow › Setup (`01CommerceDataFlow`)
              - Q3Goals › Goals (`01Q3Goals`)
            - **stockroom**
              - Phase7Plan › Plan › Risks (`01Phase7Plan`)
              - NoHeading
            - **(unclustered)**
              - Rogue › Loose (`01Rogue`)
            """;

        assertEquals( expected, MarkdownBriefingRenderer.render( briefing ) );
    }

    @Test
    void rendersEveryTierInOrder() {
        final BundleSection section = new BundleSection( "01A", "A", List.of( "H" ), "<text>", 0.9,
            new CitationHandle( "01A", 3, List.of( "H" ), "<text>", "sha" ) );
        final ContextBriefing briefing = new ContextBriefing(
            "q", List.of( section ), new BundleCoverage( 1, 1, 0.9, BundleCoverage.PARTIAL ),
            List.of(
                new BriefingItem( "P", "01P", "Pin", "", "pin", false, null, null ),
                elsewhere( "E", "01E", "Eh", "stockroom" ),
                new BriefingItem( "C", "01C", "Cited", "", "cited", true, "<cited>", "roller" ),
                new BriefingItem( "M", "01M", "Member", "", "cluster", true, "<member>", null ) ),
            List.of( "w" ), 4000, 10 );

        final String rendered = MarkdownBriefingRenderer.render( briefing );

        final List< String > headings = List.of( "## Task-relevant sections", "## Standing context",
            "## Contracts this project cites", "## Elsewhere in the wiki", "## Available on request",
            "> Briefing warnings: w" );
        int at = -1;
        for ( final String heading : headings ) {
            final int next = rendered.indexOf( heading );
            assertTrue( next > at, heading + " must follow the previous tier in: " + rendered );
            at = next;
        }
    }

    @Test
    void coverageLineMentionsElsewhereHits() {
        // The retrieval confidence is deliberately NOT rendered: it is a server-side figure computed
        // before the ACL gate, and the delivered coverage already carries the (recounted) confidence.
        final ContextBriefing briefing = new ContextBriefing(
            "q", List.of(), new BundleCoverage( 0, 0, 0.9, BundleCoverage.WEAK ),
            List.of( elsewhere( "A", "01A", "H", "stockroom" ), elsewhere( "B", "01B", "H", "stockroom" ),
                     elsewhere( "C", "01C", "H", "roller" ) ),
            List.of(), 4000, 0, new BundleCoverage( 9, 5, 0.9, BundleCoverage.STRONG ) );

        final String firstLine = MarkdownBriefingRenderer.render( briefing ).lines().skip( 1 ).findFirst().orElseThrow();

        assertEquals( "_Coverage: weak — 0 sections across 0 pages. Deepen with `assemble_bundle(\"<question>\")`; "
            + "fetch full pages with `read_pages`. 3 further sections from other projects are "
            + "listed under \"Elsewhere in the wiki\"._", firstLine );
        assertFalse( firstLine.contains( "strong" ), "no retrieval confidence in the rendered line: " + firstLine );
    }

    @Test
    void coverageLineUsesTheSingularForOneElsewhereHit() {
        final ContextBriefing briefing = new ContextBriefing(
            "q", List.of(), new BundleCoverage( 0, 0, 0.9, BundleCoverage.WEAK ),
            List.of( elsewhere( "A", "01A", "H", "stockroom" ) ), List.of(), 4000, 0 );

        final String firstLine = MarkdownBriefingRenderer.render( briefing ).lines().skip( 1 ).findFirst().orElseThrow();

        assertEquals( "_Coverage: weak — 0 sections across 0 pages. Deepen with `assemble_bundle(\"<question>\")`; "
            + "fetch full pages with `read_pages`. 1 further section from another project is "
            + "listed under \"Elsewhere in the wiki\"._", firstLine );
    }

    @Test
    void coverageLineIsUnchangedWithoutElsewhereHits() {
        final ContextBriefing briefing = new ContextBriefing(
            "q", List.of(), new BundleCoverage( 0, 0, 0.9, BundleCoverage.WEAK ),
            List.of( new BriefingItem( "P", "01P", "Pin", "", "pin", true, "<body>" ) ),
            List.of(), 4000, 0, new BundleCoverage( 9, 5, 0.9, BundleCoverage.STRONG ) );

        final String firstLine = MarkdownBriefingRenderer.render( briefing ).lines().skip( 1 ).findFirst().orElseThrow();

        assertEquals( "_Coverage: weak — 0 sections across 0 pages. Deepen with `assemble_bundle(\"<question>\")`; "
            + "fetch full pages with `read_pages`._", firstLine );
    }

    private static BriefingItem elsewhere( final String slug, final String canonicalId,
                                           final String headingPath, final String cluster ) {
        return new BriefingItem( slug, canonicalId, slug, headingPath, "elsewhere", false, null, cluster );
    }

    @Test
    void rendersEmptyBriefing() {
        final ContextBriefing briefing = new ContextBriefing(
            null, List.of(), BundleCoverage.empty(), List.of(), List.of(), 4000, 0 );

        final String expected = """
            # Wiki context briefing
            _Coverage: unknown — 0 sections across 0 pages. Deepen with `assemble_bundle("<question>")`; fetch full pages with `read_pages`._
            """;

        assertEquals( expected, MarkdownBriefingRenderer.render( briefing ) );
    }

    @Test
    void renderFittedLeavesAWithinBudgetBriefingByteIdentical() {
        final ContextBriefing briefing = new ContextBriefing( "q", List.of(), BundleCoverage.empty(),
            List.of( new BriefingItem( "Q3Goals", "q3-goals", "Q3 Goals", "Summary.", "pin", false, null ) ),
            List.of(), 4000, 10 );
        assertEquals( MarkdownBriefingRenderer.render( briefing ), MarkdownBriefingRenderer.renderFitted( briefing ) );
    }

    @Test
    void renderFittedDropsPointersThatBlowTheBudget() {
        final List< BriefingItem > items = new java.util.ArrayList<>();
        for ( int i = 0; i < 40; i++ ) {
            items.add( new BriefingItem( "Ptr" + i, "p" + i, "Pointer " + i, "Summary " + i + ".", "pin", false, null ) );
        }
        final ContextBriefing briefing = new ContextBriefing( "q", List.of(), BundleCoverage.empty(), items,
            List.of(), 150, 0 );
        final String md = MarkdownBriefingRenderer.renderFitted( briefing );
        assertTrue( com.wikantik.util.TokenEstimator.estimate( md ) <= 150 );
        assertTrue( md.contains( "briefing trimmed to fit budget" ) );
        assertFalse( md.contains( "Ptr39" ) );
    }

    @Test
    void nearestMatchesAreLinksUnderTheirOwnHeading() {
        final String md = MarkdownBriefingRenderer.render( new ContextBriefing( "q", List.of(),
            new BundleCoverage( 0, 0, 0.31, BundleCoverage.WEAK ),
            List.of( new BriefingItem( "HostDocker2", "01X", "HostDocker2", "Host › Ports", "nearest", false, null ) ),
            List.of(), 4000, 0 ) );
        assertTrue( md.contains( "\n## Nearest matches\n" ), md );
        assertTrue( md.contains( "- `HostDocker2` › Host › Ports\n" ), md );
        assertFalse( md.contains( "Available on request" ), md );
    }
}
