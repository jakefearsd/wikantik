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
package com.wikantik.featured;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EngagementSourceTest {

    private static CurationConfig config( final EngagementSettings s ) {
        return new CurationConfig( "engagement", List.of(), s, null, null );
    }

    @Test
    void rankIsComputedOnceUntilRefresh() {
        final AtomicInteger calls = new AtomicInteger();
        final EngagementSource src = new EngagementSource(
                ( host, days, metric, min, limit ) -> {
                    calls.incrementAndGet();
                    return List.of( "a", "b", "c" );
                }, "wiki.example.com" );
        final CurationConfig cfg = config( EngagementSettings.defaults() );

        assertEquals( List.of( "a", "b" ), src.rank( cfg, 2 ) );
        assertEquals( List.of( "a", "b", "c" ), src.rank( cfg, 100 ) );
        assertEquals( 1, calls.get() );

        src.refresh( EngagementSettings.defaults() );
        assertEquals( 2, calls.get() );

        src.rank( config( new EngagementSettings( 7, "visitors", 1 ) ), 10 );
        assertEquals( 3, calls.get() );
        src.rank( config( new EngagementSettings( 7, "visitors", 1 ) ), 10 );
        assertEquals( 3, calls.get() );
    }

    @Test
    void failureLeavesEmptyList() {
        final EngagementSource src = new EngagementSource(
                ( host, days, metric, min, limit ) -> { throw new IllegalStateException( "db down" ); }, "h" );
        assertEquals( List.of(), src.rank( config( EngagementSettings.defaults() ), 10 ) );
    }
}
