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

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** The Featured curation config: where featured pages come from, the curated list and engagement settings. */
public record CurationConfig( String source, List< CuratedEntry > curated, EngagementSettings engagement,
                              String updatedBy, Instant updatedAt ) {

    public static final Set< String > SOURCES = Set.of( "curated", "engagement", "curated_then_engagement" );

    public CurationConfig {
        if ( source == null || !SOURCES.contains( source ) ) {
            throw new IllegalArgumentException( "source must be one of " + SOURCES );
        }
        curated = curated == null ? List.of() : List.copyOf( curated );
        engagement = engagement == null ? EngagementSettings.defaults() : engagement;
    }

    public static CurationConfig defaults() {
        return new CurationConfig( "curated_then_engagement", List.of(), EngagementSettings.defaults(), null, null );
    }
}
