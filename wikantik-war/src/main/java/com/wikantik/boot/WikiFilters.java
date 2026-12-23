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
package com.wikantik.boot;

import com.wikantik.http.filter.CacheHeaderFilter;
import com.wikantik.http.filter.SessionCookiePolicyFilter;
import com.wikantik.observability.BackpressureFilter;
import com.wikantik.observability.InternalNetworkFilter;
import com.wikantik.observability.RateLimitFilter;
import com.wikantik.observability.RequestCorrelationFilter;
import com.wikantik.observability.RequestMetricsFilter;
import com.wikantik.rest.BuildVersionFilter;
import com.wikantik.rest.HaRoleFilter;
import com.wikantik.rest.SpaRoutingFilter;
import com.wikantik.rest.WikiPageFormatFilter;
import com.wikantik.ui.WikiServletFilter;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;

/**
 * Every filter, those of {@link SecurityConfig} in three places. <strong>The order of the calls is the order of the chain.</strong>
 * The access filters of the MCP and tool servers come after all of these; their own listeners add them.
 *
 * <p>{@code ContainerSurfaceTest} compares the result with {@code src/main/surface/container-surface.json}; an intended
 * change edits both.</p>
 */
final class WikiFilters {

    private WikiFilters() {
    }

    static void register( final ServletContext context, final SecurityConfig.Positions security ) {
        // Lease mode: a container that is not the active writer answers 503 + Retry-After to everything but health,
        // readiness, drain, metrics and /admin/ha. First, so a standby does no work for a request it will refuse.
        add( context, "HaRoleFilter", HaRoleFilter.class, "/*" );
        // A request id on every log line.
        add( context, "RequestCorrelationFilter", RequestCorrelationFilter.class, "/*" );
        // Logs an ERROR when JSESSIONID leaves with SameSite=Strict or none, which causes random logouts. This far out
        // so it sees the container's final Set-Cookie.
        add( context, "SessionCookiePolicyFilter", SessionCookiePolicyFilter.class, "/*" );
        // Health, drain and metrics answer only to private networks.
        add( context, "InternalNetworkFilter", InternalNetworkFilter.class,
                "/api/health", "/api/health/ready", "/api/health/drain", "/metrics" );
        // Admission control: over WIKANTIK_MAX_INFLIGHT_REQUESTS (default 390, which must stay below
        // server.tomcat.threads.max or it can never fire) a request gets 503 at once. After correlation, so a refused
        // request still has an id; before anything expensive.
        add( context, "BackpressureFilter", BackpressureFilter.class, "/*" );
        // Request durations for Prometheus.
        add( context, "RequestMetricsFilter", RequestMetricsFilter.class,
                "/api/*", "/wiki/*", "/admin/*", "/tools/*", "/wikantik-admin-mcp", "/wikantik-admin-mcp/*",
                "/knowledge-mcp", "/knowledge-mcp/*" );
        // Per client address, tiers in the filter. After the metrics, so 429s are measured; before sign-in, so refusing
        // costs no database work.
        add( context, "RateLimitFilter", RateLimitFilter.class, "/api/*", "/id/*", "/export/*", "/sparql" );
        // Who is it, and may they come in?
        add( context, "springSecurityFilterChain", security.access() );
        // Immutable for hashed assets, no-store for index.html.
        add( context, "CacheHeaderFilter", CacheHeaderFilter.class, "/*" );
        // Lets the frontend notice a redeployment.
        add( context, "BuildVersionFilter", BuildVersionFilter.class, "/api/*", "/admin/*" );
        // The response headers OWASP recommends.
        add( context, "securityHeaders", security.headers() );
        // The filters that answer without calling the rest of the chain. They stay after the header filters, or their
        // pages would go out without those headers.
        add( context, "WikiPageFormatFilter", WikiPageFormatFilter.class, "/wiki/*" );
        // The frontend's routes. The container resolves "/" to its welcome file /index.html before it matches filters,
        // so that path is mapped too.
        add( context, "SpaRoutingFilter", SpaRoutingFilter.class,
                "/wiki/*", "/edit/*", "/diff/*", "/admin", "/admin/*", "/search", "/graph", "/page-graph",
                "/preferences", "/me/mentions", "/reset-password", "/change-password", "/login", "/", "/index.html" )
                .setAsyncSupported( false );
        // Creates the wiki session; /attach/* needs it.
        add( context, "WikiServletFilter", WikiServletFilter.class, "/attach/*" ).setAsyncSupported( false );
        // Last.
        add( context, "csrfProtection", security.csrf() );
    }

    /** Requests only (no forwards or error dispatches), and asynchronous unless the caller says otherwise. */
    private static FilterRegistration.Dynamic add( final ServletContext context, final String name,
                                                   final Class< ? extends Filter > type, final String... patterns ) {
        return map( name, context.addFilter( name, type ), patterns );
    }

    /** One of the places of Spring Security. It sees every request and picks the filters for it by itself. */
    private static void add( final ServletContext context, final String name, final SecurityChains chains ) {
        map( name, context.addFilter( name, chains ), "/*" );
    }

    private static FilterRegistration.Dynamic map( final String name, final FilterRegistration.Dynamic filter, final String... patterns ) {
        if ( filter == null ) {
            throw new IllegalStateException( "Filter registered twice: " + name );
        }
        filter.setAsyncSupported( true );
        filter.addMappingForUrlPatterns( null, true, patterns );
        return filter;
    }
}
