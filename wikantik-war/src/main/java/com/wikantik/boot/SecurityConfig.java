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
import com.wikantik.http.filter.ClearSiteDataFilter;
import com.wikantik.http.filter.ClickJackFilter;
import com.wikantik.http.filter.ContentTypeOptionsFilter;
import com.wikantik.http.filter.CrossDomainFilter;
import com.wikantik.http.filter.CsrfProtectionFilter;
import com.wikantik.http.filter.ReferrerPolicyFilter;
import com.wikantik.http.filter.STSFilter;
import com.wikantik.http.filter.XRobotsTagFilter;
import com.wikantik.rest.AdminAuthFilter;
import com.wikantik.rest.AttachmentApiKeyFilter;
import com.wikantik.rest.BriefingApiKeyFilter;
import com.wikantik.rest.BasicAuthFilter;
import com.wikantik.rest.MustChangePasswordFilter;
import com.wikantik.rest.PinsApiKeyFilter;
import com.wikantik.rest.RememberMeAuthFilter;
import com.wikantik.rest.ServiceTokenFilter;
import com.wikantik.scim.ScimAccessFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;

import java.util.List;

/**
 * The checks on every request, as Spring Security filter chains. A request goes through one chain of each position,
 * the first whose pattern matches; within a chain the order is the order of the calls. The rules themselves are in the
 * wiki's own filters.
 *
 * <p>{@code HttpSecurity} is not used, because everything it adds would change an answer: a session at sign-in, its own
 * headers, a CSRF token, saved requests, {@code /logout}, an anonymous user. {@code @EnableWebSecurity} is missing for
 * the same reason.</p>
 *
 * <p>{@code ContainerSurfaceTest} compares filters, order and patterns with
 * {@code src/main/surface/container-surface.json}; an intended change edits both. A filter that is in one chain but
 * missing from another whose paths it covers fails there too.</p>
 */
@Configuration( proxyBeanMethods = false )
class SecurityConfig {

    /**
     * A backstop against script injection and framing. script-src keeps 'unsafe-inline' because the frontend's shell
     * has an inline recovery script and an inline handler. font-src allows data: because KaTeX embeds the faces of its
     * large delimiters. worker-src allows blob: for the visualisations, frame-src only the YouTube plugin's player.
     */
    private static final String CONTENT_SECURITY_POLICY = "default-src 'self'; "
            + "script-src 'self' 'unsafe-inline'; "
            + "style-src 'self' 'unsafe-inline'; "
            + "font-src 'self' data:; "
            + "img-src 'self' data: https:; "
            + "connect-src 'self'; "
            + "worker-src 'self' blob:; "
            + "object-src 'none'; "
            + "base-uri 'self'; "
            + "frame-ancestors 'none'; "
            + "form-action 'self'; "
            + "frame-src https://www.youtube-nocookie.com";

    /**
     * The places in the container's chain that Spring Security has. Three, because other filters answer in between: a
     * refusal at sign-in goes out without the headers, as it always has, and a page of the frontend is served before
     * anybody asks for a CSRF token. One bean for the three, since Boot would register each filter bean by itself.
     */
    record Positions( SecurityChains access, SecurityChains headers, SecurityChains csrf ) { }

    @Bean
    Positions security() {
        return new Positions( access(), headers(), csrf() );
    }

