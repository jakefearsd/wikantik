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

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Aggregate bundle-quality result: overall and per-category context recall and
 * precision@K. The overall figures and {@code questionsScored} cover the baseline
 * categories only ({@link BundleCategory#isBaseline()}), so persisted runs stay
 * comparable. Per-category maps contain every category that carries gold sections
 * (0.0 when it had no questions) and never {@link BundleCategory#ABSENT}.
 * {@code absentWeakRate} is the share of ABSENT questions whose bundle was labelled
 * weak or unknown; {@code similarities} holds one entry per question.
 */
public record BundleEvalReport(
    double overallRecall,
    double overallPrecisionAtK,
    Map< BundleCategory, Double > recallByCategory,
    Map< BundleCategory, Double > precisionByCategory,
    int questionsScored,
    double overallRecallAt6,
    double meanSectionTokens,
    double tokensPerGoldHit,
    double absentWeakRate,
    List< QuerySimilarity > similarities
) {
    /** The bundle's top similarity and confidence label for one question. */
    public record QuerySimilarity( String queryId, BundleCategory category, double topSimilarity, String confidence ) {}

    public BundleEvalReport {
        recallByCategory = Map.copyOf( recallByCategory );
        precisionByCategory = Map.copyOf( precisionByCategory );
        similarities = similarities == null ? List.of() : List.copyOf( similarities );
    }

    /** Report carrying only the baseline figures; the added measurements are zero or empty. */
    public BundleEvalReport( final double overallRecall, final double overallPrecisionAtK,
                             final Map< BundleCategory, Double > recallByCategory,
                             final Map< BundleCategory, Double > precisionByCategory,
                             final int questionsScored ) {
        this( overallRecall, overallPrecisionAtK, recallByCategory, precisionByCategory, questionsScored,
            0.0, 0.0, 0.0, 0.0, List.of() );
    }

    /**
     * The largest threshold {@code t} such that at most {@code maxFalseWeak} (a fraction) of the
     * gold-bearing queries have {@code topSimilarity < t}; queries with an unknown (negative) similarity
     * are ignored, and the result is empty when none has a usable similarity.
     */
    public OptionalDouble suggestedPartialThreshold( final double maxFalseWeak ) {
        final double[] sims = similarities.stream()
            .filter( s -> s.category().hasGold() && s.topSimilarity() >= 0.0 )
            .mapToDouble( QuerySimilarity::topSimilarity )
            .sorted().toArray();
        if ( sims.length == 0 ) {
            return OptionalDouble.empty();
        }
        final int allowed = (int) Math.floor( Math.max( 0.0, maxFalseWeak ) * sims.length + 1e-9 );
        return OptionalDouble.of( sims[ Math.min( allowed, sims.length - 1 ) ] );
    }
}
