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

import com.wikantik.api.eval.BundleCategory;
import com.wikantik.api.eval.BundleEvalQuestion;
import com.wikantik.api.eval.BundleSection;
import com.wikantik.api.eval.GoldSection;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class BundleEvalRunnerTest {

    @Test
    void aggregates_recall_overall_and_per_category() {
        final List<BundleEvalQuestion> corpus = List.of(
            new BundleEvalQuestion( "q1", "deploy", BundleCategory.SIMILARITY,
                List.of( new GoldSection( "01A", List.of( "Setup" ) ) ) ),
            new BundleEvalQuestion( "q2", "what uses X", BundleCategory.RELATIONAL,
                List.of( new GoldSection( "01B", List.of( "Uses" ) ) ) ) );

        // q1 retrieves its gold (recall 1.0); q2 retrieves noise (recall 0.0).
        final BundleEvalRunner.BundleRetriever retriever = query -> {
            if ( query.contains( "deploy" ) )
                return List.of( new BundleSection( "01A", List.of( "Setup" ), "..." ) );
            return List.of( new BundleSection( "01Z", List.of( "Noise" ), "..." ) );
        };

        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run( corpus );

        assertEquals( 0.5, report.overallRecall(), 1e-9 );
        assertEquals( 1.0, report.recallByCategory().get( BundleCategory.SIMILARITY ), 1e-9 );
        assertEquals( 0.0, report.recallByCategory().get( BundleCategory.RELATIONAL ), 1e-9 );
        assertEquals( 2, report.questionsScored() );
    }

    @Test
    void constructor_rejects_non_positive_precisionK() {
        final BundleEvalRunner.BundleRetriever retriever = q -> List.of();
        assertThrows( IllegalArgumentException.class,
            () -> new BundleEvalRunner( retriever, 0 ) );
    }

    private static BundleEvalQuestion q( String id, BundleCategory c, String... goldIds ) {
        return new BundleEvalQuestion( id, id, c,
            java.util.Arrays.stream( goldIds ).map( g -> new GoldSection( g, List.of( "S" ) ) ).toList() );
    }

    private static BundleSection sec( String id, String text ) {
        return new BundleSection( id, List.of( "S" ), text );
    }

    private static BundleEvalRunner.BundleRetriever byQuery(
            final Map< String, BundleEvalRunner.BundleResult > results ) {
        return BundleEvalRunner.BundleRetriever.of( query -> results.get( query ) );
    }

    @Test
    void overallRecallIgnoresNonBaselineCategories() {
        final var retriever = byQuery( Map.of(
            "a", new BundleEvalRunner.BundleResult( List.of( sec( "G1", "x" ) ), 0.9, "strong" ),
            "b", new BundleEvalRunner.BundleResult( List.of( sec( "Z", "x" ) ), 0.3, "weak" ) ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run( List.of(
            q( "a", BundleCategory.SIMILARITY, "G1" ), q( "b", BundleCategory.EXTERNAL, "G2" ) ) );
        assertEquals( 1.0, report.overallRecall(), 1e-9 );
        assertEquals( 0.0, report.recallByCategory().get( BundleCategory.EXTERNAL ), 1e-9 );
        assertEquals( 1, report.questionsScored() );
    }

    @Test
    void absentQuestionsScoreNoRecallButCountWeakRate() {
        final var retriever = byQuery( Map.of(
            "a1", new BundleEvalRunner.BundleResult( List.of( sec( "Z", "x" ) ), 0.2, "weak" ),
            "a2", new BundleEvalRunner.BundleResult( List.of( sec( "Z", "x" ) ), 0.5, "partial" ) ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run( List.of(
            q( "a1", BundleCategory.ABSENT ), q( "a2", BundleCategory.ABSENT ) ) );
        assertEquals( 0.5, report.absentWeakRate(), 1e-9 );
        assertFalse( report.recallByCategory().containsKey( BundleCategory.ABSENT ) );
        assertFalse( report.precisionByCategory().containsKey( BundleCategory.ABSENT ) );
        assertEquals( 0.0, report.overallRecall(), 1e-9 );
        assertEquals( 2, report.similarities().size() );
    }

    @Test
    void unknownConfidenceCountsAsWeakForAbsent() {
        final var retriever = byQuery( Map.of(
            "a1", new BundleEvalRunner.BundleResult( List.of(), -1.0, "unknown" ) ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run(
            List.of( q( "a1", BundleCategory.ABSENT ) ) );
        assertEquals( 1.0, report.absentWeakRate(), 1e-9 );
    }

    @Test
    void recallAt6CountsOnlyTheFirstSixSections() {
        final List< BundleSection > bundle = new java.util.ArrayList<>();
        for ( int i = 0; i < 6; i++ ) bundle.add( sec( "N" + i, "x" ) );
        bundle.add( sec( "G1", "x" ) );
        final var retriever = byQuery( Map.of(
            "a", new BundleEvalRunner.BundleResult( bundle, 0.7, "strong" ) ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 12 ).run(
            List.of( q( "a", BundleCategory.SIMILARITY, "G1" ) ) );
        assertEquals( 1.0, report.overallRecall(), 1e-9 );
        assertEquals( 0.0, report.overallRecallAt6(), 1e-9 );
    }

    @Test
    void tokenMetrics() {
        final var retriever = byQuery( Map.of(
            "a", new BundleEvalRunner.BundleResult(
                List.of( sec( "G1", "a".repeat( 400 ) ), sec( "Z", "b".repeat( 800 ) ) ), 0.8, "strong" ) ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run(
            List.of( q( "a", BundleCategory.SIMILARITY, "G1" ) ) );
        assertEquals( 300.0, report.meanSectionTokens(), 1e-9 );
        assertEquals( 300.0, report.tokensPerGoldHit(), 1e-9 );
    }

    @Test
    void tokensPerGoldHitIsZeroWithoutHits() {
        final var retriever = byQuery( Map.of(
            "a", new BundleEvalRunner.BundleResult( List.of( sec( "Z", "a".repeat( 400 ) ) ), 0.8, "strong" ) ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run(
            List.of( q( "a", BundleCategory.SIMILARITY, "G1" ) ) );
        assertEquals( 0.0, report.tokensPerGoldHit(), 1e-9 );
        assertEquals( 100.0, report.meanSectionTokens(), 1e-9 );
    }

    @Test
    void plainLambdaRetrieverReportsUnknownSimilarity() {
        final BundleEvalRunner.BundleRetriever retriever = query -> List.of( sec( "G1", "x" ) );
        final BundleEvalReport report = new BundleEvalRunner( retriever, 5 ).run(
            List.of( q( "a", BundleCategory.SIMILARITY, "G1" ) ) );
        assertEquals( -1.0, report.similarities().get( 0 ).topSimilarity(), 1e-9 );
        assertEquals( "unknown", report.similarities().get( 0 ).confidence() );
    }

    @Test
    void suggestedThresholdIsTheFalseWeakQuantile() {
        final java.util.List< BundleEvalReport.QuerySimilarity > sims = new java.util.ArrayList<>();
        sims.add( new BundleEvalReport.QuerySimilarity( "q0", BundleCategory.SIMILARITY, 0.40, "weak" ) );
        sims.add( new BundleEvalReport.QuerySimilarity( "q1", BundleCategory.SIMILARITY, 0.50, "weak" ) );
        for ( int i = 0; i < 18; i++ ) {
            sims.add( new BundleEvalReport.QuerySimilarity( "r" + i, BundleCategory.EXTERNAL, 0.60, "partial" ) );
        }
        sims.add( new BundleEvalReport.QuerySimilarity( "abs", BundleCategory.ABSENT, 0.10, "weak" ) );
        final BundleEvalReport report = new BundleEvalReport( 0, 0, Map.of(), Map.of(), 0, 0, 0, 0, 0, sims );
        assertEquals( 0.50, report.suggestedPartialThreshold( 0.05 ).orElseThrow(), 1e-9 );
    }

    @Test
    void suggestedThresholdIsEmptyWithoutGoldBearingQueries() {
        final BundleEvalReport report = new BundleEvalReport( 0, 0, Map.of(), Map.of(), 0, 0, 0, 0, 0,
            List.of( new BundleEvalReport.QuerySimilarity( "abs", BundleCategory.ABSENT, 0.10, "weak" ) ) );
        assertTrue( report.suggestedPartialThreshold( 0.05 ).isEmpty() );
    }

    @Test
    void suggestedThresholdIgnoresUnknownSimilarities() {
        final java.util.List< BundleEvalReport.QuerySimilarity > sims = new java.util.ArrayList<>();
        sims.add( new BundleEvalReport.QuerySimilarity( "u", BundleCategory.SIMILARITY, -1.0, "unknown" ) );
        sims.add( new BundleEvalReport.QuerySimilarity( "q0", BundleCategory.SIMILARITY, 0.40, "weak" ) );
        sims.add( new BundleEvalReport.QuerySimilarity( "q1", BundleCategory.SIMILARITY, 0.50, "weak" ) );
        for ( int i = 0; i < 18; i++ ) {
            sims.add( new BundleEvalReport.QuerySimilarity( "r" + i, BundleCategory.EXTERNAL, 0.60, "partial" ) );
        }
        final BundleEvalReport report = new BundleEvalReport( 0, 0, Map.of(), Map.of(), 0, 0, 0, 0, 0, sims );
        assertEquals( 0.50, report.suggestedPartialThreshold( 0.05 ).orElseThrow(), 1e-9 );
    }

    @Test
    void suggestedThresholdIsEmptyWhenAllSimilaritiesUnknown() {
        final BundleEvalReport report = new BundleEvalReport( 0, 0, Map.of(), Map.of(), 0, 0, 0, 0, 0,
            List.of( new BundleEvalReport.QuerySimilarity( "u", BundleCategory.SIMILARITY, -1.0, "unknown" ) ) );
        assertTrue( report.suggestedPartialThreshold( 0.05 ).isEmpty() );
    }

    @Test
    void figuresLineCarriesRecallByCategory() {
        final var retriever = byQuery( Map.of(
            "a", new BundleEvalRunner.BundleResult( List.of( sec( "G1", "x" ) ), 0.9, "strong" ),
            "b", new BundleEvalRunner.BundleResult( List.of( sec( "Z", "x" ) ), 0.3, "weak" ) ) );
        final List< String > lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        final org.apache.logging.log4j.core.LoggerContext ctx =
            (org.apache.logging.log4j.core.LoggerContext) org.apache.logging.log4j.LogManager.getContext( false );
        final org.apache.logging.log4j.core.appender.AbstractAppender appender =
            new org.apache.logging.log4j.core.appender.AbstractAppender( "figures-capture", null, null, true,
                org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY ) {
                @Override
                public void append( final org.apache.logging.log4j.core.LogEvent event ) {
                    lines.add( event.getMessage().getFormattedMessage() );
                }
            };
        appender.start();
        final org.apache.logging.log4j.core.config.LoggerConfig cfg = ctx.getConfiguration().getLoggerConfig( BundleEvalRunner.class.getName() );
        final org.apache.logging.log4j.Level before = cfg.getLevel();
        cfg.addAppender( appender, org.apache.logging.log4j.Level.INFO, null );
        cfg.setLevel( org.apache.logging.log4j.Level.INFO );
        ctx.updateLoggers();
        try {
            new BundleEvalRunner( retriever, 5 ).run( List.of(
                q( "a", BundleCategory.SIMILARITY, "G1" ), q( "b", BundleCategory.IDENTIFIER, "G2" ) ) );
        } finally {
            cfg.removeAppender( "figures-capture" );
            cfg.setLevel( before );
            ctx.updateLoggers();
            appender.stop();
        }
        final String figures = lines.stream().filter( l -> l.startsWith( "bundle-eval figures:" ) )
            .findFirst().orElseThrow( () -> new AssertionError( "no figures line in " + lines ) );
        assertTrue( figures.contains( "recallByCategory={SIMILARITY=1.000, IDENTIFIER=0.000}" ), figures );
    }
}
