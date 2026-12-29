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

import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleOptions;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.api.bundle.ContextBundle;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.livevalues.LiveValues;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** Orchestrates retrieve → per-page shortlist → rerank → dedup → top-N → cite (ADR-0001/0003/0005). */
public final class DefaultBundleAssemblyService implements BundleAssemblyService {

    private static final Logger LOG = LogManager.getLogger( DefaultBundleAssemblyService.class );

    private final Map< RetrievalMode, SectionCandidateSource > sources;
    private final RetrievalMode defaultMode;
    private final SectionReranker reranker;
    private final Function< String, Optional< String > > canonicalIdOf;  // slug -> canonical_id
    private final Function< String, Integer > versionOf;                  // slug -> page version
    private final Function< String, Function< List< String >, String > > sectionLinksOf; // slug -> (heading path -> url)
    private final int maxSections;
    private final BundleCoverageCalculator coverageCalc;
    private final KneeCutoff knee;
    private final SectionExpansion expansion;
    private final Supplier< LiveValues > liveValues;

    /**
     * Page-gated constructor: wraps hybrid retrieval +
     * per-page section shortlist in a {@link RetrievalSectionSource}.
     */
    public DefaultBundleAssemblyService( final ContextRetrievalService retrieval,
                                         final SectionReranker reranker,
                                         final Function< String, Optional< String > > canonicalIdOf,
                                         final Function< String, Integer > versionOf,
                                         final int maxSections,
                                         final int sectionsPerPage ) {
        this( new RetrievalSectionSource( retrieval, sectionsPerPage ),
              reranker, canonicalIdOf, versionOf, maxSections );
    }

    /**
     * Source-based constructor — the {@link SectionCandidateSource} decides page-gated
     * ({@link RetrievalSectionSource}) vs global dense-chunk ({@link DenseChunkSectionSource}).
     * Registers the source under {@link RetrievalMode#HYBRID} with HYBRID as the default mode.
     * Uses {@link BundleCoverageCalculator#defaults()} for the coverage thresholds.
     */
    public DefaultBundleAssemblyService( final SectionCandidateSource source,
                                         final SectionReranker reranker,
                                         final Function< String, Optional< String > > canonicalIdOf,
                                         final Function< String, Integer > versionOf,
                                         final int maxSections ) {
        this( source, reranker, canonicalIdOf, versionOf, maxSections,
              BundleCoverageCalculator.defaults() );
    }

    /**
     * Source-based constructor with explicit coverage thresholds.
     * Registers the source under {@link RetrievalMode#HYBRID} with HYBRID as the default mode.
     */
    public DefaultBundleAssemblyService( final SectionCandidateSource source,
                                         final SectionReranker reranker,
                                         final Function< String, Optional< String > > canonicalIdOf,
                                         final Function< String, Integer > versionOf,
                                         final int maxSections,
                                         final BundleCoverageCalculator coverageCalc ) {
        this( Map.of( RetrievalMode.HYBRID, source ), RetrievalMode.HYBRID,
              reranker, canonicalIdOf, versionOf, maxSections, coverageCalc );
    }

    /**
     * Map-based constructor — each {@link RetrievalMode} may have its own {@link SectionCandidateSource}.
     * Requests for a mode with no wired source degrade to the default mode's source with a single warn log.
     * Delegates to the knee-aware canonical constructor with {@link KneeCutoff#disabled()} (a fixed
     * top-N).
     */
    public DefaultBundleAssemblyService( final Map< RetrievalMode, SectionCandidateSource > sources,
                                         final RetrievalMode defaultMode,
                                         final SectionReranker reranker,
                                         final Function< String, Optional< String > > canonicalIdOf,
                                         final Function< String, Integer > versionOf,
                                         final int maxSections,
                                         final BundleCoverageCalculator coverageCalc ) {
        this( sources, defaultMode, reranker, canonicalIdOf, versionOf, maxSections, coverageCalc,
              KneeCutoff.disabled() );
    }

    /**
     * Canonical constructor — each {@link RetrievalMode} may have its own {@link SectionCandidateSource},
     * and a {@link KneeCutoff} dynamically shortens the top-N output loop when relevance falls off a
     * cliff. Requests for a mode with no wired source degrade to the default mode's source with a
     * single warn log.
     */
    public DefaultBundleAssemblyService( final Map< RetrievalMode, SectionCandidateSource > sources,
                                         final RetrievalMode defaultMode,
                                         final SectionReranker reranker,
                                         final Function< String, Optional< String > > canonicalIdOf,
                                         final Function< String, Integer > versionOf,
                                         final int maxSections,
                                         final BundleCoverageCalculator coverageCalc,
                                         final KneeCutoff knee ) {
        this( new RetrievalRouting( sources, defaultMode ), reranker,
              new CitationResolvers( canonicalIdOf, versionOf ), maxSections, coverageCalc, knee );
    }

