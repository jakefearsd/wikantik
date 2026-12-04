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
package com.wikantik.ha;

import java.net.InetAddress;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.Properties;

/** Lease-mode configuration; every key is declared in {@code ini/wikantik.properties}. */
public record HaConfig( HaMode mode, String holderId, Duration lease, Duration renew, Duration deadline,
                        Duration poll, Duration refresh, Duration drain, Duration holdWindow, URI probeUrl ) {

    public static final String KEY_MODE = "wikantik.ha.mode";
    public static final String KEY_HOLDER_ID = "wikantik.ha.holderId";
    public static final String KEY_LEASE = "wikantik.ha.lease.seconds";
    public static final String KEY_RENEW = "wikantik.ha.lease.renewSeconds";
    public static final String KEY_DEADLINE = "wikantik.ha.lease.deadlineSeconds";
    public static final String KEY_POLL = "wikantik.ha.standby.pollSeconds";
    public static final String KEY_REFRESH = "wikantik.ha.standby.refreshSeconds";
    public static final String KEY_DRAIN = "wikantik.ha.drain.seconds";
    public static final String KEY_HOLD = "wikantik.ha.failover.holdMinutes";
    public static final String KEY_PROBE = "wikantik.ha.probeUrl";

    public static final String KEY_VERSION = "wikantik.ha.version";

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * The version this container writes to the lease row's {@code holder_version} and compares in the boot preference
     * (rule D3.2): {@value #KEY_VERSION}, for tests that give two slots of one build different versions; blank means
     * {@link com.wikantik.api.Release#VERSTR}. Nothing else reads it.
     */
    public static String version( final Properties p ) {
        final String v = p.getProperty( KEY_VERSION );
        return v == null || v.isBlank() ? com.wikantik.api.Release.VERSTR : v.trim();
    }

    /**
     * The single-mode configuration: the declared defaults, holder {@code single}. Single mode reads no other HA key,
     * so a stray bad lease setting never refuses a single-mode start.
     */
    public static final HaConfig SINGLE_MODE = new HaConfig( HaMode.SINGLE, "single", Duration.ofSeconds( 30 ),
            Duration.ofSeconds( 10 ), Duration.ofSeconds( 20 ), Duration.ofSeconds( 5 ), Duration.ofSeconds( 30 ),
            Duration.ofSeconds( 10 ), Duration.ofMinutes( 30 ), URI.create( "http://127.0.0.1:8080/api/health" ) );

    /** Looks up this host's name for the holder id; a seam for tests. */
    @FunctionalInterface
    interface HostName {
        String get() throws java.io.IOException;
    }

    private static final HostName LOCAL_HOST = () -> InetAddress.getLocalHost().getHostName();

    public static HaConfig from( final Properties p ) {
        return from( p, LOCAL_HOST );
    }

    /** As {@link #from(Properties)}, with the host-name lookup given; for tests. */
    static HaConfig from( final Properties p, final HostName hostName ) {
        final String modeText = p.getProperty( KEY_MODE, "single" ).trim();
        final HaMode mode;
        try {
            mode = HaMode.valueOf( modeText.toUpperCase( Locale.ROOT ) );
        } catch ( final IllegalArgumentException e ) {
            throw new IllegalArgumentException( KEY_MODE + " must be 'single' or 'lease', not '" + modeText + "'", e );
        }
        if ( mode != HaMode.LEASE ) {
            return SINGLE_MODE;      // no host lookup (it can block on DNS), no lease key read or checked
        }
        final Duration lease = seconds( p, KEY_LEASE, 30 );
        final Duration renew = seconds( p, KEY_RENEW, 10 );
        final Duration deadline = seconds( p, KEY_DEADLINE, 20 );
        if ( renew.compareTo( deadline ) >= 0 || deadline.compareTo( lease ) >= 0 ) {
            throw new IllegalArgumentException( "Require " + KEY_RENEW + " < " + KEY_DEADLINE + " < " + KEY_LEASE
                    + " but got " + renew.toSeconds() + " / " + deadline.toSeconds() + " / " + lease.toSeconds() );
        }
        final String probe = p.getProperty( "wikantik.ha.probeUrl", "http://127.0.0.1:8080/api/health" ).trim();
        return new HaConfig( mode, holderId( p.getProperty( KEY_HOLDER_ID, "" ), hostName ), lease, renew, deadline,
                seconds( p, KEY_POLL, 5 ), seconds( p, KEY_REFRESH, 30 ), seconds( p, KEY_DRAIN, 10 ),
                Duration.ofMinutes( number( p, KEY_HOLD, 30 ) ),
                URI.create( probe ) );
    }

    /**
     * The holder id, unique to this process: the configured prefix (blank: the host name) plus a dash and 8 random
     * hex characters made now. Two containers given the same id, or one container restarted, are different holders.
     */
    private static String holderId( final String configured, final HostName hostName ) {
        return prefix( configured, hostName ) + "-" + String.format( "%08x", RANDOM.nextInt() );
    }

    private static String prefix( final String configured, final HostName hostName ) {
        if ( !configured.isBlank() ) return configured.trim();
        String host;
        try {
            host = hostName.get();
        } catch ( final java.io.IOException e ) {
            org.apache.logging.log4j.LogManager.getLogger( HaConfig.class )
                    .warn( "Could not resolve the host name for the HA holder id, using 'wikantik': {}", e.getMessage(), e );
            host = "wikantik";
        }
        return host;
    }

    private static Duration seconds( final Properties p, final String key, final long dflt ) {
        return Duration.ofSeconds( number( p, key, dflt ) );
    }

    private static long number( final Properties p, final String key, final long dflt ) {
        final String v = p.getProperty( key );
        if ( v == null || v.isBlank() ) return dflt;
        try {
            final long n = Long.parseLong( v.trim() );
            if ( n <= 0 ) throw new IllegalArgumentException( key + " must be positive, not " + n );
            return n;
        } catch ( final NumberFormatException e ) {
            throw new IllegalArgumentException( key + " must be a whole number, not '" + v + "'", e );
        }
    }
}
