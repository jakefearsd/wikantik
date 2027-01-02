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
package com.wikantik.auth.apikeys;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Shared machinery for the bearer-token / CIDR access filters guarding the agent-facing
 * endpoints (MCP servers, OpenAPI tool server). A request is allowed if it satisfies
 * EITHER condition:
 * <ul>
 *   <li>A valid Bearer token matching a <strong>DB-minted</strong> API key (via {@link ApiKeyService})
 *       whose scope covers the surface's {@link Surface#requiredScope()}</li>
 *   <li>Source IP within one of the configured CIDR allowlist entries</li>
 * </ul>
 *
 * <p>If none of DB keys, CIDR allowlist, or the surface's {@code allowUnrestricted}
 * property is configured, all traffic is <strong>rejected (fail-closed)</strong> with the
 * surface's configured 503 response. After authentication, requests are subject to rate
 * limiting. Failed access attempts and rate limit violations are logged to the
 * {@code SecurityLog} logger.
 *
 * <p>CIDR allowlists support both IPv4 and IPv6 entries. Mixed allowlists are honoured
 * per-family — a v4 caller will only match v4 CIDRs, and a v6 caller will only match
 * v6 CIDRs (no cross-family matching).</p>
 *
 * <p>Subclasses supply only surface-specific wording and scope via {@link Surface};
 * all authorization logic lives here so a fix on one surface reaches every surface.</p>
 */
@SuppressWarnings( "PMD.MoreThanOneLogger" ) // SecurityLog and log route to different log destinations by design.
public abstract class AbstractApiAccessFilter implements Filter {

    private static final Logger SECURITY = LogManager.getLogger( "SecurityLog" );
    private static final int SC_TOO_MANY_REQUESTS = 429;

    /** Per-subclass logger so log categories keep pointing at the concrete filter. */
    private final Logger log = LogManager.getLogger( getClass() );

    private static final String BEARER = "Bearer ";

    private final Surface surface;
    private final CidrAllowlist allowlist;
    private final boolean unrestricted;
    private final boolean failClosed;
    private final Predicate< String > rateLimiter;
    /** Milliseconds until the limiter would admit the client again; read when it has just refused. */
    private final java.util.function.ToLongFunction< String > retryAfterMs;
    private final ApiKeyService apiKeyService;
    private final LegacyScopeUseLog legacyScopeUseLog = new LegacyScopeUseLog( Clock.systemUTC() );

    /**
     * Surface-specific wording and policy knobs.
     *
     * @param name            display name used in log lines ("MCP", "Tools", ...)
     * @param propertyPrefix  configuration prefix cited in operator-facing logs
     *                        ("mcp.access", "tools.access", ...)
     * @param requiredScope   the API-key scope a DB-minted key must cover
     * @param failClosedDenied the exact 503 response for the unconfigured case
     * @param scopeDeniedBody  the exact 403 body when a valid key lacks the scope
     */
    public record Surface( String name, String propertyPrefix, ApiKeyService.Scope requiredScope,
                           Outcome.Denied failClosedDenied, String scopeDeniedBody ) { }

    /**
     * Outcome of {@link #authorize(HttpServletRequest)} — either the request is
     * authorised (with a stable {@code clientId} for rate-limiting and a possibly-wrapped
     * {@code effectiveReq}) or it is denied (with an HTTP status, optional headers, and a
     * JSON error body).
     */
    public sealed interface Outcome permits Outcome.Allowed, Outcome.Denied {

        /** The verified key the request came with, also when its scope was refused; null when there is none. */
        ApiKeyService.Record caller();

        record Allowed( String clientId, HttpServletRequest effectiveReq, ApiKeyService.Record caller ) implements Outcome { }

        /** Header pair to be added to the response before writing the body. */
        record Header( String name, String value ) { }

        record Denied( int status, String body, List< Header > headers, ApiKeyService.Record caller ) implements Outcome {
            public static Denied of( final int status, final String body ) {
                return new Denied( status, body, List.of(), null );
            }
            public static Denied of( final int status, final String body, final Header... headers ) {
                return new Denied( status, body, List.of( headers ), null );
            }
        }
    }

