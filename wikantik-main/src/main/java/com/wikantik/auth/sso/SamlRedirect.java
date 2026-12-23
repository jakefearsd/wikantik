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

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What a provider sent with the Redirect binding. The signature is one over the text of the address, not over the
 * message, so message and signature are taken from that text and never from the request's parameters: a container lists a
 * parameter that is there twice, or whose name is written another way, and the one acted on might not be the one that is
 * signed. Such an address is refused.
 */
final class SamlRedirect {

    private static final String REQUEST = "SAMLRequest";
    private static final String RESPONSE = "SAMLResponse";
    private static final String RELAY_STATE = "RelayState";
    private static final String ALGORITHM = "SigAlg";
    private static final String SIGNATURE = "Signature";
    private static final Set< String > NAMES = Set.of( REQUEST, RESPONSE, RELAY_STATE, ALGORITHM, SIGNATURE );

    /** The parameters of the binding, each value as it was sent. */
    private final Map< String, String > sent;

    private SamlRedirect( final Map< String, String > sent ) {
        this.sent = sent;
    }

    /** @throws IllegalArgumentException when the query can be read in two ways, or holds no message */
    static SamlRedirect read( final String query ) {
        final Map< String, String > sent = new HashMap<>();
        for( final String pair : Objects.requireNonNullElse( query, "" ).split( "&" ) ) {
            final int end = pair.indexOf( '=' );
            final String name = end < 0 ? pair : pair.substring( 0, end );
            final String meant = URLDecoder.decode( name, StandardCharsets.UTF_8 );
            if( NAMES.contains( meant ) ) {
                require( name.equals( meant ), "The address hides the name of a SAML parameter" );
                require( sent.put( name, end < 0 ? "" : pair.substring( end + 1 ) ) == null, "The address has a SAML parameter twice" );
            }
        }
        require( sent.containsKey( REQUEST ) != sent.containsKey( RESPONSE ), "The address must hold one SAML message" );
        return new SamlRedirect( sent );
    }

    private static void require( final boolean kept, final String broken ) {
        if( !kept ) {
            throw new IllegalArgumentException( broken );
        }
    }

    private String value( final String name ) {
        final String raw = sent.get( name );
        return raw == null ? null : URLDecoder.decode( raw, StandardCharsets.UTF_8 );
    }

    /** The message, still packed. */
    String message() {
        return value( sent.containsKey( REQUEST ) ? REQUEST : RESPONSE );
    }

    String relayState() {
        return value( RELAY_STATE );
    }

    boolean isSigned() {
        return sent.containsKey( SIGNATURE );
    }

    String algorithm() {
        final String algorithm = value( ALGORITHM );
        require( algorithm != null, "The signature names no algorithm" );
        return algorithm;
    }

    byte[] signature() {
        return Base64.getMimeDecoder().decode( value( SIGNATURE ) );
    }

    /** What the signature is over: the parameters in the order the binding has them, as they were sent. */
    byte[] signedPart() {
        return Stream.of( REQUEST, RESPONSE, RELAY_STATE, ALGORITHM ).filter( sent::containsKey ).map( name -> name + "=" + sent.get( name ) )
                .collect( Collectors.joining( "&" ) ).getBytes( StandardCharsets.UTF_8 );
    }
}
