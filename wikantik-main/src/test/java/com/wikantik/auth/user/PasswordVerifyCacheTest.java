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

import com.wikantik.util.CryptoUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins {@link PasswordVerifyCache}'s TTL parsing and cache-key derivation — extracted out of
 * {@link AbstractUserDatabase} for the PMD complexity-gate burn-down. The end-to-end
 * (login/lockout/herd-collapsing) behaviour it backs is covered separately by
 * {@link AbstractUserDatabasePasswordVerifyCacheTest}.
 */
class PasswordVerifyCacheTest {

    private static final String TTL_PROPERTY = PasswordVerifyCache.TTL_PROPERTY;

    @AfterEach
    void clearOverride() {
        System.clearProperty( TTL_PROPERTY );
    }

    @Test
    void resolveTtlSecondsDefaultsWhenPropertyUnset() {
        System.clearProperty( TTL_PROPERTY );
        assertEquals( PasswordVerifyCache.DEFAULT_TTL_SECONDS, PasswordVerifyCache.resolveTtlSeconds() );
    }

    @Test
    void resolveTtlSecondsHonoursValidOverride() {
        System.setProperty( TTL_PROPERTY, "120" );
        assertEquals( 120L, PasswordVerifyCache.resolveTtlSeconds() );
    }

    @Test
    void resolveTtlSecondsFallsBackToDefaultOnInvalidValue() {
        System.setProperty( TTL_PROPERTY, "not-a-number" );
        assertEquals( PasswordVerifyCache.DEFAULT_TTL_SECONDS, PasswordVerifyCache.resolveTtlSeconds() );
    }

    @Test
    void disabledCacheAlwaysReturnsEmptySoCallersFallThrough() {
        final PasswordVerifyCache cache = new PasswordVerifyCache( 0 );
        final String hash = CryptoUtil.getBcryptHash( "hunter2".getBytes( StandardCharsets.UTF_8 ) );

        assertEquals( Optional.empty(), cache.tryVerify( "someone", "hunter2", hash ) );
        assertEquals( 0L, cache.stats().hitCount() );
    }

