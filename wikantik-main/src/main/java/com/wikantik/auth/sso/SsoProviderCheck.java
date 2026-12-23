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
package com.wikantik.auth.sso;

import com.wikantik.auth.sso.OidcDiscoverySelfCheck.DiscoveryFetcher;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Whether the identity provider answers, asked before a browser is sent there. The wiki keeps the discovery document it
 * read once, so without this a reader would be redirected to a provider that is down and land on a browser error page.
 * An answer is reused for a minute and an outage for a few seconds, so a run of sign-ins neither hammers the provider nor
 * waits for its timeouts one by one. One request asks at a time; the others go by the last answer meanwhile.
 */
final class SsoProviderCheck {

    private static final Logger LOG = LogManager.getLogger( SsoProviderCheck.class );

    private static final Duration TIMEOUT = Duration.ofSeconds( 3 );
    private static final long REUSE_UP = Duration.ofMinutes( 1 ).toNanos();
    private static final long REUSE_DOWN = Duration.ofSeconds( 15 ).toNanos();
    private static final int ATTEMPTS = 2;

    private record Answer( boolean reachable, long at ) { }

    private final String discoveryUri;
    private final DiscoveryFetcher fetcher;
    private final LongSupplier nanoClock;
    private final ReentrantLock asking = new ReentrantLock();
    private volatile Answer last;

    /** Checks {@code discoveryUri} over HTTP. */
    SsoProviderCheck( final String discoveryUri ) {
        this( discoveryUri, uri -> OidcDiscoverySelfCheck.httpFetcher( TIMEOUT ).fetch( uri ), System::nanoTime );
    }

    SsoProviderCheck( final String discoveryUri, final DiscoveryFetcher fetcher, final LongSupplier nanoClock ) {
        this.discoveryUri = discoveryUri;
        this.fetcher = fetcher;
        this.nanoClock = nanoClock;
    }

    /** True when the provider's discovery document answers 2xx, now or a moment ago. */
    boolean isReachable() {
        final Answer known = last;
        if( known != null && nanoClock.getAsLong() - known.at() < ( known.reachable() ? REUSE_UP : REUSE_DOWN ) ) {
            return known.reachable();
        }
        if( !asking.tryLock() ) {
            return known == null || known.reachable();
        }
        try {
            boolean reachable = false;
            for( int attempt = 1; attempt <= ATTEMPTS && !reachable; attempt++ ) {
                reachable = answers();
            }
            last = new Answer( reachable, nanoClock.getAsLong() );
            return reachable;
        } finally {
            asking.unlock();
        }
    }

    private boolean answers() {
        try {
            final int status = fetcher.fetch( discoveryUri ).status();
            if( status >= 200 && status < 300 ) {
                return true;
            }
            LOG.warn( "The identity provider's discovery document {} answered HTTP {}", discoveryUri, status );
        } catch( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while checking the identity provider at {}", discoveryUri );
        } catch( final Exception e ) {
            LOG.warn( "The identity provider at {} cannot be reached: {}", discoveryUri, e.toString() );
        }
        return false;
    }
}
