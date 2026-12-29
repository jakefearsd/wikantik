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
package com.wikantik.knowledge.bundle;

import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleOptions;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.knowledge.*;
import com.wikantik.knowledge.chunking.ContentChunkRepository.MentionableChunk;
import com.wikantik.livevalues.StubLiveValues;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class DefaultBundleAssemblyServiceTest {

    private static RetrievedChunk ch( String head, String text, double s ) {
        return new RetrievedChunk( List.of( head ), text, s, List.of() );
    }

    @Test
    void assembles_dedups_cites_and_caps_topN() {
        final RetrievedPage page = new RetrievedPage( "DeployGuide", "/wiki/DeployGuide", 1.0, "", "ops",
            List.of(), List.of( ch("Setup","setup",0.9), ch("Usage","usage",0.7) ), List.of(), "a", null, false );
        final ContextRetrievalService retrieval = new StubRetrieval(
            new RetrievalResult( "deploy", List.of( page ), 1 ) );
        final SectionReranker identity = ( q, secs ) -> secs;             // keep dense order
        final Function<String,Optional<String>> canon = slug -> Optional.of( "01DEP" );
        final Function<String,Integer> version = slug -> 7;

        final ContextBundle b = new DefaultBundleAssemblyService( retrieval, identity, canon, version, 3, 1 )
            .assemble( "deploy" );

        assertEquals( "deploy", b.query() );
        assertFalse( b.sections().isEmpty() );
        final var top = b.sections().get( 0 );
        assertEquals( "01DEP", top.canonicalId() );
        assertEquals( 7, top.citation().version() );
        assertEquals( top.text(), top.citation().span() );
        assertFalse( top.citation().spanSha256().isBlank() );
        // dedup: no two sections share (slug, headingPath)
        assertEquals( b.sections().stream().map( s -> s.slug()+s.headingPath() ).distinct().count(),
                      b.sections().size() );
    }

    @Test
    void skipsSectionWhenCanonicalIdMissing() {
        // canonicalIdOf returns empty → the section is un-citable and must be dropped, not emitted.
        final SectionCandidateSource source = q -> SectionCandidates.of(
            List.of( new CandidateSection( "PageA", List.of( "H" ), "a", 0.9 ) ), -1.0 );
        final ContextBundle b = new DefaultBundleAssemblyService(
            source, ( q, s ) -> s, slug -> Optional.empty(), slug -> 1, 5 ).assemble( "q" );
        assertTrue( b.sections().isEmpty(), "section without a canonical_id is skipped" );
    }

    @Test
    void capsAtMaxSections() {
        // 3 pages x 2 distinct sections = 6 citable candidates; maxSections=3 must break after the third.
        final List< CandidateSection > six = new ArrayList<>();
        for ( int p = 0; p < 3; p++ ) {
            for ( int s = 0; s < 2; s++ ) {
                six.add( new CandidateSection( "Page" + p, List.of( "H" + s ), "t" + p + s, 1.0 - 0.01 * ( p * 2 + s ) ) );
            }
        }
        final SectionCandidateSource source = q -> SectionCandidates.of( six, -1.0 );
        final ContextBundle b = new DefaultBundleAssemblyService(
            source, ( q, s ) -> s, slug -> Optional.of( "c-" + slug ), slug -> 1, 3 ).assemble( "q" );
        assertEquals( 3, b.sections().size(), "output capped at maxSections" );
    }

    @Test
    void assembleWithOptionsMaxSectionsOverridesCap() {
        // 30 distinct citable candidates; the service is built with maxSections = 12.
        final List< CandidateSection > thirty = new ArrayList<>();
        for ( int i = 0; i < 30; i++ ) {
            thirty.add( new CandidateSection( "Page" + i, List.of( "H" ), "t" + i, 1.0 - 0.01 * i ) );
        }
        final SectionCandidateSource source = q -> SectionCandidates.of( thirty, -1.0 );
        final DefaultBundleAssemblyService svc = new DefaultBundleAssemblyService(
            source, ( q, s ) -> s, slug -> Optional.of( "c-" + slug ), slug -> 1, 12 );

        assertEquals( 30, svc.assemble( "q", new BundleOptions( null, 36 ) ).sections().size(),
            "a non-null maxSections replaces the configured cap" );
        assertEquals( 12, svc.assemble( "q" ).sections().size(), "assemble(q) keeps the configured cap" );
        assertEquals( 12, svc.assemble( "q", BundleOptions.defaults() ).sections().size(),
            "null maxSections leaves the configured cap in force" );
        assertEquals( 5, svc.assemble( "q", new BundleOptions( null, 5 ) ).sections().size(),
            "the override may also lower the cap" );
    }

    /** Helper matching the shape used elsewhere in this test class. */
    private static CandidateSection candidate( final String slug, final String text ) {
        return new CandidateSection( slug, List.of( "H" ), text, 1.0 );
    }

    @Test
    void sectionsCarryTheirSectionLink_resolvingEachKeptPageOnce() {
        final SectionCandidateSource source = q -> SectionCandidates.of( List.of(
            new CandidateSection( "PageA", List.of( "One" ), "a1", 0.9 ),
            new CandidateSection( "PageC", List.of( "Gone" ), "c1", 0.85 ),   // no canonical_id: dropped
            new CandidateSection( "PageA", List.of( "Two" ), "a2", 0.8 ),
            new CandidateSection( "PageB", List.of( "Three" ), "b3", 0.7 ) ), -1.0 );
        final List< String > pagesResolved = new ArrayList<>();
        final CitationResolvers resolvers = new CitationResolvers(
            slug -> "PageC".equals( slug ) ? Optional.empty() : Optional.of( "c-" + slug ), slug -> 1,
            slug -> {
                pagesResolved.add( slug );
                return path -> "/wiki/" + slug + "#" + path.get( 0 ).toLowerCase();
            } );

        final ContextBundle b = new DefaultBundleAssemblyService(
            new RetrievalRouting( Map.of( RetrievalMode.HYBRID, source ), RetrievalMode.HYBRID ), ( q, s ) -> s,
            resolvers, 12, BundleCoverageCalculator.defaults(), KneeCutoff.disabled() )
            .assemble( "q" );

        assertEquals( List.of( "/wiki/PageA#one", "/wiki/PageA#two", "/wiki/PageB#three" ),
            b.sections().stream().map( BundleSection::url ).toList() );
        assertEquals( List.of( "PageA", "PageB" ), pagesResolved,
            "links are resolved once per page, and only for pages whose sections are kept" );
    }

    @Test
    void sectionLinkIsAbsentWithoutALinkResolver() {
        final SectionCandidateSource source = q -> SectionCandidates.of( List.of( candidate( "PageA", "a" ) ), -1.0 );
        final ContextBundle b = new DefaultBundleAssemblyService(
            source, ( q, s ) -> s, slug -> Optional.of( "c-" + slug ), slug -> 1, 5 ).assemble( "q" );
        assertNull( b.sections().get( 0 ).url() );
    }

    @Test
    void assemble_selects_source_by_mode_and_degrades_to_default_when_missing() {
        final SectionCandidateSource denseSrc   = q -> SectionCandidates.of( List.of( candidate( "DensePage", "d" ) ), -1.0 );
        final SectionCandidateSource lexicalSrc = q -> SectionCandidates.of( List.of( candidate( "LexPage", "l" ) ), -1.0 );
        final java.util.Map< RetrievalMode, SectionCandidateSource > sources =
            java.util.Map.of( RetrievalMode.HYBRID, denseSrc, RetrievalMode.LEXICAL, lexicalSrc );
        final DefaultBundleAssemblyService svc = new DefaultBundleAssemblyService(
            sources, RetrievalMode.HYBRID, (q, s) -> s, slug -> Optional.of( slug ),
            slug -> 0, 12, BundleCoverageCalculator.defaults() );

        // explicit mode routes to its source
        assertEquals( "LexPage", svc.assemble( "x", RetrievalMode.LEXICAL ).sections().get( 0 ).slug() );
        // DENSE has no source → degrade to default (HYBRID) source
        assertEquals( "DensePage", svc.assemble( "x", RetrievalMode.DENSE ).sections().get( 0 ).slug() );
        // no-mode call uses default
        assertEquals( "DensePage", svc.assemble( "x" ).sections().get( 0 ).slug() );
    }

    @Test
    void mapCtor_defaultModeAbsent_throwsNullPointer() {
        // defaultMode not in sources → fail fast rather than NPE at first assemble() call
        final java.util.Map< RetrievalMode, SectionCandidateSource > empty = java.util.Map.of();
        assertThrows( NullPointerException.class, () ->
            new DefaultBundleAssemblyService( empty, RetrievalMode.HYBRID, (q, s) -> s,
                slug -> Optional.empty(), slug -> 0, 5, BundleCoverageCalculator.defaults() ) );
    }

    @Test
    void assemblePopulatesCoverageFromSourceTopSimilarity() {
        // Source stub returns 3 sections with topSimilarity 0.7 (>= strong threshold).
        final SectionCandidateSource src = q -> SectionCandidates.of( List.of(
                new CandidateSection( "Pa", List.of( "H1" ), "t1", 0.9 ),
                new CandidateSection( "Pb", List.of( "H2" ), "t2", 0.8 ),
                new CandidateSection( "Pc", List.of( "H3" ), "t3", 0.7 ) ), 0.7 );
        final DefaultBundleAssemblyService svc = new DefaultBundleAssemblyService(
                src, ( q, s ) -> s, slug -> java.util.Optional.of( slug ), slug -> 1, 12,
                BundleCoverageCalculator.defaults() );

        final ContextBundle b = svc.assemble( "q" );
        assertEquals( 3, b.coverage().sectionCount() );
        assertEquals( 0.7, b.coverage().topSimilarity(), 1e-9 );
        assertEquals( BundleCoverage.STRONG, b.coverage().confidence() );
    }

    /** A source whose candidates all pool chunk 0 as their anchor and whose stored section is {@code stored( slug )}. */
    private static final class ExpandingSource implements SectionCandidateSource {
        private final List< CandidateSection > sections;
        private final Function< String, List< MentionableChunk > > stored;
        final List< String > lookups = new ArrayList<>();

        ExpandingSource( final List< CandidateSection > sections, final Function< String, List< MentionableChunk > > stored ) {
            this.sections = sections;
            this.stored = stored;
        }

        @Override
        public SectionCandidates candidates( final String query ) {
            final Map< SectionKey, List< Integer > > pooled = new java.util.HashMap<>();
            for ( final CandidateSection cs : sections ) {
                pooled.put( new SectionKey( cs.slug(), cs.headingPath() ), List.of( 0 ) );
            }
            return SectionCandidates.of( sections, -1.0, false, pooled );
        }

        @Override
        public List< MentionableChunk > sectionChunks( final String slug, final List< String > headingPath ) {
            lookups.add( slug );
            return stored.apply( slug );
        }
    }

    private static MentionableChunk stored( final String slug, final int index, final String text ) {
        return new MentionableChunk( UUID.randomUUID(), slug, index, List.of( "H" ), text );
    }

    private static DefaultBundleAssemblyService expandingService( final SectionCandidateSource source, final int max,
                                                                  final java.util.function.Supplier< com.wikantik.api.livevalues.LiveValues > lv ) {
        return new DefaultBundleAssemblyService(
            new RetrievalRouting( Map.of( RetrievalMode.HYBRID, source ), RetrievalMode.HYBRID ), ( q, s ) -> s,
            new CitationResolvers( slug -> Optional.of( "c-" + slug ), slug -> 1 ), max, BundleCoverageCalculator.defaults(),
            new BundleOutputShaping( KneeCutoff.disabled(), new SectionExpansion( true, 400 ) ), lv );
    }

    @Test
    void expandedSectionIsServedAndHashedAsStoredText() {
        final String raw0 = "We hold " + StubLiveValues.TOKEN + " articles.";
        final String raw1 = "Second half of the section.";
        final ExpandingSource source = new ExpandingSource(
            List.of( new CandidateSection( "Sizes", List.of( "H" ), raw0, 0.9 ) ),
            slug -> List.of( stored( slug, 0, raw0 ), stored( slug, 1, raw1 ) ) );
        final StubLiveValues stub = new StubLiveValues();

        final BundleSection s = expandingService( source, 12, () -> stub ).assemble( "q" ).sections().get( 0 );

        final String rawWhole = raw0 + "\n\n" + raw1;
        assertEquals( "We hold " + StubLiveValues.VALUE + " articles.\n\n" + raw1, s.text() );
        assertEquals( DefaultBundleAssemblyService.sha256( rawWhole ), s.citation().spanSha256() );
        assertEquals( s.text(), s.citation().span() );
    }

    /** Twenty sections, each stored as two chunks of which the first matched. */
    private static ExpandingSource twentySplitSections() {
        final List< CandidateSection > twenty = new ArrayList<>();
        for ( int i = 0; i < 20; i++ ) {
            twenty.add( new CandidateSection( "P" + i, List.of( "H" ), "t" + i, 1.0 - i * 0.01 ) );
        }
        return new ExpandingSource( twenty,
            slug -> List.of( stored( slug, 0, "t" + slug.substring( 1 ) ), stored( slug, 1, "rest" ) ) );
    }

    @Test
    void everyKeptSectionIsServedWholeInALargePoolToo() {
        final ContextBundle b = expandingService( twentySplitSections(), 12, () -> null )
            .assemble( "q", new BundleOptions( null, 20 ) );

        assertEquals( 20, b.sections().size() );
        assertTrue( b.sections().stream().allMatch( s -> s.text().endsWith( "\n\nrest" ) && Boolean.FALSE.equals( s.truncated() ) ),
            "a caller that filters a larger pool by cluster must not get fragments from its tail" );
    }

    @Test
    void aCallerCanAskForTheMatchedPassagesOnly() {
        final ExpandingSource source = twentySplitSections();

        final ContextBundle b = expandingService( source, 12, () -> null )
            .assemble( "q", new BundleOptions( null, 20, null, false ) );

        assertEquals( List.of(), source.lookups );
        assertEquals( "t0", b.sections().get( 0 ).text() );
        assertNull( b.sections().get( 0 ).truncated(), "completeness was not checked" );
    }

    @Test
    void aSourceThatRecordsNoChunksLeavesCompletenessUnknown() {
        final SectionCandidateSource pageGated = q -> SectionCandidates.of(
            List.of( new CandidateSection( "P", List.of( "H" ), "one line", 0.9 ) ), -1.0 );

        final BundleSection s = expandingService( pageGated, 12, () -> null ).assemble( "q" ).sections().get( 0 );

        assertEquals( "one line", s.text() );
        assertNull( s.truncated(), "a complete section must not be called truncated because nobody could look" );
    }

    @Test
    void aSectionLargerThanTheBudgetIsMarkedTruncated() {
        final String matched = "m".repeat( 100 );
        final ExpandingSource source = new ExpandingSource(
            List.of( new CandidateSection( "Big", List.of( "H" ), matched, 0.9 ) ),
            slug -> List.of( stored( slug, 0, matched ), stored( slug, 1, "x".repeat( 1600 ) ) ) );

        final BundleSection s = expandingService( source, 12, () -> null ).assemble( "q" ).sections().get( 0 );

        assertEquals( matched, s.text() );
        assertEquals( Boolean.TRUE, s.truncated() );
    }

    @Test
    void expansionFailureServesTheMatchedChunksAndStopsLookingUp() {
        final List< CandidateSection > five = new ArrayList<>();
        for ( int i = 0; i < 5; i++ ) {
            five.add( new CandidateSection( "P" + i, List.of( "H" ), "matched" + i, 0.9 - i * 0.01 ) );
        }
        final ExpandingSource source = new ExpandingSource( five, slug -> { throw new IllegalStateException( "db down" ); } );

        final ContextBundle b = expandingService( source, 12, () -> null ).assemble( "q" );

        assertEquals( 1, source.lookups.size(), "after a failed lookup the rest of the bundle is not looked up" );
        assertEquals( List.of( "matched0", "matched1", "matched2", "matched3", "matched4" ),
            b.sections().stream().map( BundleSection::text ).toList() );
        assertTrue( b.sections().stream().allMatch( s -> Boolean.TRUE.equals( s.truncated() ) ), "nothing says these are whole" );
    }

    private static DefaultBundleAssemblyService denseService( final double topSim, final double... scores ) {
        final List< CandidateSection > secs = new ArrayList<>();
        for ( int i = 0; i < scores.length; i++ ) {
            secs.add( new CandidateSection( "P" + i, List.of( "H" + i ), "t" + i, scores[ i ] ) );
        }
        final SectionCandidateSource src = q -> SectionCandidates.of( secs, topSim, true );
        return new DefaultBundleAssemblyService( Map.of( RetrievalMode.HYBRID, src ), RetrievalMode.HYBRID,
            ( q, s ) -> s, slug -> Optional.of( slug ), slug -> 1, 12,
            BundleCoverageCalculator.defaults(), KneeCutoff.disabled() );
    }

    @Test
    void topSimilarityIsTheBestReturnedSection() {
        final ContextBundle b = denseService( 0.75, 0.72, 0.60, 0.50 ).assemble( "q" );
        assertEquals( 0.72, b.coverage().topSimilarity(), 1e-9 );
    }

    @Test
    void orderIsUnchangedByTheScoreFix() {
        final ContextBundle b = denseService( 0.75, 0.40, 0.72, 0.60 ).assemble( "q" );
        assertEquals( List.of( "P0/H0", "P1/H1", "P2/H2" ),
            b.sections().stream().map( s -> s.slug() + "/" + s.headingPath().get( 0 ) ).toList() );
    }

    @Test
    void callerLimitedToOneSectionIsStrongAtDenseSimilarity() {
        final ContextBundle b = denseService( 0.80, 0.70, 0.60, 0.50 ).assemble( "q", new BundleOptions( null, 1 ) );
        assertEquals( 1, b.sections().size() );
        assertEquals( BundleCoverage.STRONG, b.coverage().confidence() );
    }

    @Test
    void singleSectionWithoutCallerLimitIsPartial() {
        final DefaultBundleAssemblyService svc = denseService( 0.80, 0.70 );
        assertEquals( BundleCoverage.PARTIAL, svc.assemble( "q", (BundleOptions) null ).coverage().confidence() );
        assertEquals( BundleCoverage.PARTIAL, svc.assemble( "q" ).coverage().confidence() );
    }

    @Test
    void knee_cutsThinResultsBelowMaxSections() {
        // 4 sections scored 0.90, 0.80, 0.20, 0.10 with a cliff after the 2nd; topSimilarity 0.90.
        // denseCosineScale=true (3-arg of) — this is the pure-dense path shape the knee is valid on.
        final SectionCandidateSource src = q -> SectionCandidates.of( List.of(
                new CandidateSection( "Pa", List.of( "H1" ), "t1", 0.90 ),
                new CandidateSection( "Pb", List.of( "H2" ), "t2", 0.80 ),
                new CandidateSection( "Pc", List.of( "H3" ), "t3", 0.20 ),
                new CandidateSection( "Pd", List.of( "H4" ), "t4", 0.10 ) ), 0.90, true );
        final Function< String, Optional< String > > canon = slug -> Optional.of( slug );
        final Function< String, Integer > version = slug -> 1;

        final DefaultBundleAssemblyService enabled = new DefaultBundleAssemblyService(
            java.util.Map.of( RetrievalMode.HYBRID, src ), RetrievalMode.HYBRID, ( q, s ) -> s,
            canon, version, 12, BundleCoverageCalculator.defaults(), KneeCutoff.of( true, 0.5 ) );
        assertEquals( 2, enabled.assemble( "q" ).sections().size(), "knee cuts below the retain line" );

        final DefaultBundleAssemblyService disabled = new DefaultBundleAssemblyService(
            java.util.Map.of( RetrievalMode.HYBRID, src ), RetrievalMode.HYBRID, ( q, s ) -> s,
            canon, version, 12, BundleCoverageCalculator.defaults(), KneeCutoff.disabled() );
        assertEquals( 4, disabled.assemble( "q" ).sections().size(), "disabled knee keeps all up to maxSections" );
    }

    @Test
    void knee_noOpsWhenCandidatesNotCosineScale() {
        // Same 4-section cliff shape as knee_cutsThinResultsBelowMaxSections, but denseCosineScale=false
        // (the default hybrid path shape, where denseScore is a rank proxy 1/(1+pos), not a cosine).
        // Even with the knee enabled, it must NOT fire — the scale mismatch would otherwise truncate
        // every hybrid-path query to a fixed 2-4 sections unrelated to any real elbow.
        final SectionCandidateSource src = q -> SectionCandidates.of( List.of(
                new CandidateSection( "Pa", List.of( "H1" ), "t1", 0.90 ),
                new CandidateSection( "Pb", List.of( "H2" ), "t2", 0.80 ),
                new CandidateSection( "Pc", List.of( "H3" ), "t3", 0.20 ),
                new CandidateSection( "Pd", List.of( "H4" ), "t4", 0.10 ) ), 0.90, false );
        final Function< String, Optional< String > > canon = slug -> Optional.of( slug );
        final Function< String, Integer > version = slug -> 1;

        final DefaultBundleAssemblyService svc = new DefaultBundleAssemblyService(
            java.util.Map.of( RetrievalMode.HYBRID, src ), RetrievalMode.HYBRID, ( q, s ) -> s,
            canon, version, 12, BundleCoverageCalculator.defaults(), KneeCutoff.of( true, 0.5 ) );
        assertEquals( 4, svc.assemble( "q" ).sections().size(),
            "knee must no-op (keep all up to maxSections) when candidates aren't cosine-scale" );
    }

    private static BundleSection sec( final String slug, final double score ) {
        return new BundleSection( "c-" + slug, slug, List.of( "H" ), "t", score, null );
    }

    private static DefaultBundleAssemblyService coverageSvc() {
        return new DefaultBundleAssemblyService( q -> SectionCandidates.of( List.of(), -1.0 ), ( q, s ) -> s,
            slug -> Optional.of( slug ), slug -> 1, 5 );
    }

    @Test
    void coverageFor_rescoresFromKeptSections_strongOriginalDowngradesToPartial() {
        final BundleCoverage original = new BundleCoverage( 6, 6, 0.589, BundleCoverage.STRONG );
        final BundleCoverage c = coverageSvc().coverageFor( original,
            List.of( sec( "A", 0.545 ), sec( "B", 0.50 ), sec( "C", 0.45 ) ) );
        assertEquals( 0.545, c.topSimilarity(), 1e-9 );
        assertEquals( BundleCoverage.PARTIAL, c.confidence() );
        assertEquals( 3, c.sectionCount() );
    }

    @Test
    void coverageFor_unknownOriginalStaysUnknown() {
        final BundleCoverage original = new BundleCoverage( 3, 3, -1.0, BundleCoverage.UNKNOWN );
        final BundleCoverage c = coverageSvc().coverageFor( original, List.of( sec( "A", 0.0 ), sec( "B", 0.0 ) ) );
        assertEquals( -1.0, c.topSimilarity(), 1e-9 );
        assertEquals( BundleCoverage.UNKNOWN, c.confidence() );
    }

    @Test
    void coverageFor_requestedMaxMakesASmallBundleStrong() {
        final BundleCoverage original = new BundleCoverage( 1, 1, 0.7, BundleCoverage.STRONG );
        final List< BundleSection > one = List.of( sec( "A", 0.7 ) );
        assertEquals( BundleCoverage.STRONG, coverageSvc().coverageFor( original, one, 1 ).confidence() );
        assertEquals( BundleCoverage.PARTIAL, coverageSvc().coverageFor( original, one, 12 ).confidence() );
        final BundleCoverage unknown = new BundleCoverage( 1, 1, -1.0, BundleCoverage.UNKNOWN );
        assertEquals( BundleCoverage.UNKNOWN, coverageSvc().coverageFor( unknown, one, 1 ).confidence() );
    }

    @Test
    void coverageFor_emptyKeptListIsWeak() {
        final BundleCoverage original = new BundleCoverage( 3, 3, 0.7, BundleCoverage.STRONG );
        assertEquals( BundleCoverage.WEAK, coverageSvc().coverageFor( original, List.of() ).confidence() );
    }

    private record StubRetrieval( RetrievalResult fixed ) implements ContextRetrievalService {
        public RetrievalResult retrieve( ContextQuery q ) { return fixed; }
        public RetrievedPage getPage( String n ) { return null; }
        public PageList listPages( PageListFilter f, java.util.function.Predicate<String> viewable ) { return null; }
        public List<MetadataValue> listMetadataValues( String field, java.util.function.Predicate<String> viewable ) { return List.of(); }
    }

    /** A source that records which entry point the service used and the filter it was handed. */
    private static final class FilterRecordingSource implements SectionCandidateSource {
        final List< String > calls = new ArrayList<>();
        java.util.function.Predicate< String > seen;

        @Override
        public SectionCandidates candidates( final String query ) {
            calls.add( "plain" );
            return SectionCandidates.of( List.of( candidate( "Keep", "t" ) ), -1.0 );
        }

        @Override
        public SectionCandidates candidates( final String query, final java.util.function.Predicate< String > filter ) {
            calls.add( "filtered" );
            seen = filter;
            return SectionCandidates.of( List.of( candidate( "Keep", "t" ) ), -1.0 );
        }
    }

    private static DefaultBundleAssemblyService serviceOver( final SectionCandidateSource source ) {
        return new DefaultBundleAssemblyService( source, ( q, s ) -> s, slug -> Optional.of( "c-" + slug ), slug -> 1, 12 );
    }

    @Test
    void pageFilterReachesTheSource() {
        final FilterRecordingSource source = new FilterRecordingSource();
        final java.util.function.Predicate< String > filter = "Keep"::equals;

        serviceOver( source ).assemble( "q", new BundleOptions( null, null, filter ) );
        assertEquals( List.of( "filtered" ), source.calls );
        assertSame( filter, source.seen );

        source.calls.clear();
        serviceOver( source ).assemble( "q", new BundleOptions( null, 5 ) );
        serviceOver( source ).assemble( "q", BundleOptions.defaults() );
        serviceOver( source ).assemble( "q" );
        assertEquals( List.of( "plain", "plain", "plain" ), source.calls, "no filter calls candidates( query ) as before" );
    }

    @Test
    void defaultSourceFilterPostFiltersBySlug() {
        final SectionKey bKey = new SectionKey( "B", List.of( "H" ) );
        final SectionKey aKey = new SectionKey( "A", List.of( "H" ) );
        final SectionCandidateSource source = q -> SectionCandidates.of(
            List.of( candidate( "A", "ta" ), candidate( "B", "tb" ), candidate( "C", "tc" ) ), 0.7, true,
            Map.of( aKey, List.of( 0 ), bKey, List.of( 1 ) ) );

        final SectionCandidates filtered = source.candidates( "q", slug -> !"B".equals( slug ) );

        assertEquals( List.of( "A", "C" ), filtered.sections().stream().map( CandidateSection::slug ).toList() );
        assertEquals( 0.7, filtered.topSimilarity(), 1e-9 );
        assertTrue( filtered.denseCosineScale() );
        assertEquals( Map.of( aKey, List.of( 0 ) ), filtered.pooledChunkIndexes(), "pooled entries of dropped sections go" );
        assertEquals( source.candidates( "q" ), source.candidates( "q", null ) );

        final List< String > served = serviceOver( source ).assemble( "q",
            new BundleOptions( null, null, slug -> "C".equals( slug ) ) ).sections().stream().map( BundleSection::slug ).toList();
        assertEquals( List.of( "C" ), served );
    }

    @Test
    void zeroTopSimilarityIsWeakAndMinusOneIsUnknown() {
        final List< CandidateSection > one = List.of( new CandidateSection( "P0", List.of( "H" ), "t", 0.0 ) );
        final DefaultBundleAssemblyService inScopeNoDense = new DefaultBundleAssemblyService(
            Map.of( RetrievalMode.HYBRID, ( SectionCandidateSource ) q -> SectionCandidates.of( one, 0.0, true ) ),
            RetrievalMode.HYBRID, ( q, sec ) -> sec, slug -> Optional.of( slug ), slug -> 1, 12,
            BundleCoverageCalculator.defaults(), KneeCutoff.disabled() );
        assertEquals( BundleCoverage.WEAK, inScopeNoDense.assemble( "q" ).coverage().confidence() );
        final DefaultBundleAssemblyService unavailable = new DefaultBundleAssemblyService(
            Map.of( RetrievalMode.HYBRID, ( SectionCandidateSource ) q -> SectionCandidates.of( one, -1.0, true ) ),
            RetrievalMode.HYBRID, ( q, sec ) -> sec, slug -> Optional.of( slug ), slug -> 1, 12,
            BundleCoverageCalculator.defaults(), KneeCutoff.disabled() );
        assertEquals( BundleCoverage.UNKNOWN, unavailable.assemble( "q" ).coverage().confidence() );
    }

    @Test
    void navDemotePageCapExpansionAndFilterCombine() {
        final List< CandidateSection > all = new ArrayList<>();
        for ( int p = 0; p < 5; p++ ) {
            for ( int h = 0; h < 4; h++ ) {
                final String head = h == 3 ? "References" : "Section " + h;
                all.add( new CandidateSection( "P" + p, List.of( head ), "text " + p + "-" + h, 1.0 - ( p * 4 + h ) * 0.01 ) );
            }
        }
        final ExpandingSource source = new ExpandingSource( all, slug -> List.of( stored( slug, 0, "stored " + slug ) ) );
        final java.util.Properties props = new java.util.Properties();
        props.setProperty( "wikantik.bundle.rerank.chain", "nav-demote,page-cap" );
        final DefaultBundleAssemblyService svc = new DefaultBundleAssemblyService(
            new RetrievalRouting( Map.of( RetrievalMode.HYBRID, source ), RetrievalMode.HYBRID ),
            BundleRerankers.rerankerFor( props ),
            new CitationResolvers( slug -> Optional.of( "c-" + slug ), slug -> 1 ), 30, BundleCoverageCalculator.defaults(),
            new BundleOutputShaping( KneeCutoff.disabled(), new SectionExpansion( true, 400 ) ), () -> null );

        final List< BundleSection > out = svc.assemble( "q", new BundleOptions( null, null, slug -> !"P4".equals( slug ) ) ).sections();

        assertEquals( 16, out.size(), "nothing in scope is dropped by the rerank stages" );
        assertTrue( out.stream().noneMatch( s -> "P4".equals( s.slug() ) ), "the filter holds on every returned section" );
        assertEquals( 16, out.stream().map( s -> s.slug() + "|" + s.headingPath() ).distinct().count(), "no duplicates" );
        assertEquals( 16, source.lookups.size(), "one chunk lookup per returned section" );
    }
}