    /** Who is it, and may they come in? */
    private static SecurityChains access() {
        // Authorization: Basic becomes a real wiki login. Before AdminAuthFilter, which checks the signed-in session.
        final ChainedFilter basic = ChainedFilter.of( "BasicAuthFilter", new BasicAuthFilter() );
        // Bearer keys on attachments. Straight after BasicAuthFilter and before the cookie-based filters, which a key
        // request must not depend on.
        final ChainedFilter attachmentKey = ChainedFilter.of( "AttachmentApiKeyFilter", new AttachmentApiKeyFilter() );
        // Bearer keys on the session-start briefing; the same place, for the same reason.
        final ChainedFilter briefingKey = ChainedFilter.of( "BriefingApiKeyFilter", new BriefingApiKeyFilter() );
        // A program's access token on two reads; the same place again.
        final ChainedFilter serviceToken = ChainedFilter.of( "ServiceTokenFilter", new ServiceTokenFilter() );
        // Bearer keys holding attest on /api/pins and /api/attestations, and nothing else there: first in its chain, because it answers every
        // other request itself, so no Basic header is tried and no session is made (DPA-01).
        final ChainedFilter pinsKey = ChainedFilter.of( "PinsApiKeyFilter", new PinsApiKeyFilter() );
        // Restores a session from the remember-me cookie. After BasicAuthFilter, because explicit credentials win;
        // before AdminAuthFilter.
        final ChainedFilter rememberMe = ChainedFilter.of( "RememberMeAuthFilter", new RememberMeAuthFilter() );
        // A forced password change blocks everything but /api/auth/*. After RememberMeAuthFilter so restored sessions
        // count.
        final ChainedFilter mustChange = ChainedFilter.of( "MustChangePasswordFilter", new MustChangePasswordFilter() );
        // /admin/* needs AllPermission.
        final ChainedFilter admin = ChainedFilter.of( "AdminAuthFilter", new AdminAuthFilter() ).synchronous();
        // The SCIM bearer token.
        final ChainedFilter scim = ChainedFilter.of( "ScimAccessFilter", new ScimAccessFilter() ).synchronous()
                .with( "wikantik.scim.token", "" );
        // Shows the outcome to Spring.
        final ChainedFilter reader = ChainedFilter.of( "WikiAuthenticationFilter", new WikiAuthenticationFilter() );
        return new SecurityChains(
                chain( "/api/pins/*", pinsKey, basic, rememberMe, mustChange, reader ),
                chain( "/api/attestations", pinsKey, basic, rememberMe, mustChange, reader ),
                chain( "/api/attachments/*", basic, attachmentKey, rememberMe, mustChange, reader ),
                chain( "/api/briefing", basic, briefingKey, rememberMe, mustChange, reader ),
                chain( "/api/pages/*", basic, serviceToken, rememberMe, mustChange, reader ),
                chain( "/api/structure/pages", basic, serviceToken, rememberMe, mustChange, reader ),
                chain( "/api/*", basic, rememberMe, mustChange, reader ),
                chain( "/admin/*", basic, rememberMe, mustChange, admin, reader ),
                chain( "/scim/v2/*", scim, reader ),
                chain( "/*", reader ) );
    }

    /**
     * The response headers OWASP recommends. COEPFilter is left out on purpose: require-corp would block the YouTube
     * player, and nothing here needs cross-origin isolation.
     */
    private static SecurityChains headers() {
        final ChainedFilter resourcePolicy = ChainedFilter.of( "CORPFilter", new CORPFilter() );
        final ChainedFilter clearSiteData = ChainedFilter.of( "ClearSiteDataFilter", new ClearSiteDataFilter() ).synchronous();
        final ChainedFilter contentType = ChainedFilter.of( "ContentTypeOptionsFilter", new ContentTypeOptionsFilter() );
        // noindex on the API only: Google may fetch /api/pages/ while it renders a page, but must not index the JSON.
        final ChainedFilter robots = ChainedFilter.of( "XRobotsTagFilter", new XRobotsTagFilter() );
        final ChainedFilter crossDomain = ChainedFilter.of( "CrossDomainFilter", new CrossDomainFilter() );
        final ChainedFilter referrer = ChainedFilter.of( "ReferrerPolicyFilter", new ReferrerPolicyFilter() );
        final ChainedFilter transport = ChainedFilter.of( "STSFilter", new STSFilter() );
        final ChainedFilter policy = ChainedFilter.of( "CSPFilter", new CSPFilter() ).with( "CSPValue", CONTENT_SECURITY_POLICY );
        // For browsers that do not know the policy's frame-ancestors.
        final ChainedFilter framing = ChainedFilter.of( "ClickJackFilter", new ClickJackFilter() ).with( "mode", "DENY" );
        return new SecurityChains(
                chain( "/api/auth/logout", resourcePolicy, clearSiteData, contentType, robots, crossDomain, referrer, transport,
                        policy, framing ),
                chain( "/api/*", resourcePolicy, contentType, robots, crossDomain, referrer, transport, policy, framing ),
                chain( "/*", resourcePolicy, contentType, crossDomain, referrer, transport, policy, framing ) );
    }

    /** Was the request sent by one of the wiki's own pages? */
    private static SecurityChains csrf() {
        return new SecurityChains( chain( "/*", ChainedFilter.of( "CsrfProtectionFilter", new CsrfProtectionFilter() ) ) );
    }

    private static SecurityFilterChain chain( final String pattern, final ChainedFilter... filters ) {
        return new DefaultSecurityFilterChain( new ContainerPatterns( List.of( pattern ) ), filters );
    }
}
