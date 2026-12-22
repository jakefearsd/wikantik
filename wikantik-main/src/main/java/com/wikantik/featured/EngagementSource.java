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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;

/**
 * Pages ranked by reader engagement. Holds the last ranking (top 100) and the settings it was computed with, so
 * {@link #rank} touches the database only on first use or when the settings change.
 */
public final class EngagementSource implements CurationSource {

    private static final Logger LOG = LogManager.getLogger( EngagementSource.class );
    private static final int CACHE_SIZE = 100;

    /** The ranking query; {@code EngagementRanking::rank} fits it. */
    @FunctionalInterface
    public interface RankingFn {
        List< String > rank( String siteHost, int days, String metric, int minVisitors, int limit );
    }

    private final RankingFn fn;
    private final String siteHost;
    // Both guarded by this; always replaced together.
    private List< String > cached;
    private EngagementSettings cachedSettings;

    public EngagementSource( final RankingFn fn, final String siteHost ) {
        this.fn = fn;
        this.siteHost = siteHost;
    }

    @Override
    public String name() {
        return "engagement";
    }

    @Override
    public synchronized List< String > rank( final CurationConfig config, final int limit ) {
        final EngagementSettings wanted = config.engagement();
        if ( cached == null || !wanted.equals( cachedSettings ) ) {
            compute( wanted );
        }
        return cached.subList( 0, Math.min( Math.max( 0, limit ), cached.size() ) );
    }

    /** Recomputes the ranking with the given settings. A failing query is logged and caches an empty ranking until the next refresh or settings change. */
    public synchronized void refresh( final EngagementSettings settings ) {
        compute( settings );
    }

    private void compute( final EngagementSettings s ) {
        List< String > result;
        try {
            result = List.copyOf( fn.rank( siteHost, s.days(), s.metric(), s.minVisitors(), CACHE_SIZE ) );
        } catch( final RuntimeException e ) {
            LOG.warn( "Featured: engagement ranking failed (days={}, metric={}): {}", s.days(), s.metric(), e.getMessage(), e );
            result = List.of();
        }
        cached = result;
        cachedSettings = s;
    }
}
