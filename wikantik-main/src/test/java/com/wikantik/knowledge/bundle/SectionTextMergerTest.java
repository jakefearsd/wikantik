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

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SectionTextMergerTest {

    @Test
    void singleChunkUnchanged() {
        assertEquals( "only chunk", SectionTextMerger.join( List.of( "only chunk" ) ) );
    }

    @Test
    void noOverlapJoinsWithBlankLine() {
        assertEquals( "first body\n\nsecond body", SectionTextMerger.join( List.of( "first body", "second body" ) ) );
    }

    @Test
    void overlapPrefixIsRemoved() {
        final String c1 = "Intro paragraph.\n\nThe limit is three. Tune it from cycle time.";
        final String tail = "The limit is three. Tune it from cycle time.";
        final String c2 = tail + "\n\nNext paragraph body.";
        assertEquals( c1 + "\n\nNext paragraph body.", SectionTextMerger.join( List.of( c1, c2 ) ) );
    }

    @Test
    void textWithoutBlankLineIsNotTreatedAsOverlap() {
        final String c1 = "Opening line.\nLimits are tuned from cycle time.";
        final String c2 = "Limits are tuned from cycle time.\nStart with team size.";
        assertEquals( c1 + "\n\n" + c2, SectionTextMerger.join( List.of( c1, c2 ) ) );
    }

    @Test
    void threeChunksChainedOverlap() {
        final String c1 = "Alpha one.\n\nAlpha two ends here.";
        final String c2 = "Alpha two ends here.\n\nBeta one.\n\nBeta two ends here.";
        final String c3 = "Beta two ends here.\n\nGamma body.";
        assertEquals( "Alpha one.\n\nAlpha two ends here.\n\nBeta one.\n\nBeta two ends here.\n\nGamma body.",
            SectionTextMerger.join( List.of( c1, c2, c3 ) ) );
    }

    @Test
    void overlapMustStartAtAWordBoundaryOfThePreviousChunk() {
        final String c1 = "Big dogsbark.";
        final String c2 = "bark.\n\nBody";
        assertEquals( "Big dogsbark.\n\nbark.\n\nBody", SectionTextMerger.join( List.of( c1, c2 ) ) );
    }
}
