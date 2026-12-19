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
package com.wikantik.auth.user;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.wikantik.util.CryptoUtil;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Short-TTL cache of successful bcrypt password verifications — mirrors the pattern
 * established by {@code ApiKeyService.verifyCache}. Reached via {@code BasicAuthFilter} →
 * {@code DefaultAuthenticationManager.login} → {@code UserDatabaseLoginModule.login} →
 * {@link AbstractUserDatabase#validatePassword}, this is the fast path for stateless HTTP Basic
 * clients (monitoring pollers, cron jobs, CI scripts) that resend credentials on every request
 * and would otherwise pay a full ~150-250ms bcrypt key-stretch per call.
 *
 * <p><b>Cache key</b> is {@code loginName + ' ' + sha256Hex(password || storedPassword)} — see
 * {@link #cacheKey}. Binding the key to the <em>stored hash</em>, not just the login name, is
 * the load-bearing part: when a password changes, the stored bcrypt hash (and its salt)
 * changes, so the key changes, so the old cached entry becomes unreachable and the new
 * credential is verified for real. A password change therefore takes effect
 * <em>immediately</em>, never waiting out the TTL — every call still fetches the current
 * profile and recomputes the key from its current stored hash; only the bcrypt verify itself
 * is skipped on a hit.</p>
 *
 * <p><b>Only successes are cached</b> — {@link #tryVerify} returns empty for anything not
 * eligible, and {@link #verifyBcrypt} returns {@code null} (never cached by Caffeine) on a
 * failed verify. bcrypt's cost is a deliberate brute-force deterrent; caching a negative
 * verdict would blunt it, so a wrong password always pays full price. The caller
 * ({@link AbstractUserDatabase#validatePassword}) is responsible for only invoking this cache
 * for stored hashes that are already bcrypt — the legacy-hash transparent-migration branch is
 * never routed through here, so migration still happens exactly once.</p>
 *
 * <p><b>Cannot bypass account lockout</b>: {@code UserDatabaseLoginModule.login()} checks
 * {@code profile.isLocked()} itself, AFTER calling {@code validatePassword}, against a
 * freshly-fetched profile. A cached "password is correct" verdict says nothing about lock
 * state, so caching here has no bearing on lockout enforcement.</p>
 *
 * <p>The cached value is a boolean verdict only; the key is a one-way SHA-256 digest and holds
 * no reversible credential material — the plaintext password is never stored.</p>
 *
 * <p><b>No caller waits on an expiring entry.</b> A hit in the last quarter of the TTL (after 45 s at the default
 * 60 s) is served at once and re-verified by one background task (see {@link #refreshAhead}), which rewrites the
 * entry; before, every caller arriving as the entry expired queued behind one inline bcrypt verify (22 s of blocked
 * request threads in a 30-minute soak, 2026-12-18). An unused entry still expires at the TTL. The re-verifications
 * run on one daemon thread of their own ({@value #REFRESH_THREAD}, a small bounded queue; a refresh that does not fit
 * is dropped and its entry simply expires), never the JVM's common pool, and the thread is stopped at engine
 * shutdown.</p>
 *
 * <p>Configurable via the {@value #TTL_PROPERTY} system property (default
 * {@value #DEFAULT_TTL_SECONDS}s); a value {@code <= 0} disables the cache entirely — every
 * call then pays the full bcrypt cost.</p>
 */
final class PasswordVerifyCache {

    /** System property that overrides {@link #DEFAULT_TTL_SECONDS}. */
    static final String TTL_PROPERTY = "wikantik.auth.password.verifyCache.ttlSeconds";

    /** Name of the thread the background re-verifications run on. */
    static final String REFRESH_THREAD = "wikantik-pwverify-refresh";

    /** Refreshes waiting for the thread; past this a refresh is refused (and its entry expires at its TTL). */
    private static final int REFRESH_QUEUE = 16;

    /** Default TTL, in seconds, for the successful-password-verification cache. */
    static final long DEFAULT_TTL_SECONDS = 60L;

    /** {@code null} when the cache is disabled (ttlSeconds <= 0). */
    private final Cache< String, Boolean > cache;

    /** Age at which a hit re-verifies its entry in the background: three quarters of the TTL. */
    private final long refreshAfterNanos;

    /** Runs the background re-verifications; never the caller's thread. */
    private final Executor refresher;

    /** The bcrypt verify: {@code TRUE} on a match, {@code null} otherwise (see {@link #verifyBcrypt}). */
    @FunctionalInterface
    interface Verifier {
        Boolean verify( String password, String storedPassword );
    }

    private final Verifier verifier;

    /** Keys with a background re-verification in flight, so a burst of callers starts at most one each. */
    private final Set< String > refreshing = ConcurrentHashMap.newKeySet();

    PasswordVerifyCache() {
        this( resolveTtlSeconds() );
    }

    /** Package-private: lets tests exercise a specific TTL without the system property. */
    PasswordVerifyCache( final long ttlSeconds ) {
        this( ttlSeconds, Ticker.systemTicker(), SharedRefresher.INSTANCE );
    }

    /** Package-private: lets tests drive the clock and run refreshes when they choose. */
    PasswordVerifyCache( final long ttlSeconds, final Ticker ticker, final Executor refresher ) {
        this( ttlSeconds, ticker, refresher, PasswordVerifyCache::verifyBcrypt );
    }

    /** Package-private: as above, with the verify itself replaced. */
    PasswordVerifyCache( final long ttlSeconds, final Ticker ticker, final Executor refresher, final Verifier verifier ) {
        this.verifier = verifier;
        this.refreshAfterNanos = TimeUnit.SECONDS.toNanos( Math.max( ttlSeconds, 0L ) ) / 4L * 3L;
        this.refresher = refresher;
        this.cache = ttlSeconds <= 0 ? null : Caffeine.newBuilder()
                .expireAfterWrite( Duration.ofSeconds( ttlSeconds ) )
                .maximumSize( 10_000 )
                .ticker( ticker )
                .recordStats()
                .build();
    }

    static long resolveTtlSeconds() {
        final String raw = System.getProperty( TTL_PROPERTY );
        if( raw == null || raw.isBlank() ) {
            return DEFAULT_TTL_SECONDS;
        }
        try {
            return Long.parseLong( raw.trim() );
        } catch( final NumberFormatException e ) {
            AbstractUserDatabase.LOG.warn( "Invalid {}='{}' — using default {}s", TTL_PROPERTY, raw,
                    DEFAULT_TTL_SECONDS );
            return DEFAULT_TTL_SECONDS;
        }
    }

    /** Test hook: the executor background re-verifications run on. */
    Executor refresherForTesting() {
        return refresher;
    }

    /** Test/metrics hook: stats for the password verification cache; empty stats when caching is disabled. */
    CacheStats stats() {
        return cache != null ? cache.stats() : CacheStats.empty();
    }

    /**
     * Attempts a cached bcrypt verification of {@code password} against {@code storedPassword}
     * for {@code loginName}. Returns {@link Optional#empty()} when caching is disabled or the
     * cache key could not be derived (SHA-256 unavailable) — the caller must fall through to a
     * direct verify in that case, exactly as if this cache did not exist. A present value is
     * the authoritative, cached verdict.
     *
     * <p>Uses Caffeine's {@code get(key, loader)}, not {@code getIfPresent} + a later
     * {@code put}: the loader runs under a per-key lock, so requests that pile up on a missing
     * entry share ONE bcrypt verify instead of each recomputing the same hash. A hit on an entry
     * near its expiry schedules a background re-verify ({@link #refreshAhead}) so that, for a
     * client that keeps calling, the entry never expires under it.</p>
     */
    Optional< Boolean > tryVerify( final String loginName, final String password, final String storedPassword ) {
        if( cache == null ) {
            return Optional.empty();
        }
        final String key = cacheKey( loginName, password, storedPassword );
        if( key == null ) {
            return Optional.empty();
        }
        final boolean verified = cache.get( key, k -> verifier.verify( password, storedPassword ) ) != null;
        if( verified ) {
            refreshAhead( key, password, storedPassword );
        }
        return Optional.of( verified );
    }

    /**
     * Refresh-ahead for an entry in the last quarter of its TTL: the caller is served the cached verdict at once,
     * and one background task re-runs the bcrypt verify for the same (password, stored hash) pair and rewrites the
     * entry, so a client that keeps calling never meets an expired entry and never waits on bcrypt. An entry nobody
     * uses still expires at its TTL, and then its next caller verifies inline exactly as before.
     *
     * <p>This changes nothing about what the cache can accept. The verdict is a fact about the pair, and the key
     * binds the stored hash: a password change gives a new key (a refresh of the old pair writes an entry no lookup
     * reaches again), while lock, disable and delete are checked by the login module on the profile it fetched for
     * this very call, never read from here.</p>
     */
    private void refreshAhead( final String key, final String password, final String storedPassword ) {
        final long age = cache.policy().expireAfterWrite()
                .map( p -> p.ageOf( key, TimeUnit.NANOSECONDS ).orElse( 0L ) ).orElse( 0L );
        if( age < refreshAfterNanos || !refreshing.add( key ) ) {
            return;
        }
        try {
            refresher.execute( () -> {
                try {
                    final Boolean verdict = verifier.verify( password, storedPassword );
                    if( verdict != null ) {
                        cache.put( key, verdict );
                    } else {
                        cache.invalidate( key );
                    }
                } catch( final RuntimeException e ) {
                    // Drop the entry: its next caller verifies inline, as if it had expired.
                    cache.invalidate( key );
                    AbstractUserDatabase.LOG.warn( "Background password re-verify failed for login '{}'; the cached "
                        + "verdict was dropped: {}", loginOf( key ), e.toString() );
                } finally {
                    refreshing.remove( key );
                }
            } );
        } catch( final RejectedExecutionException e ) {
            refreshing.remove( key );
            AbstractUserDatabase.LOG.debug( "Password verify refresh not scheduled ({}); the entry expires at its TTL", e.getMessage() );
        }
    }

    /** The login name part of a cache key (never the digest). */
    private static String loginOf( final String key ) {
        final int sp = key.lastIndexOf( ' ' );
        return sp < 0 ? key : key.substring( 0, sp );
    }

    /** Stops the shared refresh thread (engine shutdown); queued refreshes still finish. See {@link SharedRefresher}. */
    static void shutdownRefresher() {
        SharedRefresher.INSTANCE.shutdown();
    }

    /**
     * The JVM-wide refresh executor: one daemon thread, a bounded queue, and a refusal (handled by
     * {@link #refreshAhead}) when the queue is full. Started on first use and again after a {@link #shutdown()}, so an
     * engine started again in the same JVM keeps its refresh-ahead.
     */
    private static final class SharedRefresher implements Executor {
        static final SharedRefresher INSTANCE = new SharedRefresher();

        private ThreadPoolExecutor pool;   // guarded by this

        @Override
        public void execute( final Runnable task ) {
            current().execute( task );
        }

        private synchronized ThreadPoolExecutor current() {
            if( pool == null ) {
                pool = new ThreadPoolExecutor( 1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>( REFRESH_QUEUE ), r -> {
                        final Thread t = new Thread( r, REFRESH_THREAD );
                        t.setDaemon( true );
                        return t;
                    }, new ThreadPoolExecutor.AbortPolicy() );
            }
            return pool;
        }

        synchronized void shutdown() {
            if( pool != null ) {
                pool.shutdown();
                pool = null;
            }
        }
    }

    /**
     * Builds the cache key for a (login, password, storedHash) triple: {@code loginName + ' ' +
     * sha256Hex(password bytes || storedPassword bytes)}. See the class javadoc for why the key
     * is bound to the stored hash. Never stores or logs the plaintext password itself.
     *
     * @return the cache key, or {@code null} if SHA-256 is unavailable (never happens in
     *         practice — it is a JDK-guaranteed {@link MessageDigest} algorithm — but fails
     *         closed to "bypass the cache" rather than throwing out of {@link #tryVerify}).
     */
    private static String cacheKey( final String loginName, final String password, final String storedPassword ) {
        try {
            final MessageDigest md = MessageDigest.getInstance( "SHA-256" );
            md.update( password.getBytes( StandardCharsets.UTF_8 ) );
            md.update( storedPassword.getBytes( StandardCharsets.UTF_8 ) );
            // HexFormat, not String.format in a loop: this runs on EVERY call including
            // cache hits, and 32 String.format invocations is real overhead once the
            // bcrypt verify it guards is no longer being paid.
            return loginName + ' ' + HexFormat.of().formatHex( md.digest() );
        } catch( final NoSuchAlgorithmException e ) {
            AbstractUserDatabase.LOG.warn( "SHA-256 unavailable for password verify cache key — bypassing cache: {}",
                    e.getMessage() );
            return null;
        }
    }

    /**
     * bcrypt verification for the cache loader. Returns {@link Boolean#TRUE} on success and
     * {@code null} on failure, because Caffeine does not store a null: a wrong password is
     * therefore never cached and pays bcrypt's full cost on every attempt. That keeps the
     * brute-force deterrent intact — the cache key binds the password hash, so each distinct
     * guess is a distinct key and buys an attacker nothing.
     *
     * <p>The {@code null}-on-failure return is load-bearing for that Caffeine contract (a
     * mapping-function return of {@code null} is the documented way to opt a
     * {@code get(key, loader)} call out of caching), not an oversight — this method is private
     * and its only caller is the lambda in {@link #tryVerify}.</p>
     *
     * @return {@code TRUE} if the password matches, {@code null} otherwise
     */
    private static Boolean verifyBcrypt( final String password, final String storedPassword ) {
        try {
            return CryptoUtil.verifySaltedPassword( password.getBytes( StandardCharsets.UTF_8 ), storedPassword )
                    ? Boolean.TRUE : null;
        } catch( final NoSuchAlgorithmException e ) {
            // LOG.error justified: cannot happen for bcrypt (no MessageDigest involved), so reaching it means the JVM crypto provider set is broken
            AbstractUserDatabase.LOG.error( "Unsupported algorithm verifying password for a bcrypt hash: {}",
                    e.getMessage(), e );
            return null;
        }
    }
}
