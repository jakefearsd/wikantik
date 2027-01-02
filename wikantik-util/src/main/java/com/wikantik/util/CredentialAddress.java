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
package com.wikantik.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * To and from which addresses a password, a token or a signing key may travel (SA-131): over HTTPS to any host, over plain
 * HTTP inside a private network only. Judged by the address as it is written: no name is looked up. Link-local addresses are
 * refused, because a cloud machine's metadata service has one, and so is an address that carries a user name itself.
 */
public final class CredentialAddress {

    private static final Logger LOG = LogManager.getLogger( CredentialAddress.class );

    private static final Pattern IPV4 = Pattern.compile( "\\d{1,3}(\\.\\d{1,3}){3}" );
    /** One label, as a container's name, or an ending that public DNS does not hand out. */
    private static final Pattern PRIVATE_NAME = Pattern.compile( "[a-z][a-z0-9-]*|[a-z0-9.-]+\\.(lan|internal|local|home\\.arpa)" );

    private CredentialAddress() {
    }

    /** What the setting or form field {@code name} must be. Never holds the refused address, which may carry a password. */
    public static String refusal( final String name ) {
        return name + " must be https, or http to a private IP address, to a name without a dot, or to a name ending in "
                + ".lan, .internal, .local or .home.arpa, and must not contain a user name";
    }

    /** As {@link #isAllowed(URI)}; false for text that is no address. */
    public static boolean isAllowed( final String address ) {
        try {
            return address != null && isAllowed( new URI( address.trim() ) );
        } catch ( final URISyntaxException e ) {
            LOG.debug( "Not an address: {}", e.getReason() );
            return false;
        }
    }

    /** True when a credential or a key may travel to or from {@code address}. */
    public static boolean isAllowed( final URI address ) {
        final String host = address.getHost();
        if ( host == null || address.getScheme() == null || address.getRawUserInfo() != null ) {
            return false;
        }
        return switch ( address.getScheme().toLowerCase( Locale.ROOT ) ) {
            case "https" -> true;
            case "http" -> isPrivate( host.toLowerCase( Locale.ROOT ) );
            default -> false;
        };
    }

    private static boolean isPrivate( final String host ) {
        if ( !IPV4.matcher( host ).matches() && !host.startsWith( "[" ) ) {
            return PRIVATE_NAME.matcher( host ).matches();
        }
        try {
            final InetAddress ip = InetAddress.getByName( host ); // written as a number, so nothing is looked up
            final boolean v4 = ip.getAddress().length == 4;
            return ip.isLoopbackAddress() || ( v4 ? ip.isSiteLocalAddress() : ( ip.getAddress()[ 0 ] & 0xFE ) == 0xFC );
        } catch ( final UnknownHostException e ) {
            LOG.warn( "{} is not an IP address: {}", host, e.getMessage() );
            return false;
        }
    }
}
