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

import com.wikantik.api.eval.BundleEvalQuestion;
import com.wikantik.api.eval.BundleSection;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundleEvalSchedulerTest {

    /** Repo-root-relative; surefire CWD = the wikantik-main module dir (same as BundleEvalGateTest). */
    private static final Path CORPUS = Path.of( "..", "eval", "bundle-corpus", "queries.csv" );

    private static final BundleEvalThresholds FLOORS =
        new BundleEvalThresholds( 0.35, 0.30, 0.40, 0.45 );

    @Test
    void runOnce_oracleRetriever_persistsNoRegression() {
        // Oracle: return each question's own gold sections -> perfect recall -> above all floors.
        final List< BundleEvalQuestion > corpus = BundleCorpusLoader.load( CORPUS );
        final BundleEvalRunner.BundleRetriever oracle = query -> corpus.stream()
            .filter( q -> q.query().equals( query ) ).findFirst()
            .map( q -> q.goldSections().stream()
                .map( g -> new BundleSection( g.canonicalId(), g.headingPath(), "x" ) ).toList() )
            .orElse( List.of() );
        final AtomicReference< BundleEvalRun > captured = new AtomicReference<>();

        new BundleEvalScheduler( oracle, CORPUS, FLOORS, captured::set, "test", 5, 0 ).runOnce();

        final BundleEvalRun row = captured.get();
        assertNotNull( row, "a row must be persisted" );
        assertFalse( row.regression(), "oracle recall is perfect -> no regression" );
    }

    @Test
    void runOnce_emptyRetriever_persistsRegression() {
        // Empty retriever -> zero recall -> below every floor -> regression.
        final AtomicReference< BundleEvalRun > captured = new AtomicReference<>();
        new BundleEvalScheduler( query -> List.of(), CORPUS, FLOORS, captured::set, "test", 5, 0 ).runOnce();
        assertTrue( captured.get().regression(), "zero recall must be flagged as a regression" );
    }

    @Test
    void start_disabledWhenIntervalNonPositive_noThrow() {
        // interval 0 -> start() is a no-op (never schedules); must not throw.
        new BundleEvalScheduler( q -> List.of(), CORPUS, FLOORS, run -> { }, "test", 5, 0 ).start();
    }

    @Test
    void runOnce_missingExtraCorpus_stillRunsMainCorpus() {
        final AtomicReference< BundleEvalRun > captured = new AtomicReference<>();
        new BundleEvalScheduler( query -> List.of(), CORPUS, List.of( Path.of( "no", "such", "extra.csv" ) ),
            FLOORS, captured::set, "test", 5, 0 ).runOnce();
        assertNotNull( captured.get(), "a missing extra corpus must not stop the run" );
    }

    @Test
    void runOnce_extraCorporaLoadAndAbsentQuestionsDoNotBreakTheRun() {
        final Path base = Path.of( "..", "eval", "bundle-corpus" );
        final AtomicReference< BundleEvalRun > captured = new AtomicReference<>();
        new BundleEvalScheduler( query -> List.of(), CORPUS,
            List.of( base.resolve( "queries-external.csv" ), base.resolve( "queries-absent.csv" ) ),
            FLOORS, captured::set, "test", 5, 0 ).runOnce();
        assertNotNull( captured.get() );
        assertTrue( captured.get().questionsScored() > 0 );
    }

    @Test
    void runOnce_malformedExtraCorpus_stillRunsMainCorpus( @org.junit.jupiter.api.io.TempDir final Path dir )
            throws java.io.IOException {
        final Path bad = dir.resolve( "bad.csv" );
        java.nio.file.Files.writeString( bad, "query_id,query,category,canonical_id,heading_path\nonly,three,columns\n" );
        final AtomicReference< BundleEvalRun > captured = new AtomicReference<>();

        new BundleEvalScheduler( query -> List.of(), CORPUS, List.of( bad ), FLOORS, captured::set, "test", 5, 0 ).runOnce();

        assertNotNull( captured.get(), "a malformed extra corpus must not abort the baseline run" );
        assertTrue( captured.get().questionsScored() > 0 );
    }
}
