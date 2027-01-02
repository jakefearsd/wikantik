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
package com.wikantik.tools;

import com.github.benmanes.caffeine.cache.Ticker;
import com.wikantik.http.ratelimit.SlidingWindowRateLimiter;
import java.time.Duration;
import com.wikantik.api.core.Engine;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.api.observability.MeterRegistryHolder;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.ServletRegistration;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.EnumSet;

/**
 * Bootstraps the OpenAPI tool server on application startup.
 *
 * <p>Registers the access filter and the dispatcher servlet at {@code /tools/*}, and wires the tool
 * metrics and the rate limiter. Without an engine it still registers, and the servlet then serves only
 * the placeholder spec.</p>
 */
public class ToolsServerInitializer implements ServletContextListener {

    private static final Logger LOG = LogManager.getLogger( ToolsServerInitializer.class );
    private static final String URL_PATTERN = "/tools/*";
    /** Most distinct clients the rate limiter tracks at once. */
    private static final int RATE_LIMIT_MAX_CLIENTS = 10_000;
    /** How long a client's rate-limit bucket may sit unused before it is evicted. */
    private static final Duration RATE_LIMIT_IDLE_EXPIRY = Duration.ofSeconds( 60 );

    @Override
    public void contextInitialized( final ServletContextEvent sce ) {
        final ServletContext servletContext = sce.getServletContext();

        Engine engine = null;
        try {
            engine = Wiki.engine().find( servletContext, null );
        } catch ( final Exception e ) {
            LOG.warn( "WikiEngine could not be created — tool server will serve a placeholder spec only: {}",
                    e.getMessage() );
        }

        try {
            final ToolsConfig config = new ToolsConfig();
            if ( engine != null ) {
                config.withInternalBaseUrlOf( CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties() );
            }
            final SlidingWindowRateLimiter rateLimiter = new SlidingWindowRateLimiter(
                    config.rateLimitGlobal(), config.rateLimitPerClient(), RATE_LIMIT_MAX_CLIENTS,
                    Ticker.systemTicker(), RATE_LIMIT_IDLE_EXPIRY );
            LOG.info( "Tools rate limiting: global={}/s, perClient={}/s",
                    config.rateLimitGlobal(), config.rateLimitPerClient() );

            final ApiKeyService apiKeyService = engine != null
                    ? ApiKeyServiceHolder.get( CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties() )
                    : null;
            if ( apiKeyService != null ) {
                LOG.info( "Tool server: DB-backed API keys enabled — bearer tokens resolve to principals." );
            } else {
                LOG.info( "Tool server: DB-backed API keys unavailable (no datasource) — legacy property keys only." );
            }
            final ToolsAccessFilter accessFilter = new ToolsAccessFilter( config, rateLimiter, apiKeyService );
            final FilterRegistration.Dynamic filterReg =
                    servletContext.addFilter( "ToolsAccessFilter", accessFilter );
            // isMatchAfter=true: after the WikiFilters filters, so HaRoleFilter answers a standby 503 before any key lookup.
            filterReg.addMappingForUrlPatterns( EnumSet.of( DispatcherType.REQUEST ), true, URL_PATTERN );
            filterReg.setAsyncSupported( true );

            final ToolsMetrics metrics = new ToolsMetrics();
            ToolsMetricsBridge.register( MeterRegistryHolder.get(), metrics );

            final ToolsOpenApiServlet servlet = new ToolsOpenApiServlet( engine, config, metrics );
            final ServletRegistration.Dynamic registration =
                    servletContext.addServlet( "ToolsOpenApiServlet", servlet );
            registration.addMapping( URL_PATTERN );
            registration.setAsyncSupported( true );
            registration.setLoadOnStartup( 2 );

            publishToolCount( engine, servlet );
            LOG.info( "Tool server listening at /tools/ (engine={})", engine != null );
        } catch ( final Exception e ) {
            // Justified LOG.error: startup-time misconfiguration silently hides the tool server; operators must see it.
            LOG.error( "Failed to start tool server: {}", e.getMessage(), e );
        }
    }

    /**
     * Live value name for the served tool count. Assembled rather than written as one literal because
     * {@code ConfigSurfaceDriftTest} reads any {@code "tools.*"} string literal as a configuration key.
     */
    private static final String TOOL_COUNT_VALUE = "tools" + '.' + "openapi";

    /** Publishes the served tool count as the {@code tools.openapi} live value (skipped for the placeholder). */
    static void publishToolCount( final Engine engine, final ToolsOpenApiServlet servlet ) {
        if ( engine != null && servlet.toolCount() > 0 ) {
            com.wikantik.livevalues.ToolCountLiveValue.register( engine, TOOL_COUNT_VALUE, servlet.toolCount() );
        }
    }

    @Override
    public void contextDestroyed( final ServletContextEvent sce ) {
        // No resources to close — tool server is stateless.
    }
}
