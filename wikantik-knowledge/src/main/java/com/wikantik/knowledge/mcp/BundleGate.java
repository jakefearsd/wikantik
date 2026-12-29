/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.wikantik.knowledge.mcp;

import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The coverage gate for {@code assemble_bundle}: decides how many of the view-gated, in-scope
 * sections the response carries and what its coverage label says. It compares no similarity
 * itself; every threshold arrives through {@link Recount}.
 */
final class BundleGate {

    static final int DEFAULT_SECTIONS = 6;
    static final int PARTIAL_SECTIONS = 3;
    static final int NEAREST = 3;

    /** Leaf heading may be null (empty path). */
    record Pointer( String slug, String heading ) {}

    /** sections: what is returned; coverage: what the response reports; nearest: non-empty only when gated. */
    record Outcome( List< BundleSection > sections, BundleCoverage coverage, List< Pointer > nearest ) {}

    @FunctionalInterface
    interface Recount {
        BundleCoverage of( BundleCoverage original, List< BundleSection > sections, int requestedMax );
    }

    private BundleGate() {
    }

    /** visible: view-gated, in-scope, rank order. maxSections: null when the caller gave none. */
    static Outcome apply( final List< BundleSection > visible, final BundleCoverage original,
                          final Integer maxSections, final boolean includeWeak, final int requestedMax,
                          final Recount recount ) {
        final int ceiling = maxSections != null ? maxSections : DEFAULT_SECTIONS;
        final List< BundleSection > head = cut( visible, ceiling );
        BundleCoverage decision = recount.of( original, head, requestedMax );
        List< BundleSection > kept = head;
        if ( BundleCoverage.PARTIAL.equals( decision.confidence() ) && maxSections == null ) {
            kept = cut( head, PARTIAL_SECTIONS );
            final BundleCoverage cutDecision = recount.of( original, kept, requestedMax );
            if ( BundleCoverage.WEAK.equals( cutDecision.confidence() ) ) {
                decision = cutDecision;
            } else {
                return new Outcome( kept, cutDecision, List.of() );
            }
        }
        if ( BundleCoverage.WEAK.equals( decision.confidence() ) ) {
            return includeWeak
                ? new Outcome( kept, decision, List.of() )
                : new Outcome( List.of(), decision, pointers( head ) );
        }
        return new Outcome( kept, decision, List.of() );
    }

    /**
     * What a gated bundle still returns: the {@code visible} sections the query names by identifier. Similarity says
     * little about an identifier, so such a section is an answer however low it scores, and the label is partial.
     */
    static Outcome keepNamed( final Outcome gated, final List< BundleSection > visible,
                              final Predicate< BundleSection > named, final Integer maxSections ) {
        if ( gated.nearest().isEmpty() ) {
            return gated;
        }
        final List< BundleSection > kept = cut( visible.stream().filter( named ).toList(),
                maxSections != null ? maxSections : PARTIAL_SECTIONS );
        if ( kept.isEmpty() ) {
            return gated;
        }
        return new Outcome( kept, new BundleCoverage( kept.size(), BundleCoverage.distinctPages( kept ),
                gated.coverage().topSimilarity(), BundleCoverage.PARTIAL ), List.of() );
    }

    private static List< BundleSection > cut( final List< BundleSection > sections, final int limit ) {
        return sections.size() <= limit ? sections : List.copyOf( sections.subList( 0, Math.max( 0, limit ) ) );
    }

    private static List< Pointer > pointers( final List< BundleSection > head ) {
        final Set< Pointer > out = new LinkedHashSet<>();
        for ( final BundleSection section : head ) {
            final List< String > path = section.headingPath();
            out.add( new Pointer( section.slug(), path.isEmpty() ? null : path.get( path.size() - 1 ) ) );
            if ( out.size() == NEAREST ) {
                break;
            }
        }
        return List.copyOf( out );
    }
}
