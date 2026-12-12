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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The curated ids first, then the engagement ids not already present. */
public final class CuratedThenEngagementSource implements CurationSource {

    private final CuratedSource curated;
    private final EngagementSource engagement;

    public CuratedThenEngagementSource( final CuratedSource curated, final EngagementSource engagement ) {
        this.curated = curated;
        this.engagement = engagement;
    }

    @Override
    public String name() {
        return "curated_then_engagement";
    }

    @Override
    public List< String > rank( final CurationConfig config, final int limit ) {
        final Set< String > ids = new LinkedHashSet<>( curated.rank( config, limit ) );
        ids.addAll( engagement.rank( config, limit ) );
        final List< String > all = new ArrayList<>( ids );
        return all.subList( 0, Math.min( Math.max( 0, limit ), all.size() ) );
    }
}
