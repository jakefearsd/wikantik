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
package com.wikantik.api.bundle;

import java.util.List;
import java.util.Objects;

/** Coverage signal for a context bundle: how much, how corroborated, how confident.
 *  Pure data — confidence/threshold logic lives in wikantik-main (BundleCoverageCalculator). */
public record BundleCoverage(
    int sectionCount, int distinctPageCount, double topSimilarity, String confidence
) {
    public static final String STRONG = "strong";
    public static final String PARTIAL = "partial";
    public static final String WEAK = "weak";
    public static final String UNKNOWN = "unknown";

    /** {@code wikantik.bundle.coverage.strong_similarity} default. */
    public static final double DEFAULT_STRONG_SIMILARITY = 0.55;
    /** {@code wikantik.bundle.coverage.partial_similarity} default. */
    public static final double DEFAULT_PARTIAL_SIMILARITY = 0.53;

    public static BundleCoverage empty() {
        return new BundleCoverage( 0, 0, -1.0, UNKNOWN );
    }

    /** Distinct non-null canonical_ids across the sections — thin vs corroborated coverage. */
    public static int distinctPages( final List< BundleSection > sections ) {
        return (int) sections.stream()
            .map( BundleSection::canonicalId )
            .filter( Objects::nonNull )
            .distinct().count();
    }

    /** Recompute counts over a (post-ACL-gate) section subset, preserving the retrieval-derived
     *  topSimilarity and re-evaluating confidence: a strong bundle thinned below the 3-section
     *  floor by the view gate steps down to partial. See design §5. */
    public static BundleCoverage recount( final BundleCoverage original,
                                          final List< BundleSection > gatedSections ) {
        return recount( original, gatedSections, Integer.MAX_VALUE );
    }

    /** As {@link #recount(BundleCoverage, List)}, but a bundle the caller limited to
     *  {@code requestedMax} sections keeps {@code strong} while it still holds that many. */
    public static BundleCoverage recount( final BundleCoverage original,
                                          final List< BundleSection > gatedSections,
                                          final int requestedMax ) {
        final int n = gatedSections.size();
        final int pages = distinctPages( gatedSections );
        final String confidence;
        if ( n == 0 ) {
            confidence = original.topSimilarity() < 0 ? UNKNOWN : WEAK;
        } else if ( STRONG.equals( original.confidence() ) && n < 3 && n != requestedMax ) {
            confidence = PARTIAL;   // gate thinned a strong bundle below the >=3 floor
        } else {
            confidence = original.confidence();
        }
        return new BundleCoverage( n, pages, original.topSimilarity(), confidence );
    }
}
