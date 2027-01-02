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
package com.wikantik.rest;

import com.wikantik.analytics.AnalyticsSettings;
import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import com.wikantik.ui.SeoPolicy;
import com.wikantik.util.TextUtil;
import jakarta.servlet.ServletContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;

/**
 * The engine-derived, lazily cached inputs {@link SpaRoutingFilter} and its collaborators share: the resolved
 * {@link Engine}, its parsed {@link SeoPolicy} and its {@link AnalyticsSettings}. They are resolved on first use
 * because the filter is constructed before the engine finishes starting; once resolved they are cached (engine
 * properties do not change at runtime). Logs under the filter's logger name.
 */
final class SpaEngineAccess {

    private static final Logger LOG = LogManager.getLogger( SpaRoutingFilter.class );

    private volatile ServletContext servletContext;
    private volatile Engine engine;
    private volatile SeoPolicy seoPolicy;
    private volatile Engine seoPolicyEngine;
    private volatile AnalyticsSettings analytics;
    private volatile Boolean designSystem;

    void init( final ServletContext servletContext ) {
        this.servletContext = servletContext;
    }

    void setEngine( final Engine e ) {
        this.engine = e;
    }

    void setAnalytics( final AnalyticsSettings settings ) {
        this.analytics = settings;
    }

    /**
     * Lazily resolve the {@link Engine}. The filter may be constructed before
     * WikiEngine completes initialization (filter {@code init()} runs early in
     * the servlet context startup sequence), so we defer the lookup until the
     * first request and cache the result.
     */
    Engine resolveEngine() {
        Engine e = engine;
        if ( e == null && servletContext != null ) {
            try {
                e = Wiki.engine().find( servletContext, null );
                if ( e != null ) {
                    engine = e;
                }
            } catch ( final RuntimeException ex ) {
                LOG.warn( "SpaRoutingFilter: engine lookup failed, semantic head will be skipped: {}",
                        ex.getMessage() );
            }
        }
        return e;
    }

    /** The SEO policy (noindex clusters, gone pages) for {@code eng}, parsed once per engine. */
    SeoPolicy seoPolicy( final Engine eng ) {
        if ( seoPolicyEngine != eng || seoPolicy == null ) {
            seoPolicy = SeoPolicy.fromProperties( eng.getWikiProperties() );
            seoPolicyEngine = eng;
        }
        return seoPolicy;
    }

    /** Engine properties do not change at runtime, so the settings are parsed once. */
    AnalyticsSettings analyticsSettings() {
        AnalyticsSettings a = analytics;
        if ( a == null ) {
            final Engine eng = resolveEngine();
            if ( eng == null ) {
                return AnalyticsSettings.disabled();
            }
            a = AnalyticsSettings.from( eng.getWikiProperties() );
            analytics = a;
        }
        return a;
    }

    /** Whether the wiki is drawn with the design system ({@code wikantik.ui.designSystem}); off until the engine is there. */
    boolean designSystem() {
        Boolean on = designSystem;
        if ( on == null ) {
            final Engine eng = resolveEngine();
            if ( eng == null ) {
                return false;
            }
            final Properties props = eng.getWikiProperties();
            on = props != null && TextUtil.getBooleanProperty( props, CapabilitiesResource.PROP_DESIGN_SYSTEM, false );
            designSystem = on;
        }
        return on;
    }
}
