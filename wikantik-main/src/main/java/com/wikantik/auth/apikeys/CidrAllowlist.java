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

import com.wikantik.util.HttpUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The address ranges whose callers {@link AbstractApiAccessFilter} lets in without a key. */
public final class CidrAllowlist {

    /** One parsed CIDR allowlist entry (network bytes + prefix length). */
    public record CidrEntry( byte[] network, int prefixLen ) { }

    private final List< CidrEntry > entries;
    private final Logger log;

    CidrAllowlist( final String cidrsProperty, final Logger log ) {
        this.entries = parse( cidrsProperty, log );
        this.log = log;
    }

    List< CidrEntry > entries() {
        return entries;
    }

    /** Whether the request comes from a listed range, and not from there on behalf of somebody unknown. */
    boolean admits( final HttpServletRequest request ) {
        if ( entries.isEmpty() || HttpUtil.isForwardedByUnknown( request ) ) {
            return false;
        }
        final String remoteAddr = request.getRemoteAddr();
        final byte[] addr;
        try {
            addr = InetAddress.getByName( remoteAddr ).getAddress();
        } catch ( final UnknownHostException e ) {
            log.warn( "Could not resolve remote address '{}': {}", remoteAddr, e.getMessage() );
            return false;
        }
        return entries.stream().anyMatch( cidr -> matches( addr, cidr ) );
    }

    /** True when {@code addr} (raw IPv4 or IPv6 bytes) lies inside {@code cidr}; an address of the other family never matches. */
    public static boolean matches( final byte[] addr, final CidrEntry cidr ) {
        if ( addr.length != cidr.network().length ) {
            return false;
        }
        final int fullBytes = cidr.prefixLen() / 8;
        final int remainingBits = cidr.prefixLen() % 8;
        for ( int i = 0; i < fullBytes; i++ ) {
            if ( addr[ i ] != cidr.network()[ i ] ) {
                return false;
            }
        }
        if ( remainingBits > 0 ) {
            final int mask = 0xFF << ( 8 - remainingBits );
            if ( ( addr[ fullBytes ] & mask ) != ( cidr.network()[ fullBytes ] & mask ) ) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses a comma-separated list of {@code address/prefix} entries. A malformed entry is logged and skipped, never
     * fatal, so a typo narrows the allowlist rather than widening it.
     *
     * @return the parsed entries (unmodifiable); empty for a null or blank property
     */
    public static List< CidrEntry > parse( final String cidrsProperty ) {
        return parse( cidrsProperty, LogManager.getLogger( CidrAllowlist.class ) );
    }

    private static List< CidrEntry > parse( final String cidrsProperty, final Logger log ) {
        if ( cidrsProperty == null || cidrsProperty.isBlank() ) {
            return Collections.emptyList();
        }
        final List< CidrEntry > result = new ArrayList<>();
        for ( final String entry : cidrsProperty.split( "," ) ) {
            final String trimmed = entry.strip();
            if ( trimmed.isEmpty() ) {
                continue;
            }
            try {
                final String[] parts = trimmed.split( "/" );
                if ( parts.length != 2 ) {
                    log.warn( "Malformed CIDR entry (missing prefix length): '{}'", trimmed );
                    continue;
                }
                final byte[] network = InetAddress.getByName( parts[ 0 ].strip() ).getAddress();
                final int prefixLen = Integer.parseInt( parts[ 1 ].strip() );
                final int maxPrefix = network.length * 8;
                if ( prefixLen < 0 || prefixLen > maxPrefix ) {
                    log.warn( "Malformed CIDR entry (prefix out of range): '{}'", trimmed );
                    continue;
                }
                result.add( new CidrEntry( network, prefixLen ) );
            } catch ( final UnknownHostException | NumberFormatException e ) {
                log.warn( "Malformed CIDR entry '{}': {}", trimmed, e.getMessage() );
            }
        }
        return Collections.unmodifiableList( result );
    }
}
