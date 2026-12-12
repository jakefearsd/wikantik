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

import java.util.Set;

/** Reader-engagement window and threshold used to pick featured pages. */
public record EngagementSettings( int days, String metric, int minVisitors ) {

    private static final Set< String > METRICS = Set.of( "reading", "visitors" );

    public EngagementSettings {
        if ( days < 1 || days > 90 ) {
            throw new IllegalArgumentException( "days must be 1-90" );
        }
        if ( metric == null || !METRICS.contains( metric ) ) {
            throw new IllegalArgumentException( "metric must be reading or visitors" );
        }
        if ( minVisitors < 0 ) {
            throw new IllegalArgumentException( "minVisitors must be 0 or more" );
        }
    }

    public static EngagementSettings defaults() {
        return new EngagementSettings( 28, "reading", 3 );
    }
}