    @Test
    void hitCachesSuccessfulVerification() {
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60 );
        final String password = "correct-horse-battery-staple";
        final String hash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );

        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( 1L, cache.stats().hitCount(), "second call must be satisfied from cache" );
    }

    @Test
    void wrongPasswordIsNeverCached() {
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60 );
        final String hash = CryptoUtil.getBcryptHash( "correct".getBytes( StandardCharsets.UTF_8 ) );

        assertEquals( Optional.of( Boolean.FALSE ), cache.tryVerify( "login", "wrong", hash ) );
        assertEquals( Optional.of( Boolean.FALSE ), cache.tryVerify( "login", "wrong", hash ) );
        assertEquals( 0L, cache.stats().hitCount(), "a wrong password must never be served from cache" );
    }

    @Test
    void differentLoginNamesForTheSameHashDoNotShareACacheEntry() {
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60 );
        final String password = "shared-secret";
        final String hash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );

        cache.tryVerify( "alice", password, hash );
        cache.tryVerify( "bob", password, hash );

        assertEquals( 0L, cache.stats().hitCount(), "distinct login names must derive distinct cache keys" );
    }

    @Test
    void changingTheStoredHashChangesTheCacheKey() {
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60 );
        final String password = "same-password-different-account-state";
        final String originalHash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );
        final String rehash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );

        cache.tryVerify( "login", password, originalHash );
        cache.tryVerify( "login", password, rehash );

        assertEquals( 0L, cache.stats().hitCount(), "a different stored hash (e.g. after a password change) must miss the cache" );
    }

    // ---- refresh-ahead: an entry about to expire never stalls its callers ----

    /** A hand-driven clock for Caffeine. */
    private static final class FakeTicker implements com.github.benmanes.caffeine.cache.Ticker {
        private long nanos;

        @Override
        public long read() {
            return nanos;
        }

        void advanceSeconds( final long seconds ) {
            nanos += java.util.concurrent.TimeUnit.SECONDS.toNanos( seconds );
        }
    }

    /** Holds submitted refreshes until the test runs them. */
    private static final class QueuedExecutor implements java.util.concurrent.Executor {
        final java.util.List< Runnable > queued = new java.util.ArrayList<>();

        @Override
        public void execute( final Runnable task ) {
            queued.add( task );
        }

        void runAll() {
            final java.util.List< Runnable > now = new java.util.ArrayList<>( queued );
            queued.clear();
            now.forEach( Runnable::run );
        }
    }

    @Test
    void anEntryNearItsExpiryIsServedAtOnceAndRefreshedOffTheCallersThread() {
        final FakeTicker clock = new FakeTicker();
        final QueuedExecutor refresher = new QueuedExecutor();
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60, clock, refresher );
        final String password = "refresh-ahead-secret";
        final String hash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );

        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( 1L, cache.stats().loadCount() );

        clock.advanceSeconds( 50 );
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( 1L, cache.stats().loadCount(), "no caller verifies inline while the entry is still live" );
        assertEquals( 1, refresher.queued.size(), "one background refresh, however many callers arrive" );

        refresher.runAll();
        clock.advanceSeconds( 30 );   // 80 s after the first verify: past the old expiry, 30 s after the refresh
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( 1L, cache.stats().loadCount(), "the refreshed entry serves the caller: nobody waited on bcrypt" );
        assertEquals( 1L, cache.stats().missCount(), "only the very first call missed" );
    }

    @Test
    void aRefreshLandingAfterAPasswordChangeNeverAdmitsTheOldPassword() {
        final FakeTicker clock = new FakeTicker();
        final QueuedExecutor refresher = new QueuedExecutor();
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60, clock, refresher );
        final String oldPassword = "the-old-password";
        final String newPassword = "the-new-password";
        final String oldHash = CryptoUtil.getBcryptHash( oldPassword.getBytes( StandardCharsets.UTF_8 ) );
        final String newHash = CryptoUtil.getBcryptHash( newPassword.getBytes( StandardCharsets.UTF_8 ) );

        cache.tryVerify( "login", oldPassword, oldHash );
        clock.advanceSeconds( 50 );
        cache.tryVerify( "login", oldPassword, oldHash );   // schedules a refresh of the old verdict
        // The password changes now: the profile's stored hash is newHash from here on.
        assertEquals( Optional.of( Boolean.FALSE ), cache.tryVerify( "login", oldPassword, newHash ) );
        refresher.runAll();                                  // the refresh of (old password, old hash) lands late

        assertEquals( Optional.of( Boolean.FALSE ), cache.tryVerify( "login", oldPassword, newHash ),
            "the old password is refused against the new stored hash, refresh or not" );
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", newPassword, newHash ) );
    }

    @Test
    void anEntryNobodyUsesStillExpiresAtItsTtl() {
        final FakeTicker clock = new FakeTicker();
        final QueuedExecutor refresher = new QueuedExecutor();
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60, clock, refresher );
        final String password = "idle-secret";
        final String hash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );

        cache.tryVerify( "login", password, hash );
        clock.advanceSeconds( 61 );
        cache.tryVerify( "login", password, hash );

        assertEquals( 2L, cache.stats().loadCount(), "past the TTL the verdict is recomputed, as before" );
        assertEquals( 0, refresher.queued.size() );
    }

    @Test
    void aRefusedRefreshNeitherFailsTheCallerNorBlocksTheNextAttempt() {
        final FakeTicker clock = new FakeTicker();
        final int[] attempts = { 0 };
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60, clock, task -> {
            attempts[ 0 ]++;
            throw new java.util.concurrent.RejectedExecutionException( "pool shut down" );
        } );
        final String password = "rejected-refresh";
        final String hash = CryptoUtil.getBcryptHash( password.getBytes( StandardCharsets.UTF_8 ) );

        cache.tryVerify( "login", password, hash );
        clock.advanceSeconds( 50 );
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( Optional.of( Boolean.TRUE ), cache.tryVerify( "login", password, hash ) );
        assertEquals( 2, attempts[ 0 ], "a refused refresh is retried by the next caller" );
    }

    // ---- B2: a refresh that fails is logged and drops its entry; refreshes never use the common pool ----

    @Test
    void aRefreshThatThrowsIsLoggedAndDropsItsEntry() {
        final FakeTicker clock = new FakeTicker();
        final QueuedExecutor refresher = new QueuedExecutor();
        final int[] calls = { 0 };
        final PasswordVerifyCache cache = new PasswordVerifyCache( 60, clock, refresher, ( pw, stored ) -> {
            if ( ++calls[ 0 ] == 2 ) throw new IllegalArgumentException( "bcrypt blew up" );
            return Boolean.TRUE;
        } );
        cache.tryVerify( "login", "pw", "{bcrypt}stored" );
        clock.advanceSeconds( 50 );
        cache.tryVerify( "login", "pw", "{bcrypt}stored" );   // schedules the refresh that will throw
        try ( com.wikantik.testing.LogCapture log =
                  new com.wikantik.testing.LogCapture( AbstractUserDatabase.class, org.apache.logging.log4j.Level.WARN ) ) {
            org.junit.jupiter.api.Assertions.assertDoesNotThrow( refresher::runAll,
                "a refresh failure must not escape to the executor's uncaught handler (stderr)" );
            org.junit.jupiter.api.Assertions.assertEquals( 1, log.at( org.apache.logging.log4j.Level.WARN ).size(),
                "the failed refresh is logged once" );
        }
        cache.tryVerify( "login", "pw", "{bcrypt}stored" );
        assertEquals( 3, calls[ 0 ], "the entry was dropped, so the next caller verifies again" );
    }

    @Test
    void refreshesRunOnTheirOwnDaemonThreadNotTheCommonPool() throws Exception {
        final java.util.concurrent.Executor ex = new PasswordVerifyCache( 60 ).refresherForTesting();
        org.junit.jupiter.api.Assertions.assertNotSame( java.util.concurrent.ForkJoinPool.commonPool(), ex );
        final java.util.concurrent.CompletableFuture< Thread > ran = new java.util.concurrent.CompletableFuture<>();
        ex.execute( () -> ran.complete( Thread.currentThread() ) );
        final Thread t = ran.get( 10, java.util.concurrent.TimeUnit.SECONDS );
        assertEquals( "wikantik-pwverify-refresh", t.getName() );
        org.junit.jupiter.api.Assertions.assertTrue( t.isDaemon() );
    }

    @Test
    void shuttingTheRefresherDownStopsItsThreadAndALaterRefreshStillRuns() throws Exception {
        final java.util.concurrent.Executor ex = new PasswordVerifyCache( 60 ).refresherForTesting();
        final java.util.concurrent.CompletableFuture< Thread > first = new java.util.concurrent.CompletableFuture<>();
        ex.execute( () -> first.complete( Thread.currentThread() ) );
        final Thread t = first.get( 10, java.util.concurrent.TimeUnit.SECONDS );
        AbstractUserDatabase.shutdownBackgroundWork();
        t.join( 10_000 );
        org.junit.jupiter.api.Assertions.assertFalse( t.isAlive(), "the refresh thread outlived the engine shutdown" );
        final java.util.concurrent.CompletableFuture< Boolean > later = new java.util.concurrent.CompletableFuture<>();
        ex.execute( () -> later.complete( Boolean.TRUE ) );   // an engine started again in this JVM still refreshes
        org.junit.jupiter.api.Assertions.assertTrue( later.get( 10, java.util.concurrent.TimeUnit.SECONDS ) );
    }
}