    /**
     * Canonical constructor — routing to a per-{@link RetrievalMode} {@link SectionCandidateSource}
     * ({@link RetrievalRouting}), the slug→citation-identity resolvers ({@link CitationResolvers}),
     * and the knee cutoff. Grouped into these parameter objects to keep the parameter list
     * manageable — see the convenience constructors above for the common cases.
     */
    public DefaultBundleAssemblyService( final RetrievalRouting routing,
                                         final SectionReranker reranker,
                                         final CitationResolvers citations,
                                         final int maxSections,
                                         final BundleCoverageCalculator coverageCalc,
                                         final KneeCutoff knee ) {
        this( routing, reranker, citations, maxSections, coverageCalc, knee, () -> null );
    }

    /**
     * As above, plus the live-values service (resolved per assembly: it registers after boot). Chunk rows hold the
     * raw token, so each kept section's text and heading path are expanded here, before anchoring, which also
     * covers the briefing sections (they come straight from {@link #assemble}). The citation hash stays over the
     * raw text, the span the page itself holds. Null or a null result serves sections verbatim.
     */
    public DefaultBundleAssemblyService( final RetrievalRouting routing,
                                         final SectionReranker reranker,
                                         final CitationResolvers citations,
                                         final int maxSections,
                                         final BundleCoverageCalculator coverageCalc,
                                         final KneeCutoff knee,
                                         final Supplier< LiveValues > liveValues ) {
        this( routing, reranker, citations, maxSections, coverageCalc, BundleOutputShaping.of( knee ), liveValues );
    }

    /**
     * As above with the output shaping (knee cutoff and whole-section expansion) as one parameter object. Expansion
     * is applied to the raw text of each kept section, unless the caller asked for matched passages only, so
     * the citation hash covers the expanded raw span and the served text is that span with live values expanded.
     */
    public DefaultBundleAssemblyService( final RetrievalRouting routing,
                                         final SectionReranker reranker,
                                         final CitationResolvers citations,
                                         final int maxSections,
                                         final BundleCoverageCalculator coverageCalc,
                                         final BundleOutputShaping shaping,
                                         final Supplier< LiveValues > liveValues ) {
        this.liveValues = liveValues == null ? () -> null : liveValues;
        Objects.requireNonNull( routing.sources().get( routing.defaultMode() ),
            "defaultMode must be present in sources" );
        this.sources = Map.copyOf( routing.sources() );
        this.defaultMode = routing.defaultMode();
        this.reranker = reranker;
        this.canonicalIdOf = citations.canonicalIdOf();
        this.versionOf = citations.versionOf();
        this.sectionLinksOf = citations.sectionLinksOf();
        this.maxSections = maxSections;
        this.coverageCalc = coverageCalc;
        this.knee = shaping.knee();
        this.expansion = shaping.expansion();
    }

    @Override
    public ContextBundle assemble( final String query ) {
        return assemble( query, defaultMode );
    }

    @Override
    public ContextBundle assemble( final String query, final RetrievalMode mode ) {
        return assemble( query, new BundleOptions( mode, null ) );
    }

    /**
     * A non-null {@link BundleOptions#maxSections()} replaces the configured cap (the knee, when
     * enabled, still shortens the output below it); a null mode uses the default mode.
     */
    @Override
    public ContextBundle assemble( final String query, final BundleOptions options ) {
        final BundleOptions opts = options == null ? BundleOptions.defaults() : options;
        final SectionCandidateSource src = sourceFor( opts.mode() == null ? defaultMode : opts.mode() );
        final SectionCandidates cand = opts.pageFilter() == null ? src.candidates( query )
            : src.candidates( query, opts.pageFilter() );
        final List< CandidateSection > ranked = reranker.rerank( query, cand.sections() );
        final int cut = cutFor( cand, opts.maxSections() == null ? maxSections : opts.maxSections() );
        final List< BundleSection > out = citeAndDedup( ranked, cut, liveValues.get(),
            opts.wholeSections() && expansion.enabled() ? new WholeSections( expansion, src, cand ) : null );
        final int requestedMax = opts.maxSections() == null ? Integer.MAX_VALUE : opts.maxSections();
        return new ContextBundle( query, out, coverageCalc.compute( coverageTop( cand, out ), out, requestedMax ) );
    }