    protected AbstractApiAccessFilter( final Surface surface, final String allowedCidrs,
                                       final boolean allowUnrestricted, final Predicate< String > rateLimiter,
                                       final ApiKeyService apiKeyService ) {
        this( surface, allowedCidrs, allowUnrestricted, rateLimiter, id -> 1000L, apiKeyService );
    }

    protected AbstractApiAccessFilter( final Surface surface, final String allowedCidrs,
                                       final boolean allowUnrestricted, final Predicate< String > rateLimiter,
                                       final java.util.function.ToLongFunction< String > retryAfterMs,
                                       final ApiKeyService apiKeyService ) {
        this.retryAfterMs = retryAfterMs;
        this.surface = surface;
        this.allowlist = new CidrAllowlist( allowedCidrs, log );
        final boolean hasDbKeys = apiKeyService != null;
        final boolean hasCidr = !allowlist.entries().isEmpty();
        this.unrestricted = !hasCidr && allowUnrestricted;
        this.failClosed = !hasCidr && !hasDbKeys && !allowUnrestricted;
        this.rateLimiter = rateLimiter;
        this.apiKeyService = apiKeyService;

        if ( failClosed ) {
            // Justified log.error: operator misconfiguration must be immediately visible at startup.
            log.error( "CRITICAL: {} access filter has no DB-minted API keys, no CIDR allowlist, and "
                    + "{}.allowUnrestricted is not set — all {} requests will be rejected "
                    + "with 503. Mint a key at /admin/apikeys, configure {}.allowedCidrs, or "
                    + "set {}.allowUnrestricted=true to acknowledge.",
                    surface.name(), surface.propertyPrefix(), surface.name(),
                    surface.propertyPrefix(), surface.propertyPrefix() );
        } else if ( unrestricted ) {
            log.warn( "{} access filter: unrestricted mode active ({}.allowUnrestricted=true). "
                    + "Every {} request is treated as a superuser call. Only use this in trusted environments.",
                    surface.name(), surface.propertyPrefix(), surface.name() );
        } else {
            log.info( "{} access filter: dbKeys={}, CIDRs={}", surface.name(), hasDbKeys, allowlist.entries().size() );
        }
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response,
                          final FilterChain chain ) throws IOException, ServletException {
        final HttpServletRequest httpReq = ( HttpServletRequest ) request;
        final HttpServletResponse httpResp = ( HttpServletResponse ) response;
        final Outcome outcome = authorize( httpReq );
        if ( outcome.caller() == null || route( httpReq ) == null ) {
            answer( outcome, httpReq, httpResp, chain );
        } else {
            ApiCallEvent.around( outcome.caller(), this::route, httpReq, httpResp,
                    () -> answer( outcome, httpReq, httpResp, chain ) );
        }
    }

    /**
     * The request's route as a pattern, for the {@code api_called} event each writing call with a known key then writes. Null,
     * the default, writes none: an MCP endpoint has an event of its own.
     */
    protected String route( final HttpServletRequest request ) {
        return null;
    }

    private void answer( final Outcome outcome, final HttpServletRequest httpReq, final HttpServletResponse httpResp,
                         final FilterChain chain ) throws IOException, ServletException {
        if ( outcome instanceof Outcome.Denied d ) {
            writeDenied( httpResp, d );
            return;
        }

        final Outcome.Allowed allowed = ( Outcome.Allowed ) outcome;
        if ( !rateLimiter.test( allowed.clientId() ) ) {
            SECURITY.warn( "{} rate limit exceeded: client={}, ip={}", surface.name(), allowed.clientId(),
                    httpReq.getRemoteAddr() );
            final long waitMs = Math.max( 1L, retryAfterMs.applyAsLong( allowed.clientId() ) );
            writeDenied( httpResp, Outcome.Denied.of( SC_TOO_MANY_REQUESTS,
                    "{\"error\":\"Rate limit exceeded\",\"retryAfterMs\":" + waitMs + "}",
                    new Outcome.Header( "Retry-After", Long.toString( Math.max( 1L, ( waitMs + 999L ) / 1000L ) ) ) ) );
            return;
        }

        chain.doFilter( allowed.effectiveReq(), httpResp );
    }

