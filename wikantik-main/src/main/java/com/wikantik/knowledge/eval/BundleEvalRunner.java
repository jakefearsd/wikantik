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
package com.wikantik.knowledge.eval;

import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.eval.BundleCategory;
import com.wikantik.api.eval.BundleEvalQuestion;
import com.wikantik.api.eval.BundleSection;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.function.Function;

/**
 * Runs the bundle evaluation corpus through a {@link BundleRetriever} and
 * aggregates {@link BundleMetricsCalculator} scores overall and per category.
 * Overall recall and precision cover the baseline categories only; the other
 * categories are reported per category and through the token and similarity figures.
 */
public final class BundleEvalRunner {

    private static final Logger LOG = LogManager.getLogger( BundleEvalRunner.class );

    /** Cut-off for the headline recall@6 figure. */
    static final int RECALL_K = 6;
    /** Share of gold-bearing queries the logged suggested partial-similarity threshold may label weak. */
    private static final double SUGGESTED_MAX_FALSE_WEAK = 0.05;

    /** A retrieved bundle: its ordered sections plus the coverage signal it carried. */
    public record BundleResult( List< BundleSection > sections, double topSimilarity, String confidence ) {
        public BundleResult {
            sections = sections == null ? List.of() : List.copyOf( sections );
            confidence = confidence == null ? BundleCoverage.UNKNOWN : confidence;
        }

        /** Sections only: no similarity signal is available. */
        public static BundleResult unscored( final List< BundleSection > sections ) {
            return new BundleResult( sections, -1.0, BundleCoverage.UNKNOWN );
        }
    }

    /** query text → ordered bundle sections. Implementations that know the bundle's coverage override {@link #retrieve}. */
    @FunctionalInterface
    public interface BundleRetriever extends Function< String, List< BundleSection > > {

        default BundleResult retrieve( final String query ) {
            return BundleResult.unscored( apply( query ) );
        }

        /** A retriever that reports sections and coverage together. */
        static BundleRetriever of( final Function< String, BundleResult > fn ) {
            return new BundleRetriever() {
                @Override public List< BundleSection > apply( final String query ) {
                    return fn.apply( query ).sections();
                }
                @Override public BundleResult retrieve( final String query ) {
                    return fn.apply( query );
                }
            };
        }
    }

    private final BundleRetriever retriever;
    private final int precisionK;

    public BundleEvalRunner( final BundleRetriever retriever, final int precisionK ) {
        if ( precisionK <= 0 ) {
            throw new IllegalArgumentException( "precisionK must be positive" );
        }
        this.retriever = retriever;
        this.precisionK = precisionK;
    }

    public BundleEvalReport run( final List< BundleEvalQuestion > corpus ) {
        final Map< BundleCategory, List< Double > > recallByCat = new EnumMap<>( BundleCategory.class );
        final Map< BundleCategory, List< Double > > precByCat = new EnumMap<>( BundleCategory.class );
        for ( final BundleCategory c : BundleCategory.values() ) {
            if ( c.hasGold() ) {
                recallByCat.put( c, new ArrayList<>() );
                precByCat.put( c, new ArrayList<>() );
            }
        }
        final List< Double > baseRecall = new ArrayList<>();
        final List< Double > baseRecallAt6 = new ArrayList<>();
        final List< Double > basePrec = new ArrayList<>();
        final List< BundleEvalReport.QuerySimilarity > similarities = new ArrayList<>();
        long totalTokens = 0;
        long goldTokens = 0;
        long goldHits = 0;
        int absent = 0;
        int absentWeak = 0;
        int baselineCount = 0;

        for ( final BundleEvalQuestion q : corpus ) {
            final BundleResult result = retriever.retrieve( q.query() );
            final List< BundleSection > bundle = result.sections();
            final int tokens = BundleMetricsCalculator.estimateTokens( bundle );
            totalTokens += tokens;
            similarities.add( new BundleEvalReport.QuerySimilarity(
                q.queryId(), q.category(), result.topSimilarity(), result.confidence() ) );

            if ( !q.category().hasGold() ) {
                absent++;
                if ( BundleCoverage.WEAK.equals( result.confidence() )
                        || BundleCoverage.UNKNOWN.equals( result.confidence() ) ) {
                    absentWeak++;
                }
                continue;
            }
            final double recall = BundleMetricsCalculator.contextRecall( q.goldSections(), bundle );
            final double prec = BundleMetricsCalculator.contextPrecisionAtK( q.goldSections(), bundle, precisionK );
            recallByCat.get( q.category() ).add( recall );
            precByCat.get( q.category() ).add( prec );
            goldTokens += tokens;
            goldHits += BundleMetricsCalculator.coveredCount( q.goldSections(), bundle );
            if ( q.category().isBaseline() ) {
                baselineCount++;
                baseRecall.add( recall );
                baseRecallAt6.add( BundleMetricsCalculator.contextRecallAtK( q.goldSections(), bundle, RECALL_K ) );
                basePrec.add( prec );
            }
        }

        final double meanTokens = corpus.isEmpty() ? 0.0 : (double) totalTokens / corpus.size();
        final double tokensPerHit = goldHits == 0 ? 0.0 : (double) goldTokens / goldHits;
        final double absentWeakRate = absent == 0 ? 0.0 : (double) absentWeak / absent;
        final BundleEvalReport report = new BundleEvalReport(
            mean( baseRecall ), mean( basePrec ),
            meanByCategory( recallByCat ), meanByCategory( precByCat ),
            baselineCount, mean( baseRecallAt6 ), meanTokens, tokensPerHit, absentWeakRate, similarities );
        logFigures( report, corpus.size() );
        return report;
    }

