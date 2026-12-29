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
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BriefingAclGateTest {

    private static BundleSection sec( final String slug, final String text ) {
        return new BundleSection( "01" + slug, slug, List.of( "H" ), text, 0.9,
            new CitationHandle( "01" + slug, 1, List.of( "H" ), text, "sha" ) );
    }

    private static BriefingItem item( final String slug, final String canonicalId, final boolean included ) {
        return new BriefingItem( slug, canonicalId, slug, "", "pin", included, included ? "body" : null );
    }

    private static ContextBriefing briefing( final List< BundleSection > sections,
                                             final List< BriefingItem > items,
                                             final List< String > warnings ) {
        return new ContextBriefing( "prompt", sections,
            new BundleCoverage( sections.size(), sections.size(), 0.9, BundleCoverage.STRONG ),
            items, warnings, 4000, 100 );
    }

    @Test
    void dropsRestrictedSectionsAndItemsAndRecountsCoverage() {
        final ContextBriefing original = briefing(
            List.of( sec( "PublicPage", "public" ), sec( "SecretPage", "TOP SECRET" ) ),
            List.of( item( "PublicPage", "01PublicPage", true ), item( "SecretPage", "01SecretPage", true ) ),
            List.of() );
        final Predicate< String > canView = slug -> !"SecretPage".equals( slug );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(), canView );

        assertEquals( 1, gated.sections().size(), "restricted section dropped" );
        assertEquals( "PublicPage", gated.sections().get( 0 ).slug() );
        assertEquals( 1, gated.items().size(), "restricted item dropped" );
        assertEquals( 1, gated.coverage().sectionCount(), "coverage recounted over kept sections" );
        // STRONG thinned below the 3-section floor by the gate steps down to partial.
        assertEquals( BundleCoverage.PARTIAL, gated.coverage().confidence() );
        assertEquals( "prompt", gated.prompt() );
        assertEquals( 4000, gated.budgetTokens() );
        // usedTokens recomputed from kept content only: section "public" (6 chars→2) + item "body" (1) = 3.
        assertEquals( 3, gated.usedTokens(), "usedTokens recomputed over kept content, not carried over" );
    }

    @Test
    void retrievalCoverageIsRecountedByTheGate() {
        // The retrieval backend does not ACL-filter, so the raw retrieval counts include pages the caller
        // cannot view. The gate recounts them over the viewable sections exactly as it does `coverage`,
        // so nothing about unviewable pages (their number, or the confidence they inflated) survives.
        final BundleCoverage retrieved = new BundleCoverage( 6, 3, 0.9, BundleCoverage.STRONG );
        final ContextBriefing original = new ContextBriefing( "prompt",
            List.of( sec( "PublicPage", "public" ), sec( "SecretPage", "TOP SECRET" ) ),
            new BundleCoverage( 2, 2, 0.9, BundleCoverage.STRONG ),
            List.of(), List.of(), 4000, 100, retrieved );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(), slug -> !"SecretPage".equals( slug ) );

        assertEquals( 1, gated.coverage().sectionCount(), "delivered coverage is recounted over kept sections" );
        assertEquals( 1, gated.retrievalCoverage().sectionCount(), "and so is retrieval coverage: no raw count survives" );
        assertEquals( 1, gated.retrievalCoverage().distinctPageCount() );
        assertEquals( BundleCoverage.PARTIAL, gated.retrievalCoverage().confidence(),
            "a strong bundle thinned below the 3-section floor steps down, like `coverage`" );
        assertEquals( 0.9, gated.retrievalCoverage().topSimilarity(), 1e-9, "the retrieval-derived similarity is kept" );
    }

    // --------------------------------------------------- weak coverage

    private static ContextBriefing weak( final String prompt, final List< BundleSection > sections,
                                         final List< BriefingItem > items ) {
        return new ContextBriefing( prompt, sections,
            new BundleCoverage( sections.size(), sections.size(), 0.31, BundleCoverage.WEAK ), items, List.of(), 4000, 900 );
    }

    @Test
    void weakSectionsBecomeAtMostThreePointers() {
        final BriefingItem hub = new BriefingItem( "Hub", "01Hub", "Hub", "", "cluster", true, "body" );
        final ContextBriefing gated = BriefingAclGate.gate(
            weak( "prompt", List.of( sec( "A", "a" ), sec( "Secret", "s" ), sec( "A", "a2" ), sec( "Hub", "h" ), sec( "B", "b" ),
                sec( "C", "c" ), sec( "D", "d" ) ), List.of( hub ) ),
            List.of(), slug -> !"Secret".equals( slug ), ( cov, kept ) -> BundleCoverage.recount( cov, kept ) );

        assertTrue( gated.sections().isEmpty(), "text of sections that hardly match is not delivered" );
        assertEquals( BundleCoverage.WEAK, gated.coverage().confidence() );
        assertEquals( 0, gated.coverage().sectionCount() );
        assertEquals( List.of( "Hub", "A", "B", "C" ), gated.items().stream().map( BriefingItem::slug ).toList(),
            "one pointer per page, none for a page delivered whole or hidden" );
        final BriefingItem a = gated.items().get( 1 );
        assertEquals( "nearest", a.origin() );
        assertEquals( "H", a.summary(), "the heading path says where to look" );
        assertFalse( a.included() );
        assertEquals( 1, gated.usedTokens(), "only the hub's body is charged" );
    }

    @Test
    void aSectionThePromptNamesIsDeliveredHoweverWeak() {
        final ContextBriefing gated = BriefingAclGate.gate(
            weak( "check HostDocker2 ports", List.of( sec( "Other", "o" ), sec( "HostDocker2", "ports" ) ), List.of() ),
            List.of(), slug -> true );

        assertEquals( List.of( "HostDocker2" ), gated.sections().stream().map( BundleSection::slug ).toList() );
        assertEquals( BundleCoverage.PARTIAL, gated.coverage().confidence() );
        assertTrue( gated.items().isEmpty(), "an answer was found, so no pointers to near misses" );
    }

    @Test
    void sectionsOfUnknownCoverageAreDelivered() {
        final ContextBriefing original = new ContextBriefing( "prompt", List.of( sec( "A", "a" ) ),
            new BundleCoverage( 1, 1, -1.0, BundleCoverage.UNKNOWN ), List.of(), List.of(), 4000, 1 );
        assertEquals( 1, BriefingAclGate.gate( original, List.of(), slug -> true ).sections().size(),
            "keyword-only search says nothing about similarity" );
    }

    @Test
    void retrievalCoverageOfAFullyHiddenResultRevealsNothing() {
        final ContextBriefing original = new ContextBriefing( "prompt", List.of( sec( "SecretPage", "TOP SECRET" ) ),
            new BundleCoverage( 1, 1, 0.9, BundleCoverage.STRONG ), List.of(), List.of(), 4000, 100,
            new BundleCoverage( 12, 6, 0.9, BundleCoverage.STRONG ) );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(), slug -> false );

        assertEquals( 0, gated.retrievalCoverage().sectionCount() );
        assertEquals( 0, gated.retrievalCoverage().distinctPageCount() );
        assertEquals( BundleCoverage.WEAK, gated.retrievalCoverage().confidence() );
    }

    @Test
    void droppedPinBySlugGetsUnknownPinWarning() {
        final ContextBriefing original = briefing( List.of(),
            List.of( item( "SecretPage", "01SecretPage", true ) ), List.of() );
        final Predicate< String > canView = slug -> false;

        // The caller pinned "SecretPage" by slug; it existed but was ACL-dropped.
        final ContextBriefing gated = BriefingAclGate.gate( original, List.of( "SecretPage" ), canView );

        assertTrue( gated.items().isEmpty() );
        assertTrue( gated.warnings().contains( "unknown pin: SecretPage" ),
            "dropped-restricted pin must be indistinguishable from a nonexistent one: " + gated.warnings() );
    }

    @Test
    void droppedPinByCanonicalIdGetsUnknownPinWarning() {
        final ContextBriefing original = briefing( List.of(),
            List.of( item( "SecretPage", "01SECRET", true ) ), List.of() );
        final Predicate< String > canView = slug -> false;

        // The caller pinned by canonical id "01SECRET"; the matching item was ACL-dropped.
        final ContextBriefing gated = BriefingAclGate.gate( original, List.of( "01SECRET" ), canView );

        assertTrue( gated.warnings().contains( "unknown pin: 01SECRET" ),
            "canonical-id pin match must warn with the caller's input: " + gated.warnings() );
    }

    @Test
    void restrictedExistingAndNonexistentPinAreByteIdentical() {
        // Restricted-existing: item exists (charged tokens by the assembler) but caller can't view it.
        final ContextBriefing restricted = briefing( List.of(),
            List.of( item( "X", "01X", true ) ), List.of() );
        final ContextBriefing gatedRestricted =
            BriefingAclGate.gate( restricted, List.of( "X" ), slug -> false );

        // Nonexistent: no item at all.
        final ContextBriefing nonexistent = briefing( List.of(), List.of(), List.of() );
        final ContextBriefing gatedNonexistent =
            BriefingAclGate.gate( nonexistent, List.of( "X" ), slug -> true );

        assertEquals( gatedNonexistent.warnings(), gatedRestricted.warnings(),
            "restricted and nonexistent pins must yield identical warnings" );
        assertEquals( List.of( "unknown pin: X" ), gatedRestricted.warnings() );
        assertEquals( gatedNonexistent.usedTokens(), gatedRestricted.usedTokens(),
            "restricted pin must not leak its body size via usedTokens" );
        assertEquals( 0, gatedRestricted.usedTokens() );
    }

    @Test
    void duplicatePinWarnsExactlyOnce_restrictedAndNonexistentAlike() {
        final ContextBriefing restricted = briefing( List.of(),
            List.of( item( "X", "01X", true ) ), List.of() );
        final ContextBriefing gatedRestricted =
            BriefingAclGate.gate( restricted, List.of( "X", "X" ), slug -> false );
        assertEquals( 1, countUnknownPin( gatedRestricted, "X" ), "restricted duplicate warns once" );

        final ContextBriefing nonexistent = briefing( List.of(), List.of(), List.of() );
        final ContextBriefing gatedNonexistent =
            BriefingAclGate.gate( nonexistent, List.of( "X", "X" ), slug -> true );
        assertEquals( 1, countUnknownPin( gatedNonexistent, "X" ), "nonexistent duplicate warns once" );
    }

    @Test
    void warningsFollowRequestOrder_notRestrictedStatus() {
        // Restricted item present but not viewable; the other pin is nonexistent.
        final ContextBriefing a = briefing( List.of(),
            List.of( item( "Restricted", "01R", true ) ), List.of() );
        final ContextBriefing gatedA = BriefingAclGate.gate( a,
            List.of( "Restricted", "Nonexistent" ), slug -> false );
        assertEquals( List.of( "unknown pin: Restricted", "unknown pin: Nonexistent" ),
            gatedA.warnings() );

        final ContextBriefing b = briefing( List.of(),
            List.of( item( "Restricted", "01R", true ) ), List.of() );
        final ContextBriefing gatedB = BriefingAclGate.gate( b,
            List.of( "Nonexistent2", "Restricted" ), slug -> false );
        assertEquals( List.of( "unknown pin: Nonexistent2", "unknown pin: Restricted" ),
            gatedB.warnings() );
    }

    @Test
    void usedTokensIsSumOverKeptContent() {
        final BundleSection s1 = sec( "S1", "12345678" );   // 8 chars → 2 tokens
        final BundleSection s2 = sec( "S2", "1234" );       // 4 chars → 1 token
        final BriefingItem included = new BriefingItem( "Inc", "01Inc", "Inc", "", "pin", true,
            "123456789012" );                               // 12 chars → 3 tokens
        final BriefingItem pointer = new BriefingItem( "Ptr", "01Ptr", "Ptr", "", "cluster", false, null );
        final ContextBriefing original = briefing( List.of( s1, s2 ),
            List.of( included, pointer ), List.of() );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(), slug -> true );

        assertEquals( 6, gated.usedTokens(), "2 + 1 sections + 3 included body + 0 pointer" );
    }

    @Test
    void gate_dropsRestrictedCitedAndElsewhereItems() {
        // A restricted page can reach a briefing as a cited body, a cited pointer or an elsewhere pointer.
        // Each carries a title, cluster and (for elsewhere) heading path that would leak its existence.
        final BriefingItem pin = new BriefingItem( "PublicPin", "01PublicPin", "Public Pin", "", "pin", true, "body" );
        final BriefingItem citedPublic = new BriefingItem( "PublicContract", "01PublicContract",
            "Public Contract", "", "cited", true, "abcdefgh", "simple-agility" );
        final BriefingItem citedSecretBody = new BriefingItem( "SecretContract", "01SecretContract",
            "Secret Contract Title", "", "cited", true, "x".repeat( 400 ), "secret-cluster" );
        final BriefingItem citedSecretPointer = new BriefingItem( "SecretPointer", "01SecretPointer",
            "Secret Pointer Title", "secret summary", "cited", false, null, "secret-cluster" );
        final BriefingItem elsewherePublic = new BriefingItem( "PublicElsewhere", "01PublicElsewhere",
            "PublicElsewhere", "Plan › Public", "elsewhere", false, null, "stockroom" );
        final BriefingItem elsewhereSecret = new BriefingItem( "SecretElsewhere", "01SecretElsewhere",
            "SecretElsewhere", "Hidden › Heading", "elsewhere", false, null, "secret-cluster" );
        final ContextBriefing original = briefing( List.of(),
            List.of( pin, citedPublic, citedSecretBody, citedSecretPointer, elsewherePublic, elsewhereSecret ),
            List.of() );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(),
            slug -> !slug.startsWith( "Secret" ) );

        assertEquals( List.of( "PublicPin", "PublicContract", "PublicElsewhere" ),
            gated.items().stream().map( BriefingItem::slug ).toList(),
            "restricted cited and elsewhere items are dropped like any other item" );
        final String rendered = MarkdownBriefingRenderer.render( gated );
        assertFalse( rendered.contains( "Secret" ), "no title or slug of a restricted page survives: " + rendered );
        assertFalse( rendered.contains( "secret" ), "no cluster or summary of a restricted page survives: " + rendered );
        assertFalse( rendered.contains( "Hidden" ), "no heading path of a restricted page survives: " + rendered );
        // "body" (1) + "abcdefgh" (2) = 3; the 400-char restricted cited body is not charged.
        assertEquals( 3, gated.usedTokens(), "usedTokens excludes dropped cited items" );
    }

    private static int countUnknownPin( final ContextBriefing b, final String pin ) {
        return (int) b.warnings().stream().filter( w -> w.equals( "unknown pin: " + pin ) ).count();
    }

    @Test
    void untouchedBriefingPassesThroughUnchanged() {
        final ContextBriefing original = briefing(
            List.of( sec( "A", "a" ), sec( "B", "b" ), sec( "C", "c" ) ),
            List.of( item( "A", "01A", true ) ),
            List.of( "pre-existing warning" ) );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of( "A" ), slug -> true );

        assertEquals( 3, gated.sections().size() );
        assertEquals( 1, gated.items().size() );
        assertEquals( List.of( "pre-existing warning" ), gated.warnings(),
            "no pin dropped → no new warning appended" );
        assertFalse( gated.warnings().contains( "unknown pin: A" ) );
        assertEquals( BundleCoverage.STRONG, gated.coverage().confidence() );
    }

    @Test
    void aHiddenSectionDoesNotLiftTheCoverageOfTheVisibleOnes() {
        final BundleSection hidden = new BundleSection( "01Hidden", "Hidden", List.of( "H" ), "h", 0.82,
            new CitationHandle( "01Hidden", 1, List.of( "H" ), "h", "sha" ) );
        final List< BundleSection > all = new java.util.ArrayList<>( List.of( hidden ) );
        for ( final String n : List.of( "A", "B", "C" ) ) {
            all.add( new BundleSection( "01" + n, n, List.of( "H" ), n, 0.54,
                new CitationHandle( "01" + n, 1, List.of( "H" ), n, "sha" ) ) );
        }
        final BundleCoverage strong = new BundleCoverage( 4, 4, 0.82, BundleCoverage.STRONG );
        final ContextBriefing original = new ContextBriefing( "prompt", all, strong, List.of(), List.of(), 4000, 100, strong );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(), slug -> !"Hidden".equals( slug ) );

        assertEquals( 0.54, gated.coverage().topSimilarity(), 1e-9 );
        assertEquals( BundleCoverage.PARTIAL, gated.coverage().confidence() );
        assertEquals( 0.54, gated.retrievalCoverage().topSimilarity(), 1e-9 );
    }

    @Test
    void aThinnedBriefingIsBandedByTheSuppliedRescoreNotTheDefaults() {
        final List< BundleSection > all = new java.util.ArrayList<>( List.of( sec( "Hidden", "h" ) ) );
        for ( final String n : List.of( "A", "B", "C" ) ) {
            all.add( new BundleSection( "01" + n, n, List.of( "H" ), n, 0.54,
                new CitationHandle( "01" + n, 1, List.of( "H" ), n, "sha" ) ) );
        }
        final BundleCoverage strong = new BundleCoverage( 4, 4, 0.9, BundleCoverage.STRONG );
        final ContextBriefing original = new ContextBriefing( "prompt", all, strong, List.of(), List.of(), 4000, 100, strong );
        // Configured partial threshold 0.6: a 0.54 top is weak here, though the defaults (0.53) would say partial.
        final java.util.function.BiFunction< BundleCoverage, List< BundleSection >, BundleCoverage > rescore =
            ( cov, kept ) -> new BundleCoverage( kept.size(), kept.size(), 0.54, 0.54 >= 0.6 ? BundleCoverage.PARTIAL : BundleCoverage.WEAK );

        final ContextBriefing gated = BriefingAclGate.gate( original, List.of(), slug -> !"Hidden".equals( slug ), rescore );

        assertEquals( BundleCoverage.WEAK, gated.coverage().confidence() );
        assertEquals( BundleCoverage.WEAK, gated.retrievalCoverage().confidence() );
    }
}