    /**
     * Authorises a single HTTP request against the configured policy, in this order: fail-closed (nothing configured)
     * denies everything; unrestricted mode allows everything; a DB-minted bearer key wins when it verifies (and is
     * refused with 403 when its scope does not cover the surface, even if the caller's IP is allowlisted); otherwise
     * the source IP must match the CIDR allowlist. An unreachable key store answers the fail-closed response.
     *
     * <p>Writes nothing to the response (only security log lines and legacy-scope usage tracking are side effects).
     * Callers (production: {@link #doFilter}; tests: directly) inspect the returned {@link Outcome}.</p>
     */
    public Outcome authorize( final HttpServletRequest httpReq ) {
        final String remoteAddr = httpReq.getRemoteAddr();

        if ( failClosed ) {
            SECURITY.warn( "{} request rejected: filter fail-closed (no auth configured), ip={}",
                    surface.name(), remoteAddr );
            return surface.failClosedDenied();
        }

        if ( unrestricted ) {
            return new Outcome.Allowed( "ip:" + remoteAddr, httpReq, null );
        }

        final String authHeader = httpReq.getHeader( "Authorization" );
        final String bearer = authHeader == null || !authHeader.startsWith( BEARER ) ? null
                : authHeader.substring( BEARER.length() );
        final Optional< ApiKeyService.Record > dbKey;
        try {
            dbKey = checkDbKey( bearer );
        } catch ( final ApiKeyService.LookupFailedException e ) {
            // Unknown is not invalid: answer the retryable fail-closed 503, never an access denial.
            SECURITY.warn( "{} request rejected: key store unreachable, ip={}: {}", surface.name(), remoteAddr,
                    e.getCause() == null ? e.getMessage() : e.getCause().getClass().getSimpleName() );
            return surface.failClosedDenied();
        }
        if ( dbKey.isPresent() ) {
            final ApiKeyService.Record record = dbKey.get();
            legacyScopeUseLog.keyUsed( surface.name(), record, httpReq );
            if ( !record.scope().matches( surface.requiredScope() ) ) {
                SECURITY.warn( "{} access denied: key id={} scope={} does not cover {}, ip={}",
                        surface.name(), record.id(), record.scope().wire(),
                        surface.name().toLowerCase( Locale.ROOT ), remoteAddr );
                return new Outcome.Denied( HttpServletResponse.SC_FORBIDDEN, surface.scopeDeniedBody(), List.of(), record );
            }
            final ApiKeyPrincipalRequest wrapper = new ApiKeyPrincipalRequest( httpReq, record.principalLogin() );
            wrapper.setAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD, record );
            return new Outcome.Allowed( "key:" + record.id(), wrapper, record );
        }

        if ( allowlist.admits( httpReq ) ) {
            return new Outcome.Allowed( "ip:" + remoteAddr, httpReq, null );
        }

        final boolean authHeaderPresent = httpReq.getHeader( "Authorization" ) != null;
        SECURITY.warn( "{} access denied: ip={}, auth={}",
                surface.name(), remoteAddr, authHeaderPresent ? "invalid-key" : "none" );
        return Outcome.Denied.of( HttpServletResponse.SC_FORBIDDEN, "{\"error\":\"Access denied\"}" );
    }

    private static void writeDenied( final HttpServletResponse resp, final Outcome.Denied d ) throws IOException {
        resp.setStatus( d.status() );
        resp.setContentType( "application/json" );
        for ( final Outcome.Header h : d.headers() ) {
            resp.setHeader( h.name(), h.value() );
        }
        resp.getWriter().write( d.body() );
    }

    private Optional< ApiKeyService.Record > checkDbKey( final String bearer ) {
        if ( apiKeyService == null || bearer == null ) {
            return Optional.empty();
        }
        return apiKeyService.verify( bearer );
    }
}
