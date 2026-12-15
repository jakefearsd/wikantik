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
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundleGateTest {

    private static BundleGate.Recount recount( final double strong, final double partial ) {
        return ( original, sections, requestedMax ) -> {
            final int n = sections.size();
            final double top = sections.stream().mapToDouble( BundleSection::score ).max().orElse( -1.0 );
            final String confidence;
            if ( n == 0 ) {
                confidence = BundleCoverage.WEAK;
            } else if ( top >= strong && ( n >= 3 || n == requestedMax ) ) {
                confidence = BundleCoverage.STRONG;
            } else if ( top >= partial ) {
                confidence = BundleCoverage.PARTIAL;
            } else {
                confidence = BundleCoverage.WEAK;
            }
            return new BundleCoverage( n, n, top, confidence );
        };
    }

    private static BundleGate.Recount standard() {
        return recount( 0.55, 0.40 );
    }

    private static List< BundleSection > sections( final double... scores ) {
        final List< BundleSection > out = new ArrayList<>();
        for ( int i = 0; i < scores.length; i++ ) {
            out.add( new BundleSection( "id" + i, "P" + i, List.of( "T", "H" + i ), "text" + i, scores[ i ], null ) );
        }
        return out;
    }

    private static double[] repeat( final int n, final double score ) {
        final double[] out = new double[ n ];
        java.util.Arrays.fill( out, score );
        return out;
    }

    private static BundleCoverage original( final int n ) {
        return new BundleCoverage( n, n, 0.9, BundleCoverage.STRONG );
    }

    private static BundleGate.Outcome run( final List< BundleSection > visible, final Integer maxSections,
                                           final boolean includeWeak ) {
        return BundleGate.apply( visible, original( visible.size() ), maxSections, includeWeak, 12, standard() );
    }

    @Test
    void strongDefaultKeepsSix() {
        final BundleGate.Outcome o = run( sections( repeat( 12, 0.80 ) ), null, false );
        assertEquals( 6, o.sections().size() );
        assertEquals( BundleCoverage.STRONG, o.coverage().confidence() );
        assertTrue( o.nearest().isEmpty() );
    }

    @Test
    void strongExplicitKeepsTheNumberAsked() {
        assertEquals( 10, run( sections( repeat( 12, 0.80 ) ), 10, false ).sections().size() );
    }

    @Test
    void partialDefaultKeepsThree() {
        final BundleGate.Outcome o = run( sections( repeat( 12, 0.50 ) ), null, false );
        assertEquals( 3, o.sections().size() );
        assertEquals( BundleCoverage.PARTIAL, o.coverage().confidence() );
    }

    @Test
    void partialWithExplicitMaxSectionsKeepsTheNumberAsked() {
        assertEquals( 12, run( sections( repeat( 12, 0.50 ) ), 12, false ).sections().size() );
    }

    @Test
    void partialCutThatLeavesOnlyWeakSectionsIsGated() {
        final BundleGate.Outcome o = run( sections( 0.30, 0.30, 0.30, 0.50, 0.30, 0.30 ), null, false );
        assertTrue( o.sections().isEmpty() );
        assertEquals( BundleCoverage.WEAK, o.coverage().confidence() );
        assertEquals( List.of( "P0", "P1", "P2" ), o.nearest().stream().map( BundleGate.Pointer::slug ).toList() );
    }

    @Test
    void weakDefaultReturnsPointersOnly() {
        final BundleGate.Outcome o = run( sections( repeat( 12, 0.20 ) ), null, false );
        assertTrue( o.sections().isEmpty() );
        assertEquals( BundleCoverage.WEAK, o.coverage().confidence() );
        assertEquals( 0.20, o.coverage().topSimilarity(), 1e-9 );
        assertEquals( List.of( "P0", "P1", "P2" ), o.nearest().stream().map( BundleGate.Pointer::slug ).toList() );
    }

    @Test
    void weakExplicitMaxSectionsStillGated() {
        assertTrue( run( sections( repeat( 12, 0.20 ) ), 12, false ).sections().isEmpty() );
    }

    @Test
    void weakWithIncludeWeakReturnsSectionsAndNoPointers() {
        final BundleGate.Outcome o = run( sections( repeat( 12, 0.20 ) ), null, true );
        assertEquals( 6, o.sections().size() );
        assertEquals( BundleCoverage.WEAK, o.coverage().confidence() );
        assertTrue( o.nearest().isEmpty() );
        assertEquals( 2, run( sections( repeat( 12, 0.20 ) ), 2, true ).sections().size() );
    }

    @Test
    void includeWeakLeavesPartialAtThree() {
        assertEquals( 3, run( sections( repeat( 12, 0.50 ) ), null, true ).sections().size() );
    }

    @Test
    void unknownKeepsSixOrTheNumberAsked() {
        final BundleCoverage unknownOriginal = new BundleCoverage( 12, 12, -1.0, BundleCoverage.UNKNOWN );
        final BundleGate.Recount unknown = ( o, s, m ) -> new BundleCoverage( s.size(), s.size(), -1.0, BundleCoverage.UNKNOWN );
        final List< BundleSection > visible = sections( repeat( 12, 0.80 ) );
        assertEquals( 6, BundleGate.apply( visible, unknownOriginal, null, false, 12, unknown ).sections().size() );
        assertEquals( 9, BundleGate.apply( visible, unknownOriginal, 9, false, 12, unknown ).sections().size() );
    }

    @Test
    void fewerVisibleThanTheCeiling() {
        final List< BundleSection > visible = sections( 0.77, 0.77 );
        final BundleGate.Outcome o =
            BundleGate.apply( visible, original( 2 ), null, false, Integer.MAX_VALUE, standard() );
        assertEquals( BundleCoverage.PARTIAL, o.coverage().confidence() );
        assertEquals( 2, o.sections().size() );
    }

    @Test
    void nothingVisibleIsWeakWithNoPointers() {
        final BundleGate.Outcome o = run( List.of(), null, false );
        assertTrue( o.sections().isEmpty() );
        assertTrue( o.nearest().isEmpty() );
    }

    @Test
    void pointersAreLeafHeadingsDeduplicated() {
        final List< BundleSection > visible = List.of(
            new BundleSection( "a", "S", List.of( "T", "A", "Leaf" ), "x", 0.1, null ),
            new BundleSection( "a", "S", List.of( "T", "B", "Leaf" ), "x", 0.1, null ),
            new BundleSection( "b", "S2", List.of(), "x", 0.1, null ) );
        final BundleGate.Outcome o = run( visible, null, false );
        assertEquals( List.of( new BundleGate.Pointer( "S", "Leaf" ), new BundleGate.Pointer( "S2", null ) ),
            o.nearest() );
    }

    @Test
    void thresholdsComeOnlyFromTheRecount() {
        final BundleGate.Recount allPartial =
            ( o, s, m ) -> new BundleCoverage( s.size(), s.size(), 0.1, BundleCoverage.PARTIAL );
        final BundleGate.Outcome o =
            BundleGate.apply( sections( repeat( 12, 0.99 ) ), original( 12 ), null, false, 12, allPartial );
        assertEquals( 3, o.sections().size() );
    }

    @Test
    void partialCutThatTurnsWeakKeepsTheCutLabelledWeakWhenIncludeWeak() {
        final BundleGate.Outcome o = run( sections( 0.30, 0.30, 0.30, 0.50, 0.30, 0.30 ), null, true );
        assertEquals( 3, o.sections().size() );
        assertEquals( BundleCoverage.WEAK, o.coverage().confidence() );
        assertTrue( o.nearest().isEmpty() );
    }
}
