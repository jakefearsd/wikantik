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
package com.wikantik.http.filter;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;


/**
 * CSRF protection Filter which uses the synchronizer token pattern – an anti-CSRF token is created and stored in the
 * user session and in a hidden field on subsequent form submits. At every submit the server checks the token from the
 * session matches the one submitted from the form.
 *
 * <p>Only state-changing methods ({@link #isStateChanging}) are checked, and these are exempt: the two MCP endpoints,
 * {@code /tools/*}, {@code /sso/callback}, {@code /sso/backchannel}, and any request with an
 * {@code Authorization: Bearer} header. Of the rest, REST endpoints ({@link #isRestApiEndpoint}) are protected by an {@code Origin} check against the request's own origin
 * and {@link #PROP_ALLOWED_ORIGINS} (refused with a JSON 403); everything else needs a valid {@link #ANTICSRF_PARAM}
 * parameter or is redirected to the Forbidden page.</p>
 */
public class CsrfProtectionFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( CsrfProtectionFilter.class );

    /** Name of the request parameter that carries the session's anti-CSRF token. */
    public static final String ANTICSRF_PARAM = "X-XSRF-TOKEN";

    /** Property listing comma-separated browser origins that are allowed to submit state-changing requests. */
    public static final String PROP_ALLOWED_ORIGINS = "wikantik.cors.allowedOrigins";

    /** {@inheritDoc} */
    @Override
    public void init( final FilterConfig filterConfig ) {
    }

    /** {@inheritDoc} */
    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response, final FilterChain chain ) throws IOException, ServletException {
        final HttpServletRequest httpRequest = ( HttpServletRequest ) request;
        if( isStateChanging( httpRequest ) && !isMcpEndpoint( httpRequest ) && !isToolsEndpoint( httpRequest )
                && !hasBearerAuth( httpRequest ) && !isSsoCallbackEndpoint( httpRequest )
                && !isSsoBackChannelEndpoint( httpRequest ) ) {
            final Engine engine = Wiki.engine().find( request.getServletContext(), null );
            final String allowedOrigins = engine.getWikiProperties().getProperty( PROP_ALLOWED_ORIGINS, "" );

            if( isRestApiEndpoint( httpRequest ) ) {
                // REST endpoints use JSON and rely on Origin validation, not on the CSRF token.
                if( !isOriginAllowed( httpRequest, allowedOrigins ) ) {
                    // 4xx-class: caller-supplied Origin doesn't pass the whitelist.
                    LOG.warn( "Rejected state-changing request from Origin '{}' for {}",
                              httpRequest.getHeader( "Origin" ), describePath( httpRequest ) );
                    refuseCrossOrigin( ( HttpServletResponse ) response );
                    return;
                }
            } else {
                final Session session = Wiki.session().find( engine, httpRequest );
                if( !requestContainsValidCsrfToken( request, session ) ) {
                    // 4xx-class: caller didn't present a valid CSRF token. Routine
                    // for misconfigured clients probing the wrong path; not a server error.
                    LOG.warn( "Incorrect {} param with value '{}' received for {}",
                              ANTICSRF_PARAM, request.getParameter( ANTICSRF_PARAM ), describePath( httpRequest ) );
                    ( ( HttpServletResponse ) response ).sendRedirect( "/error/Forbidden.html" );
                    return;
                }
            }
        }
        chain.doFilter( request, response );
    }

    /**
     * The REST refusal is JSON like every other REST error. {@code sendError} would hand the response to the container's
     * 403 error page, which is the static HTML Forbidden page (licence comment included) with no machine-readable body.
     */
    private static void refuseCrossOrigin( final HttpServletResponse response ) throws IOException {
        response.setStatus( HttpServletResponse.SC_FORBIDDEN );
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );
        response.getWriter().write( "{\"error\":true,\"status\":403,\"message\":\"Cross-origin request refused\"}" );
    }

    private static boolean requestContainsValidCsrfToken( final ServletRequest request, final Session session ) {
        return session.antiCsrfToken().equals( request.getParameter( ANTICSRF_PARAM ) );
    }

    /**
     * State-changing HTTP methods that need CSRF / origin protection: POST, PUT, DELETE, PATCH.
     * Safe methods (GET/HEAD/OPTIONS) must not be included — they are idempotent by RFC and
     * adding checks to them would break static-resource fetches.
     */
    static boolean isStateChanging( final HttpServletRequest request ) {
        final String method = request.getMethod();
        if( method == null ) {
            return false;
        }
        return "POST".equalsIgnoreCase( method )
                || "PUT".equalsIgnoreCase( method )
                || "DELETE".equalsIgnoreCase( method )
                || "PATCH".equalsIgnoreCase( method );
    }

    /**
     * True when the request is safe to accept as a state-changing request:
     * <ul>
     *   <li>No {@code Origin} header — non-browser client (curl, server-to-server).</li>
     *   <li>{@code Origin} equals the request's own scheme+host — same-origin, which
     *       browsers send on POST/PUT/DELETE/PATCH since Chrome 76 / Firefox 71.
     *       Same-origin can never be a CSRF attack, so it's always allowed, even
     *       when the whitelist is empty.</li>
     *   <li>{@code Origin} matches one of the comma-separated entries in
     *       {@code allowedOrigins}.</li>
     * </ul>
     * Any other browser-origin is rejected. An empty whitelist rejects cross-origin.
     */
    static boolean isOriginAllowed( final HttpServletRequest request, final String allowedOrigins ) {
        final String origin = request.getHeader( "Origin" );
        if( origin == null || origin.isEmpty() ) {
            return true;
        }
        if( isSameOrigin( request, origin ) ) {
            return true;
        }
        if( allowedOrigins == null || allowedOrigins.isEmpty() ) {
            return false;
        }
        for( final String candidate : allowedOrigins.split( "," ) ) {
            if( origin.equalsIgnoreCase( candidate.trim() ) ) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when {@code origin} exactly equals the request's own {@code scheme://host[:port]}.
     * Uses the {@code Host} header (which browsers always include with the port for
     * non-default ports) plus {@code request.getScheme()}. Comparison is exact and
     * case-insensitive — no prefix matching, so {@code http://localhost:8080.evil.com}
     * does not masquerade as same-origin when the server is {@code http://localhost:8080}.
     */
    static boolean isSameOrigin( final HttpServletRequest request, final String origin ) {
        final String host = request.getHeader( "Host" );
        if( host == null || host.isEmpty() ) {
            return false;
        }
        final String scheme = request.getScheme();
        if( scheme == null ) {
            return false;
        }
        final String expected = scheme + "://" + host;
        return expected.equalsIgnoreCase( origin );
    }

    /**
     * D3: Bearer-authenticated requests (API key tokens) are CSRF-exempt. The Authorization
     * header cannot be forged by a browser via a cross-origin form-style request, so the
     * presence of a Bearer token is itself a proof of intent equivalent to the synchronizer
     * token. Downstream filters validate the token; this filter only needs to skip the
     * cookie-based protection so token-bearing /tools/* and similar callers aren't 302-bounced.
     */
    static boolean hasBearerAuth( final HttpServletRequest request ) {
        final String auth = request.getHeader( "Authorization" );
        return auth != null && auth.regionMatches( true, 0, "Bearer ", 0, "Bearer ".length() );
    }

    static boolean isMcpEndpoint( final HttpServletRequest request ) {
        final String servletPath = request.getServletPath();
        return "/wikantik-admin-mcp".equals( servletPath )
            || "/knowledge-mcp".equals( servletPath );
    }

    /**
     * The OpenAPI tool server ({@code /tools/*}) is exempt, like the MCP endpoints: it is gated by
     * {@code ToolsAccessFilter} (a DB API key or a CIDR allowlist, never a session cookie) and none of
     * its tools changes state (page fetch and search). That filter runs after this one (stage D, so a
     * standby's {@code HaRoleFilter} answers first), and must still give an anonymous POST its 403.
     */
    static boolean isToolsEndpoint( final HttpServletRequest request ) {
        final String servletPath = request.getServletPath();
        return "/tools".equals( servletPath ) || servletPath != null && servletPath.startsWith( "/tools/" );
    }

    /**
     * SSO callback endpoints ({@code /sso/callback}) are exempt from CSRF token
     * enforcement. The exemption exists specifically for the SAML HTTP-POST assertion
     * binding, where the IdP delivers a signed assertion as a cross-origin form POST
     * that cannot carry a synchronizer token — security is provided by the IdP's
     * signature on the assertion instead. The OIDC code-flow callback is a GET
     * request, which CSRF filtering does not affect regardless of this exemption.
     */
    static boolean isSsoCallbackEndpoint( final HttpServletRequest request ) {
        final String servletPath = request.getServletPath();
        return "/sso/callback".equals( servletPath );
    }

    /**
     * {@code /sso/backchannel} is called by the identity provider's server when a session ends there. It has no session
     * and no token here: the signed logout token in the body is its whole credential. The body must not be read before
     * the servlet limits its size, so this must be asked before {@code getParameter}.
     */
    static boolean isSsoBackChannelEndpoint( final HttpServletRequest request ) {
        return "/sso/backchannel".equals( request.getServletPath() );
    }

    /**
     * Returns a human-readable path for error logging. {@link HttpServletRequest#getPathInfo}
     * is {@code null} for exact-match servlet mappings (common for REST/MCP endpoints) and
     * drops the context path, so falling back to it alone produces {@code "null"} in the log.
     * Prefer the full request URI — unambiguous and always populated.
     */
    static String describePath( final HttpServletRequest request ) {
        final String uri = request.getRequestURI();
        return uri != null ? uri : request.getServletPath();
    }

    /**
     * REST API endpoints use {@code Content-Type: application/json} which provides natural CSRF
     * protection — browsers cannot forge cross-origin JSON POST requests without a CORS preflight.
     *
     * @param request the HTTP request
     * @return {@code true} if the request targets a REST API endpoint
     */
    static boolean isRestApiEndpoint( final HttpServletRequest request ) {
        final String servletPath = request.getServletPath();
        // /sparql is public + read-only and carries no ambient credentials, so the CSRF
        // synchronizer token does not apply (a forged POST can only read public data).
        return servletPath != null
                && ( servletPath.startsWith( "/api/" ) || servletPath.startsWith( "/admin/" )
                     || "/sparql".equals( servletPath ) || isAnalyticsBeacon( request ) );
    }

    /**
     * The analytics beacon relay: {@code /analytics/api/send} carrying JSON. The {@code /analytics/*} servlet mapping
     * puts {@code /analytics} in the servlet path and {@code /api/send} in the path info. Only a JSON content type
     * qualifies (a form post cannot be forged cross-origin as JSON without a preflight); everything else under
     * {@code /analytics} stays on the token path.
     */
    static boolean isAnalyticsBeacon( final HttpServletRequest request ) {
        final String contentType = request.getContentType();
        return "/analytics".equals( request.getServletPath() )
                && "/api/send".equals( request.getPathInfo() )
                && contentType != null
                && contentType.toLowerCase( java.util.Locale.ROOT ).startsWith( "application/json" );
    }

    /** {@inheritDoc} */
    @Override
    public void destroy() {
    }

}
