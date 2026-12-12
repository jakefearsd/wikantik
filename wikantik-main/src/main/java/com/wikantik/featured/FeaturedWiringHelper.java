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

import com.wikantik.WikiEngine;
import com.wikantik.analytics.AnalyticsSettings;
import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.audit.AuditService;
import com.wikantik.content.PageRenamer;
import com.wikantik.event.PageLifecycleListener;
import com.wikantik.filters.FilterManager;
import com.wikantik.insights.readers.EngagementRanking;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.livevalues.LiveValuesStructuralIndexService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.Map;
import java.util.Properties;

/**
 * Builds the Featured subsystem: store, catalog over the live structural index, sources, selection, the
 * invalidation listener and the engagement timer; registers {@link FeaturedSelection} on the engine.
 */
public final class FeaturedWiringHelper {

    private static final Logger LOG = LogManager.getLogger( FeaturedWiringHelper.class );
    static final String PROP_REFRESH_HOURS = "wikantik.featured.engagement.refreshHours";

    private FeaturedWiringHelper() {}

    /** Strong reference holder: WikiEventManager keeps listeners weakly. */
    public record Wired( FeaturedSelection selection, PageLifecycleListener listener,
                         FeaturedEngagementScheduler scheduler ) {}

    /** @return the wired holder, or null when there is no datasource */
    public static Wired wire( final Engine engine, final Properties props, final DataSource ds,
                              final StructuralIndexService rawIndex, final PageManager pm, final FilterManager fm,
                              final PageRenamer renamer ) {
        if ( ds == null ) {
            LOG.info( "featured pages skipped (no datasource)" );
            return null;
        }
        final Jdbc jdbc = new Jdbc( ds );
        final StructuralIndexService liveIndex = LiveValuesStructuralIndexService.decorate( rawIndex, engine );
        final EngagementRanking ranking = new EngagementRanking( jdbc, Clock.systemUTC() );
        final EngagementSource engagement = new EngagementSource( ranking::rank, AnalyticsSettings.siteHostOf( props ) );
        final CuratedSource curated = new CuratedSource();
        final Map< String, CurationSource > sources = Map.of(
                "curated", curated,
                "engagement", engagement,
                "curated_then_engagement", new CuratedThenEngagementSource( curated, engagement ) );
        final FeaturedSelection selection = new FeaturedSelection( new JdbcFeaturedCurationStore( jdbc ),
                new EnginePageCatalog( engine, liveIndex ), sources, auditSink( engine ) );
        final PageLifecycleListener listener = registerInvalidation( selection, pm, fm, renamer );
        final FeaturedEngagementScheduler scheduler =
                new FeaturedEngagementScheduler( selection, intProp( props, PROP_REFRESH_HOURS, 24 ) );
        scheduler.start();
        if ( engine instanceof WikiEngine we ) {
            we.setManager( FeaturedSelection.class, selection );
            we.setManager( FeaturedEngagementScheduler.class, scheduler );
        }
        LOG.info( "featured pages wired" );
        return new Wired( selection, listener, scheduler );
    }

    /** The engine's Featured selection, or null when none is wired. */
    public static FeaturedSelection serviceOf( final Engine engine ) {
        return engine instanceof WikiEngine we ? we.serviceRegistry().get( FeaturedSelection.class ) : null;
    }

    /** Audit is built after the datasource boot, so it is looked up on each use; a missing service drops the entry. */
    private static java.util.function.Consumer< com.wikantik.audit.AuditEntry > auditSink( final Engine engine ) {
        return entry -> {
            final AuditService audit = engine instanceof WikiEngine we ? we.getAuditService() : null;
            if ( audit != null ) {
                audit.record( entry );
            }
        };
    }

    /** Registers a listener that drops the cached selection on any save, delete or rename. */
    static PageLifecycleListener registerInvalidation( final FeaturedSelection selection, final PageManager pm,
                                                       final FilterManager fm, final PageRenamer renamer ) {
        return new InvalidationListener( selection, pm, fm, renamer );
    }

    private static final class InvalidationListener extends PageLifecycleListener {
        private final FeaturedSelection selection;

        InvalidationListener( final FeaturedSelection selection, final PageManager pm, final FilterManager fm,
                              final PageRenamer renamer ) {
            this.selection = selection;
            listenTo( pm, fm, renamer );
        }

        @Override protected void onSaved( final String page ) { selection.invalidate(); }
        @Override protected void onDeleted( final String page ) { selection.invalidate(); }
        @Override protected void onRenamed( final String from, final String to ) { selection.invalidate(); }
        @Override protected String label() { return "featured"; }
    }

    private static int intProp( final Properties props, final String key, final int dflt ) {
        final String raw = props.getProperty( key );
        if ( raw == null || raw.isBlank() ) {
            return dflt;
        }
        try {
            return Integer.parseInt( raw.trim() );
        } catch ( final NumberFormatException e ) {
            LOG.warn( "{}='{}' is not an integer; using {}", key, raw, dflt );
            return dflt;
        }
    }
}