    private SectionCandidateSource sourceFor( final RetrievalMode mode ) {
        final SectionCandidateSource src = sources.get( mode );
        if ( src == null ) {
            LOG.warn( "Retrieval mode {} has no wired source; degrading to default {}", mode, defaultMode );
            return sources.get( defaultMode );
        }
        return src;
    }

    /**
     * How many sections to keep. The knee is only valid on cosine-scale dense candidates; it counts dense-ranked N
     * applied to the reranked output: rerank picks which and in what order, the knee picks how many.
     */
    private int cutFor( final SectionCandidates cand, final int effectiveMax ) {
        return cand.denseCosineScale()
            ? knee.effectiveN( cand.sections(), cand.topSimilarity(), effectiveMax )
            : effectiveMax;
    }

    /** The similarity the coverage is judged on: the best returned section's, where scores are dense cosines. */
    private static double coverageTop( final SectionCandidates cand, final List< BundleSection > out ) {
        return cand.denseCosineScale() && cand.topSimilarity() >= 0
            ? out.stream().mapToDouble( BundleSection::score ).max().orElse( 0.0 )
            : cand.topSimilarity();
    }

    /**
     * Section scores are the dense cosine the calculator takes as its top similarity, so a narrowed
     * subset is re-scored from its own best section; an unavailable dense signal stays unknown.
     */
    @Override
    public BundleCoverage coverageFor( final BundleCoverage original, final List< BundleSection > sections ) {
        return coverageFor( original, sections, Integer.MAX_VALUE );
    }

    @Override
    public BundleCoverage coverageFor( final BundleCoverage original, final List< BundleSection > sections,
                                       final int requestedMax ) {
        if ( original.topSimilarity() < 0 ) {
            return BundleCoverage.recount( original, sections, requestedMax );
        }
        final double top = sections.stream().mapToDouble( BundleSection::score ).max().orElse( 0.0 );
        return coverageCalc.compute( top, sections, requestedMax );
    }

    /** Dedup by (slug, heading-path), drop un-citable sections, cite, link, and cap at {@code cut}. */
    private List< BundleSection > citeAndDedup( final List< CandidateSection > ranked, final int cut,
                                                final LiveValues lv, final WholeSections whole ) {
        final Set< SectionKey > seen = new LinkedHashSet<>();
        final Map< String, Function< List< String >, String > > pageLinks = new HashMap<>();  // one page read per bundle
        final List< BundleSection > out = new ArrayList<>();
        for ( final CandidateSection cs : ranked ) {
            if ( !seen.add( new SectionKey( cs.slug(), cs.headingPath() ) ) ) continue;  // dedup by (slug, heading-path)
            final String canonical = canonicalIdOf.apply( cs.slug() ).orElse( null );
            if ( canonical == null ) continue;         // can't cite an un-versioned page; skip
            // Chunks store the raw token; serve what a reader sees. Anchors are keyed by expanded headings.
            final List< String > headingPath = expandedPath( cs.headingPath(), lv );
            final Optional< SectionExpansion.Served > served = whole == null ? Optional.empty() : whole.of( cs );
            final String raw = served.map( SectionExpansion.Served::text ).orElse( cs.text() );
            final String text = lv == null ? raw : lv.expandBody( raw );
            final CitationHandle cite = new CitationHandle(
                canonical, versionOf.apply( cs.slug() ), headingPath, text, sha256( raw ) );
            final String url = pageLinks.computeIfAbsent( cs.slug(), sectionLinksOf ).apply( headingPath );
            out.add( new BundleSection( canonical, cs.slug(), headingPath, text, cs.denseScore(), cite, url,
                served.map( w -> !w.whole() ).orElse( null ) ) );
            if ( out.size() >= cut ) break;             // top-N (dynamic when knee enabled)
        }
        return out;
    }

    private static List< String > expandedPath( final List< String > headingPath, final LiveValues lv ) {
        return lv == null ? headingPath : headingPath.stream().map( lv::expandText ).toList();
    }

    static String sha256( final String text ) {
        try {
            final byte[] d = MessageDigest.getInstance( "SHA-256" ).digest( text.getBytes( StandardCharsets.UTF_8 ) );
            return java.util.HexFormat.of().formatHex( d );
        } catch ( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "SHA-256 unavailable", e );
        }
    }
}
