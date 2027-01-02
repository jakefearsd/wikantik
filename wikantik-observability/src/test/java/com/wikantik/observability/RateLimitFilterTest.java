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
package com.wikantik.observability;

import com.wikantik.util.HttpUtil;
import com.github.benmanes.caffeine.cache.Ticker;
import com.wikantik.api.observability.MeterRegistryHolder;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RateLimitFilter}: tier resolution, 429 semantics,
 * loopback/CIDR exemption, health-path skip, global expensive cap, and the
 * rejection metric. The wire-level 429 path cannot be integration-tested —
 * IT clients connect from loopback, which is exempt by design — so this
 * servlet-contract coverage is the authoritative test of the reject path.
 */
class RateLimitFilterTest {

    /** Mutable fake clock for deterministic sliding windows. */
    private final AtomicLong clock = new AtomicLong( 1_000_000_000L );
    private final Ticker ticker = clock::get;

    @AfterEach
    void clearRegistry() {
        MeterRegistryHolder.set( null );
    }

    private static RateLimitFilter.Config config( final int defaultPerClient, final int expensivePerClient,
                                                  final int expensiveGlobal, final List< String > exemptCidrs,
                                                  final Ticker ticker ) {
        return RateLimitFilter.Config.of( defaultPerClient, expensivePerClient, expensiveGlobal,
                List.of( "/api/bundle", "/api/search", "/sparql" ), exemptCidrs, ticker );
    }

    private static HttpServletRequest request( final String uri, final String ip ) {
        // In a real container the servlet path is the DECODED, normalized path the
        // container mapped on; for these tests the (unencoded) uri is that path.
        return request( uri, uri, null, ip );
    }

    /**
     * Full control over the request's raw URI vs. its container-decoded servlet
     * path — needed to prove that classification uses the decoded path and cannot
     * be dodged by percent-encoding the raw URI.
     */
    private static HttpServletRequest request( final String rawUri, final String servletPath,
                                               final String pathInfo, final String ip ) {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        when( req.getRequestURI() ).thenReturn( rawUri );
        when( req.getServletPath() ).thenReturn( servletPath );
        when( req.getPathInfo() ).thenReturn( pathInfo );
        when( req.getRemoteAddr() ).thenReturn( ip );
        return req;
    }

    private static HttpServletRequest withAuthorization( final HttpServletRequest req, final String value ) {
        when( req.getHeader( "Authorization" ) ).thenReturn( value );
        return req;
    }

    private static HttpServletResponse response() throws Exception {
        final HttpServletResponse res = mock( HttpServletResponse.class );
        when( res.getOutputStream() ).thenReturn( mock( ServletOutputStream.class ) );
        return res;
    }

