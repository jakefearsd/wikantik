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

import com.wikantik.search.hybrid.HybridFuser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class ShortQueryFusionTest {

    private static final HybridFuser NORMAL = new HybridFuser( 20, 0.5, 1.5, 20 );
    private static final HybridFuser SHORT = new HybridFuser( 20, 1.0, 1.0, 20 );

    @Test
    void termCount() {
        assertEquals( 2, ShortQueryFusion.termCount( "WIP limit" ) );
        assertEquals( 1, ShortQueryFusion.termCount( "wikantik.cors.allowedorigins" ) );
        assertEquals( 0, ShortQueryFusion.termCount( "  " ) );
        assertEquals( 0, ShortQueryFusion.termCount( "- / ?" ) );
        assertEquals( 6, ShortQueryFusion.termCount( "how do I set WIP limits" ) );
        assertEquals( 3, ShortQueryFusion.termCount( "C++ vs. Go" ) );
        assertEquals( 0, ShortQueryFusion.termCount( null ) );
    }

    @Test
    void disabledAlwaysPicksNormal() {
        assertSame( NORMAL, ShortQueryFusion.disabled().pick( "WIP limit", NORMAL ) );
        assertSame( NORMAL, new ShortQueryFusion( false, 3, SHORT ).pick( "WIP limit", NORMAL ) );
    }

    @Test
    void oneToThreeTermsPickTheShortFuser() {
        final ShortQueryFusion f = new ShortQueryFusion( true, 3, SHORT );
        assertSame( SHORT, f.pick( "WIP", NORMAL ) );
        assertSame( SHORT, f.pick( "WIP limit", NORMAL ) );
        assertSame( SHORT, f.pick( "the WIP limit", NORMAL ) );
    }

    @Test
    void fourTermsPickNormal() {
        assertSame( NORMAL, new ShortQueryFusion( true, 3, SHORT ).pick( "what is a WIP", NORMAL ) );
    }

    @Test
    void zeroTermsPickNormal() {
        final ShortQueryFusion f = new ShortQueryFusion( true, 3, SHORT );
        assertSame( NORMAL, f.pick( "- / ?", NORMAL ) );
        assertSame( NORMAL, f.pick( "", NORMAL ) );
    }
}
