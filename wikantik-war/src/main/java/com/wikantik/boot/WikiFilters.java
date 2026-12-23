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

import com.wikantik.http.filter.CORPFilter;
import com.wikantik.http.filter.CSPFilter;
import com.wikantik.http.filter.CacheHeaderFilter;
import com.wikantik.http.filter.ClearSiteDataFilter;
import com.wikantik.http.filter.ClickJackFilter;
import com.wikantik.http.filter.ContentTypeOptionsFilter;
import com.wikantik.http.filter.CrossDomainFilter;
import com.wikantik.http.filter.CsrfProtectionFilter;
import com.wikantik.http.filter.ReferrerPolicyFilter;
import com.wikantik.http.filter.STSFilter;
import com.wikantik.http.filter.SessionCookiePolicyFilter;
import com.wikantik.http.filter.XRobotsTagFilter;
import com.wikantik.observability.BackpressureFilter;
import com.wikantik.observability.InternalNetworkFilter;
import com.wikantik.observability.RateLimitFilter;
import com.wikantik.observability.RequestCorrelationFilter;
import com.wikantik.observability.RequestMetricsFilter;
import com.wikantik.rest.AdminAuthFilter;
import com.wikantik.rest.AttachmentApiKeyFilter;
import com.wikantik.rest.BasicAuthFilter;
import com.wikantik.rest.BuildVersionFilter;
import com.wikantik.rest.HaRoleFilter;
import com.wikantik.rest.MustChangePasswordFilter;
import com.wikantik.rest.RememberMeAuthFilter;
import com.wikantik.rest.SpaRoutingFilter;
import com.wikantik.rest.WikiPageFormatFilter;
import com.wikantik.scim.ScimAccessFilter;
import com.wikantik.ui.WikiServletFilter;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;

/**
 * Every filter. <strong>The order of the calls is the order of the chain.</strong>
 * The access filters of the MCP and tool servers come after all of these; their own listeners add them.
 *
 * <p>{@code ContainerSurfaceTest} compares the result with {@code src/main/surface/container-surface.json}; an intended
 * change edits both.</p>
 */
final class WikiFilters {

    /**
     * A backstop against script injection and framing. script-src keeps 'unsafe-inline' because the frontend's shell
     * has an inline recovery script and an inline handler. font-src allows data: because KaTeX embeds the faces of its
     * large delimiters. worker-src allows blob: for the visualisations, frame-src only the YouTube plugin's player.
     */
    private static final String CONTENT_SECURITY_POLICY = "default-src 'self'; "
            + "script-src 'self' 'unsafe-inline'; "
            + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
            + "font-src 'self' data: https://fonts.gstatic.com; "
            + "img-src 'self' data: https:; "
            + "connect-src 'self'; "
            + "worker-src 'self' blob:; "
            + "object-src 'none'; "
            + "base-uri 'self'; "
            + "frame-ancestors 'none'; "
            + "form-action 'self'; "
            + "frame-src https://www.youtube-nocookie.com";

    private WikiFilters() {
    }

    static void register( final ServletContext context ) {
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
        // Authorization: Basic becomes a real wiki login. Before AdminAuthFilter, which checks the signed-in session.
        add( context, "BasicAuthFilter", BasicAuthFilter.class, "/api/*", "/admin/*" );
        // Bearer keys on attachments. Straight after BasicAuthFilter and before the cookie-based filters, which a key
        // request must not depend on.
        add( context, "AttachmentApiKeyFilter", AttachmentApiKeyFilter.class, "/api/attachments/*" );
        // Restores a session from the remember-me cookie. After BasicAuthFilter, because explicit credentials win;
        // before AdminAuthFilter.
        add( context, "RememberMeAuthFilter", RememberMeAuthFilter.class, "/api/*", "/admin/*" );
        // A forced password change blocks everything but /api/auth/*. After RememberMeAuthFilter so restored sessions
        // count.
        add( context, "MustChangePasswordFilter", MustChangePasswordFilter.class, "/api/*", "/admin/*" );
        // /admin/* needs AllPermission.
        add( context, "AdminAuthFilter", AdminAuthFilter.class, "/admin/*" ).setAsyncSupported( false );
        // The SCIM bearer token.
        final FilterRegistration.Dynamic scim =
                add( context, "ScimAccessFilter", ScimAccessFilter.class, "/scim/v2/*" );
        scim.setAsyncSupported( false );
        scim.setInitParameter( "wikantik.scim.token", "" );
        // Immutable for hashed assets, no-store for index.html.
        add( context, "CacheHeaderFilter", CacheHeaderFilter.class, "/*" );
        // Lets the frontend notice a redeployment.
        add( context, "BuildVersionFilter", BuildVersionFilter.class, "/api/*", "/admin/*" );
        // From here on, response headers OWASP recommends. COEPFilter is left out on purpose: require-corp would block
        // the YouTube player, and nothing here needs cross-origin isolation.
        add( context, "CORPFilter", CORPFilter.class, "/*" );
        add( context, "ClearSiteDataFilter", ClearSiteDataFilter.class, "/api/auth/logout" ).setAsyncSupported( false );
        add( context, "ContentTypeOptionsFilter", ContentTypeOptionsFilter.class, "/*" );
        // noindex on the API only: Google may fetch /api/pages/ while it renders a page, but must not index the JSON.
        add( context, "XRobotsTagFilter", XRobotsTagFilter.class, "/api/*" );
        add( context, "CrossDomainFilter", CrossDomainFilter.class, "/*" );
        add( context, "ReferrerPolicyFilter", ReferrerPolicyFilter.class, "/*" );
        add( context, "STSFilter", STSFilter.class, "/*" );
        add( context, "CSPFilter", CSPFilter.class, "/*" ).setInitParameter( "CSPValue", CONTENT_SECURITY_POLICY );
        // For browsers that do not know the policy's frame-ancestors.
        add( context, "ClickJackFilter", ClickJackFilter.class, "/*" ).setInitParameter( "mode", "DENY" );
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
        add( context, "CsrfProtectionFilter", CsrfProtectionFilter.class, "/*" );
    }

    /** Requests only (no forwards or error dispatches), and asynchronous unless the caller says otherwise. */
    private static FilterRegistration.Dynamic add( final ServletContext context, final String name,
                                                   final Class< ? extends Filter > type, final String... patterns ) {
        final FilterRegistration.Dynamic filter = context.addFilter( name, type );
        if ( filter == null ) {
            throw new IllegalStateException( "Filter registered twice: " + name );
        }
        filter.setAsyncSupported( true );
        filter.addMappingForUrlPatterns( null, true, patterns );
        return filter;
    }
}