    @Test
    void expensivePathRejectsOverPerClientLimit() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 2, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        final HttpServletResponse ok = response();
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), ok, chain );
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), ok, chain );
        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );

        final FilterChain blockedChain = mock( FilterChain.class );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), blocked, blockedChain );
        verify( blockedChain, never() ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        verify( blocked ).setStatus( 429 );
        verify( blocked ).setHeader( "Retry-After", "1" );
    }

    @Test
    void rejectionCarriesRetryAfterFromTheLimitersWindow() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of(), ticker ) );
        f.init( null );
        final long start = clock.get();
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), mock( FilterChain.class ) );
        clock.set( start + 250_000_000L );

        final HttpServletResponse blocked = response();
        final java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream();
        when( blocked.getOutputStream() ).thenReturn( new ServletOutputStream() {
            @Override public void write( final int b ) { sink.write( b ); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final jakarta.servlet.WriteListener l ) { }
        } );
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), blocked, mock( FilterChain.class ) );

        verify( blocked ).setStatus( 429 );
        verify( blocked ).setHeader( "Retry-After", "1" );
        assertTrue( sink.toString( java.nio.charset.StandardCharsets.UTF_8 ).contains( "\"retryAfterMs\":750" ),
                sink.toString( java.nio.charset.StandardCharsets.UTF_8 ) );
    }

    /**
     * SECURITY REGRESSION: the expensive tier keyed on the raw request URI, which
     * Tomcat leaves percent-encoded, while servlet mapping runs on the decoded path.
     * So GET /%73parql reached the SPARQL servlet but classified as the cheap tier.
     * Classification now uses the container-decoded servlet path.
     */
    @Test
    void percentEncodedExpensivePathStillHitsExpensiveTier() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 2, 0, List.of(), ticker ) );
        f.init( null );

        // Raw URI "/%73parql" (s -> %73) but the container mapped it to the /sparql servlet.
        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/%73parql", "/sparql", null, "8.8.8.8" ), response(), chain );
        f.doFilter( request( "/%73parql", "/sparql", null, "8.8.8.8" ), response(), chain );

        final HttpServletResponse blocked = response();
        final FilterChain blockedChain = mock( FilterChain.class );
        f.doFilter( request( "/%73parql", "/sparql", null, "8.8.8.8" ), blocked, blockedChain );
        verify( blockedChain, never() ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void collabRequestsDoNotSpendTheIpBucket() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 2, 100, 0, List.of(), ticker ) );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 50; i++ ) {
            f.doFilter( request( "/api/collab/P/updates", "8.8.8.8" ), response(), chain );
        }
        verify( chain, times( 50 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        // and they spent nothing: the ordinary bucket still has its full allowance
        final FilterChain other = mock( FilterChain.class );
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), other );
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), other );
        verify( other, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void onlyTheCollabPathPrefixIsExempt() throws Exception {
        for ( final String path : List.of( "/api/collaborate", "/api/collabX/a", "/api/collab" ) ) {
            final RateLimitFilter f = new RateLimitFilter( config( 2, 100, 0, List.of(), ticker ) );
            f.init( null );
            final FilterChain chain = mock( FilterChain.class );
            f.doFilter( request( path, "8.8.8.8" ), response(), chain );
            f.doFilter( request( path, "8.8.8.8" ), response(), chain );
            final HttpServletResponse blocked = response();
            f.doFilter( request( path, "8.8.8.8" ), blocked, chain );
            verify( blocked ).setStatus( 429 );
        }
    }

    @Test
    void sessionPrefixWithoutTrailingSlashIsNormalised() throws Exception {
        final RateLimitFilter.Config cfg = RateLimitFilter.Config.of( 2, 100, 0,
                List.of( "/api/bundle" ), List.of( "/api/live" ), List.of(), ticker );
        assertEquals( List.of( "/api/live/" ), cfg.sessionPathPrefixes() );
        final RateLimitFilter f = new RateLimitFilter( cfg );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 10; i++ ) {
            f.doFilter( request( "/api/live/x", "8.8.8.8" ), response(), chain );
        }
        verify( chain, times( 10 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        final HttpServletResponse blocked = response();
        for ( int i = 0; i < 3; i++ ) {
            f.doFilter( request( "/api/liveX", "8.8.8.8" ), blocked, chain );
        }
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void defaultTierAppliesToGeneralApiPaths() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 2, 100, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), chain );
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), blocked, chain );

        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void searchAndSparqlResolveToExpensiveTier() throws Exception {
        // default tier is generous; only the expensive limit (1/s) can bind.
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/search", "8.8.8.8" ), response(), chain );
        final HttpServletResponse blockedSearch = response();
        f.doFilter( request( "/api/search", "8.8.8.8" ), blockedSearch, chain );
        verify( blockedSearch ).setStatus( 429 );

        f.doFilter( request( "/sparql", "9.9.9.9" ), response(), chain );
        final HttpServletResponse blockedSparql = response();
        f.doFilter( request( "/sparql", "9.9.9.9" ), blockedSparql, chain );
        verify( blockedSparql ).setStatus( 429 );
    }

    @Test
    void loopbackIsExemptIpv4AndIpv6() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 1, 1, 1, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 5; i++ ) {
            f.doFilter( request( "/api/bundle", "127.0.0.1" ), response(), chain );
            f.doFilter( request( "/api/bundle", "0:0:0:0:0:0:0:1" ), response(), chain );
        }
        verify( chain, times( 10 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void configuredCidrIsExemptOthersAreNot() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of( "192.168.0.0/16" ), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 4; i++ ) {
            f.doFilter( request( "/api/bundle", "192.168.0.44" ), response(), chain );
        }
        verify( chain, times( 4 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );

        f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), blocked, chain );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void anUnknownForwarderIsNotExemptByItsAddress() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 1, 1, 0, List.of( "172.16.0.0/12" ), ticker ) );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        for ( final String ip : List.of( "172.18.0.3", "127.0.0.1" ) ) {
            for ( int i = 0; i < 3; i++ ) {
                final HttpServletRequest req = request( "/api/pages", ip );
                when( req.getAttribute( HttpUtil.UNKNOWN_FORWARDER ) ).thenReturn( true );
                f.doFilter( req, response(), chain );
            }
        }
        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void healthPathIsAlwaysExempt() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 1, 1, 1, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 5; i++ ) {
            f.doFilter( request( "/api/health", "10.20.30.40" ), response(), chain );
        }
        verify( chain, times( 5 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void readinessAndDrainPathsAreExemptButOthersUnderHealthAreNot() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 1, 1, 1, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        for ( final String path : new String[] { "/api/health/ready", "/api/health/drain" } ) {
            for ( int i = 0; i < 5; i++ ) {
                f.doFilter( request( path, "8.8.8.8" ), response(), chain );
            }
        }
        verify( chain, times( 10 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );

        f.doFilter( request( "/api/health/other", "9.9.9.9" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/health/other", "9.9.9.9" ), blocked, chain );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void globalExpensiveCapBindsAcrossClients() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 10, 2, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/bundle", "1.1.1.1" ), response(), chain );
        f.doFilter( request( "/api/bundle", "2.2.2.2" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/bundle", "3.3.3.3" ), blocked, chain );

        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void distinctClientsGetIndependentDefaultBuckets() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 1, 100, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/pages/A", "1.1.1.1" ), response(), chain );
        f.doFilter( request( "/api/pages/A", "2.2.2.2" ), response(), chain );
        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );

        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/pages/A", "1.1.1.1" ), blocked, chain );
        verify( blocked ).setStatus( 429 );
    }

    /**
     * A public path is limited per client. The client is {@code getRemoteAddr()} only: behind the reverse
     * proxy Tomcat's RemoteIpValve has already replaced it with the real client from the one configured header, and
     * this filter never reads a forwarding header itself, so a caller rotating {@code X-Forwarded-For} or
     * {@code CF-Connecting-IP} values still spends one bucket.
     */
    @Test
    void aPublicPathIsLimitedPerRemoteAddressWhateverForwardingHeadersSay() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 2, 100, 0, List.of(), ticker ) );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 2; i++ ) {
            f.doFilter( forwarded( "203.0.113.7", "10.0.0." + i ), response(), chain );
        }
        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        final HttpServletResponse blocked = response();
        f.doFilter( forwarded( "203.0.113.7", "198.51.100.99" ), blocked, chain );
        verify( blocked ).setStatus( 429 );
        verify( chain, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        // another client has its own bucket
        final HttpServletResponse other = response();
        f.doFilter( forwarded( "198.51.100.1", "203.0.113.7" ), other, chain );
        verify( other, never() ).setStatus( 429 );
    }

    private static HttpServletRequest forwarded( final String remoteAddr, final String forwardedFor ) {
        final HttpServletRequest req = request( "/api/pages/A", "/api/pages", "/A", remoteAddr );
        when( req.getHeader( "X-Forwarded-For" ) ).thenReturn( forwardedFor );
        when( req.getHeader( "CF-Connecting-IP" ) ).thenReturn( forwardedFor );
        return req;
    }

    @Test
    void windowSlidesAndClientRecovers() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), blocked, chain );
        verify( blocked ).setStatus( 429 );

        clock.addAndGet( 1_100_000_000L ); // advance past the 1s window
        final FilterChain freshChain = mock( FilterChain.class );
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), freshChain );
        verify( freshChain, atLeastOnce() ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void rejectionIncrementsTierTaggedCounter() throws Exception {
        final SimpleMeterRegistry reg = new SimpleMeterRegistry();
        MeterRegistryHolder.set( reg );
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), chain );
        f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), chain );

        assertEquals( 1.0,
                reg.get( "wikantik_ratelimit.rejected_total" ).tag( "tier", "expensive" ).counter().count(),
                0.0001 );
    }

    @Test
    void zeroLimitsDisableTheFilterEntirely() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 0, 0, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 50; i++ ) {
            f.doFilter( request( "/api/bundle", "8.8.8.8" ), response(), chain );
        }
        verify( chain, times( 50 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    // ------------------------------------------------------------------ Config parsing (env-free paths)

    @Test
    void configOfIgnoresMalformedExemptCidrButKeepsValidOnes() throws Exception {
        // parseCidrs must skip an unresolvable entry (logging a warning) rather than failing
        // the whole config, and still honor the entries that DO parse.
        final RateLimitFilter.Config cfg = RateLimitFilter.Config.of( 100, 1, 0,
                List.of( "/api/bundle" ), List.of( "not a cidr at all", "192.168.0.0/16" ), ticker );
        assertEquals( 1, cfg.exemptRanges().size(), "the malformed entry must be dropped, the valid one kept" );

        final RateLimitFilter f = new RateLimitFilter( cfg );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 4; i++ ) {
            f.doFilter( request( "/api/bundle", "192.168.0.44" ), response(), chain );
        }
        verify( chain, times( 4 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void fromEnvironmentUsesDocumentedDefaultsWhenUnset() {
        // No WIKANTIK_RATELIMIT_* vars are set in the test/CI environment; fromEnvironment()
        // must fall back to the documented DEFAULT_* constants rather than throwing or nulling out.
        final RateLimitFilter.Config cfg = RateLimitFilter.Config.fromEnvironment();
        assertEquals( RateLimitFilter.DEFAULT_DEFAULT_PERCLIENT, cfg.defaultPerClient() );
        assertEquals( RateLimitFilter.DEFAULT_EXPENSIVE_PERCLIENT, cfg.expensivePerClient() );
        assertEquals( RateLimitFilter.DEFAULT_EXPENSIVE_GLOBAL, cfg.expensiveGlobal() );
        assertEquals( List.of( "/api/bundle", "/api/search", "/sparql" ), cfg.expensivePathPrefixes() );
        assertEquals( List.of(), cfg.exemptRanges() );
    }

    @Test
    void noArgConstructorResolvesConfigFromEnvironmentOnInit() throws Exception {
        // The container constructor (no pre-built Config) must resolve one from the
        // environment during init() rather than NPE-ing on first request.
        final RateLimitFilter f = new RateLimitFilter();
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/health", "8.8.8.8" ), response(), chain );
        verify( chain, times( 1 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    // ------------------------------------------------------------------ malformed/degraded request inputs

    @Test
    void malformedRemoteAddressIsTreatedAsNonExemptWithoutThrowing() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        final String badIp = "not a valid ip/host";
        f.doFilter( request( "/api/bundle", badIp ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/bundle", badIp ), blocked, chain );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void nullServletPathFallsBackToRawUriForClassification() throws Exception {
        // Defensive fallback: when the container hasn't populated getServletPath(), classify
        // on the raw request URI instead of silently treating everything as the cheap tier.
        final RateLimitFilter f = new RateLimitFilter( config( 100, 1, 0, List.of(), ticker ) );
        f.init( null );

        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/bundle", null, null, "3.3.3.3" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/bundle", null, null, "3.3.3.3" ), blocked, chain );
        verify( blocked ).setStatus( 429 );
    }

    // ------------------------------------------------------------------ session-limited paths (MultiEdit A8)

    /**
     * SECURITY REGRESSION: RateLimitFilter runs before BasicAuthFilter, so an exemption
     * keyed only on the /api/collab/ path let {@code Authorization: Basic} requests reach
     * bcrypt login unthrottled. A request carrying an Authorization header is never a
     * session-path request: it is limited by the default bucket.
     */
    @Test
    void basicAuthRequestToCollabPathIsLimitedByTheDefaultBucket() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( config( 2, 100, 0, List.of(), ticker ) );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( withAuthorization( request( "/api/collab/x", "8.8.8.8" ), "Basic dTpw" ), response(), chain );
        f.doFilter( withAuthorization( request( "/api/collab/x", "8.8.8.8" ), "Basic dTpw" ), response(), chain );
        final HttpServletResponse blocked = response();
        final FilterChain blockedChain = mock( FilterChain.class );
        f.doFilter( withAuthorization( request( "/api/collab/x", "8.8.8.8" ), "Basic dTpw" ), blocked, blockedChain );
        verify( blockedChain, never() ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        verify( blocked ).setStatus( 429 );
    }

    @Test
    void cookieCollabRequestsAreLimitedBySessionBucketAtItsOwnRate() throws Exception {
        final RateLimitFilter.Config cfg = RateLimitFilter.Config.of( 2, 100, 0,
                List.of( "/api/bundle" ), List.of( "/api/collab/" ), 5, List.of(), ticker );
        final SimpleMeterRegistry reg = new SimpleMeterRegistry();
        MeterRegistryHolder.set( reg );
        final RateLimitFilter f = new RateLimitFilter( cfg );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        for ( int i = 0; i < 5; i++ ) {
            f.doFilter( request( "/api/collab/P/updates", "8.8.8.8" ), response(), chain );
        }
        verify( chain, times( 5 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        final HttpServletResponse blocked = response();
        final FilterChain blockedChain = mock( FilterChain.class );
        f.doFilter( request( "/api/collab/P/updates", "8.8.8.8" ), blocked, blockedChain );
        verify( blockedChain, never() ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
        verify( blocked ).setStatus( 429 );
        assertEquals( 1.0, reg.get( "wikantik_ratelimit.rejected_total" ).tag( "tier", "session" )
                .counter().count(), 0.0001 );
        // the session bucket is separate: the ordinary bucket still has its full allowance
        final FilterChain other = mock( FilterChain.class );
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), other );
        f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), other );
        verify( other, times( 2 ) ).doFilter( org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any() );
    }

    @Test
    void sessionBucketDefaultsToOneHundredPerClient() {
        final RateLimitFilter.Config cfg = config( 2, 100, 0, List.of(), ticker );
        assertEquals( 100, RateLimitFilter.DEFAULT_SESSION_PERCLIENT );
        assertEquals( RateLimitFilter.DEFAULT_SESSION_PERCLIENT, cfg.sessionPerClient() );
        assertEquals( RateLimitFilter.DEFAULT_SESSION_PERCLIENT,
                RateLimitFilter.Config.fromEnvironment().sessionPerClient() );
    }

    @Test
    void overBroadSessionPrefixIsRefusedWithAWarning() throws Exception {
        final List< LogEvent > warnings = captureWarnings();
        try {
            final RateLimitFilter.Config cfg = RateLimitFilter.Config.of( 2, 100, 0, List.of( "/api/bundle" ),
                    List.of( "/api/", "/", "/api", "/api/collab/" ), 100, List.of(), ticker );
            assertEquals( List.of( "/api/collab/" ), cfg.sessionPathPrefixes(),
                    "only a prefix naming two segments below the root may be a session path" );
            assertTrue( warnings.stream().filter( e -> e.getLevel() == Level.WARN )
                            .map( e -> e.getMessage().getFormattedMessage() )
                            .filter( m -> m.contains( "too broad" ) ).count() >= 3,
                    "each refused prefix is WARNed: " + warnings );
            // and a refused prefix really is not a session path: /api/pages stays on the default bucket
            final RateLimitFilter f = new RateLimitFilter( cfg );
            f.init( null );
            final FilterChain chain = mock( FilterChain.class );
            f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), chain );
            f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), response(), chain );
            final HttpServletResponse blocked = response();
            f.doFilter( request( "/api/pages/Main", "8.8.8.8" ), blocked, chain );
            verify( blocked ).setStatus( 429 );
        } finally {
            releaseWarnings();
        }
    }

    @Test
    void blankSessionPathsEnvValueDisablesSessionPaths() {
        assertEquals( List.of(), RateLimitFilter.Config.sessionPathsFrom( "" ) );
        assertEquals( List.of(), RateLimitFilter.Config.sessionPathsFrom( "   " ) );
        assertEquals( List.of( "/api/collab/" ), RateLimitFilter.Config.sessionPathsFrom( null ),
                "unset means the documented default" );
        assertEquals( List.of( "/api/live/", "/api/collab/" ),
                RateLimitFilter.Config.sessionPathsFrom( " /api/live , /api/collab/ " ) );
    }

    @Test
    void withNoSessionPathsCollabRequestsUseTheDefaultBucket() throws Exception {
        final RateLimitFilter f = new RateLimitFilter( RateLimitFilter.Config.of( 2, 100, 0,
                List.of( "/api/bundle" ), List.of(), 100, List.of(), ticker ) );
        f.init( null );
        final FilterChain chain = mock( FilterChain.class );
        f.doFilter( request( "/api/collab/x", "8.8.8.8" ), response(), chain );
        f.doFilter( request( "/api/collab/x", "8.8.8.8" ), response(), chain );
        final HttpServletResponse blocked = response();
        f.doFilter( request( "/api/collab/x", "8.8.8.8" ), blocked, chain );
        verify( blocked ).setStatus( 429 );
    }

    private AbstractAppender appender;
    private LoggerConfig loggerConfig;
    private boolean addedLoggerConfig;
    private Level priorLevel;

    private List< LogEvent > captureWarnings() {
        final List< LogEvent > captured = new CopyOnWriteArrayList<>();
        final LoggerContext ctx = (LoggerContext) LogManager.getContext( false );
        final Configuration cfg = ctx.getConfiguration();
        appender = new AbstractAppender( "RateLimitFilterTest-" + System.nanoTime(), null,
                PatternLayout.createDefaultLayout(), true, null ) {
            @Override
            public void append( final LogEvent event ) {
                captured.add( event.toImmutable() );
            }
        };
        appender.start();
        cfg.addAppender( appender );
        final String loggerName = RateLimitFilter.class.getName();
        loggerConfig = cfg.getLoggerConfig( loggerName );
        addedLoggerConfig = !loggerConfig.getName().equals( loggerName );
        if ( addedLoggerConfig ) {
            loggerConfig = LoggerConfig.newBuilder().setAdditivity( false ).setLevel( Level.WARN )
                    .setLoggerName( loggerName ).setIncludeLocation( "true" )
                    .setRefs( new AppenderRef[ 0 ] ).setConfig( cfg ).build();
            cfg.addLogger( loggerName, loggerConfig );
        }
        priorLevel = loggerConfig.getLevel();
        loggerConfig.setLevel( Level.WARN );
        loggerConfig.addAppender( appender, Level.WARN, null );
        ctx.updateLoggers();
        return captured;
    }

    private void releaseWarnings() {
        final LoggerContext ctx = (LoggerContext) LogManager.getContext( false );
        loggerConfig.removeAppender( appender.getName() );
        if ( addedLoggerConfig ) {
            ctx.getConfiguration().removeLogger( loggerConfig.getName() );
        } else {
            loggerConfig.setLevel( priorLevel );
        }
        ctx.getConfiguration().getAppenders().remove( appender.getName() );
        ctx.updateLoggers();
        appender.stop();
    }
}
