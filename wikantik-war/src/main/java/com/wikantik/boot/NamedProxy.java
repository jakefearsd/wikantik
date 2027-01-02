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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * The reverse proxy in front of the wiki, given by host name or address. A name is looked up again now and then, since
 * a proxy's container can come back under another address and its old one can go to somebody else.
 */
final class NamedProxy {

    /** Looks a host name up. */
    @FunctionalInterface
    interface Lookup {
        InetAddress[] addresses( String host ) throws UnknownHostException;
    }

    private static final Logger LOG = LogManager.getLogger( NamedProxy.class );
    private static final long STALE_NANOS = TimeUnit.SECONDS.toNanos( 30 );
    /** A caller that is not the proxy may be the proxy under a new address, so it prompts a lookup, but not each time. */
    private static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos( 1 );

    private final List< String > hosts;
    private final Lookup lookup;
    private final LongSupplier clock;
    private final ReentrantLock refreshing = new ReentrantLock();
    private volatile Known known = new Known( Set.of(), 0L, true );

    private record Known( Set< String > addresses, long at, boolean never ) { }

    /** @param hosts comma-separated host names or addresses */
    NamedProxy( final String hosts ) {
        this( hosts, InetAddress::getAllByName, System::nanoTime );
    }

    NamedProxy( final String hosts, final Lookup lookup, final LongSupplier clock ) {
        this.hosts = Arrays.stream( hosts.split( "," ) ).map( String::trim ).filter( h -> !h.isEmpty() ).toList();
        this.lookup = lookup;
        this.clock = clock;
    }

    /** Whether a connection from {@code address} comes from the proxy. */
    boolean is( final String address ) {
        final Known before = known;
        final boolean found = before.addresses().contains( address );
        if ( before.never() || clock.getAsLong() - before.at() > ( found ? STALE_NANOS : RETRY_NANOS ) ) {
            refresh( before );
            return known.addresses().contains( address );
        }
        return found;
    }

    /** One thread looks up; the others go on with what is known, except the very first, who have nothing to go on. */
    private void refresh( final Known seen ) {
        if ( seen.never() ) {
            refreshing.lock();
        } else if ( !refreshing.tryLock() ) {
            return;
        }
        try {
            if ( known == seen ) {
                known = new Known( lookedUp( seen.addresses() ), clock.getAsLong(), false );
            }
        } finally {
            refreshing.unlock();
        }
    }

    private Set< String > lookedUp( final Set< String > last ) {
        final Set< String > addresses = new HashSet<>();
        for ( final String host : hosts ) {
            try {
                for ( final InetAddress a : lookup.addresses( host ) ) {
                    addresses.add( a.getHostAddress() );
                }
            } catch ( final UnknownHostException e ) {
                LOG.warn( "The reverse proxy '{}' (wikantik.proxy.address) was not found; {}: {}", host,
                        last.isEmpty() ? "no forwarded address is believed until it is" : "its last address stays in use", e.getMessage() );
                addresses.addAll( last );
            }
        }
        return Set.copyOf( addresses );
    }
}