    /** One INFO line with the headline figures and the inputs for calibrating the coverage thresholds. */
    private void logFigures( final BundleEvalReport report, final int questions ) {
        final OptionalDouble suggested = report.suggestedPartialThreshold( SUGGESTED_MAX_FALSE_WEAK );
        LOG.info( "bundle-eval figures: questions={} baselineScored={} recall={} recall@{}={} precision@{}={} "
            + "meanSectionTokens={} tokensPerGoldHit={} absentWeakRate={} suggestedPartialThreshold(0.05)={} "
            + "maxAbsentTopSimilarity={} recallByCategory={}",
            questions, report.questionsScored(), fmt( report.overallRecall() ), RECALL_K, fmt( report.overallRecallAt6() ),
            precisionK, fmt( report.overallPrecisionAtK() ), fmt( report.meanSectionTokens() ),
            fmt( report.tokensPerGoldHit() ), fmt( report.absentWeakRate() ),
            suggested.isPresent() ? fmt( suggested.getAsDouble() ) : "n/a",
            maxAbsentTopSimilarity( report.similarities() ), recallByCategoryText( report ) );
    }

    /** {@code {SIMILARITY=0.700, IDENTIFIER=0.500}}: the categories the run scored, in enum order. */
    private static String recallByCategoryText( final BundleEvalReport report ) {
        final java.util.Set< BundleCategory > asked = java.util.EnumSet.noneOf( BundleCategory.class );
        for ( final BundleEvalReport.QuerySimilarity s : report.similarities() ) asked.add( s.category() );
        return java.util.Arrays.stream( BundleCategory.values() )
            .filter( c -> asked.contains( c ) && report.recallByCategory().containsKey( c ) )
            .map( c -> c + "=" + fmt( report.recallByCategory().get( c ) ) )
            .collect( java.util.stream.Collectors.joining( ", ", "{", "}" ) );
    }

    private static String fmt( final double d ) {
        return String.format( java.util.Locale.ROOT, "%.3f", d );
    }

    /** The highest top similarity among the questions with no gold (the ones the wiki cannot answer), or "n/a". */
    private static String maxAbsentTopSimilarity( final List< BundleEvalReport.QuerySimilarity > similarities ) {
        return similarities.stream()
            .filter( s -> !s.category().hasGold() && s.topSimilarity() >= 0.0 )
            .mapToDouble( BundleEvalReport.QuerySimilarity::topSimilarity )
            .max().stream().mapToObj( BundleEvalRunner::fmt ).findFirst().orElse( "n/a" );
    }

    private static Map< BundleCategory, Double > meanByCategory(
            final Map< BundleCategory, List< Double > > src ) {
        final Map< BundleCategory, Double > out = new EnumMap<>( BundleCategory.class );
        for ( final Map.Entry< BundleCategory, List< Double > > e : src.entrySet() ) {
            out.put( e.getKey(), mean( e.getValue() ) );
        }
        return out;
    }

    private static double mean( final List< Double > xs ) {
        if ( xs == null || xs.isEmpty() ) return 0.0;
        double s = 0.0;
        for ( final double x : xs ) s += x;
        return s / xs.size();
    }
}
