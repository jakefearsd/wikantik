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
package com.wikantik.its.ha;

import com.sun.net.httpserver.HttpServer;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;

/** An identity provider as far as a wiki needs one to check a program's access token: a signing key and its public half at an address. */
final class TokenIssuer implements AutoCloseable {

    static final String NAME = "https://auth.it.example/realms/internal";

    private final KeyPair keys;
    private final HttpServer server;

    TokenIssuer() throws Exception {
        final KeyPairGenerator generator = KeyPairGenerator.getInstance( "RSA" );
        generator.initialize( 2048 );
        keys = generator.generateKeyPair();
        final RSAPublicKey open = ( RSAPublicKey ) keys.getPublic();
        final byte[] published = ( "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"it\",\"n\":\"" + number( open.getModulus() )
                + "\",\"e\":\"" + number( open.getPublicExponent() ) + "\"}]}" ).getBytes( StandardCharsets.UTF_8 );
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/certs", exchange -> {
            exchange.getResponseHeaders().add( "Content-Type", "application/json" );
            exchange.sendResponseHeaders( 200, published.length );
            exchange.getResponseBody().write( published );
            exchange.close();
        } );
        server.start();
    }

    String keysUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/certs";
    }

    /** An access token for the wiki as Keycloak writes one, good for {@code seconds} from now. */
    String token( final String subject, final long seconds ) throws Exception {
        final String text = base64( "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"it\"}".getBytes( StandardCharsets.UTF_8 ) ) + "."
                + base64( ( "{\"iss\":\"" + NAME + "\",\"aud\":\"api-wikantik\",\"typ\":\"Bearer\",\"sub\":\"" + subject + "\",\"exp\":"
                + ( Instant.now().getEpochSecond() + seconds ) + "}" ).getBytes( StandardCharsets.UTF_8 ) );
        final Signature signature = Signature.getInstance( "SHA256withRSA" );
        signature.initSign( keys.getPrivate() );
        signature.update( text.getBytes( StandardCharsets.US_ASCII ) );
        return text + "." + base64( signature.sign() );
    }

    @Override
    public void close() {
        server.stop( 0 );
    }

    /** A positive number as a JWK writes it: without the leading zero byte of two's complement. */
    private static String number( final java.math.BigInteger n ) {
        final byte[] b = n.toByteArray();
        return base64( b[ 0 ] == 0 ? java.util.Arrays.copyOfRange( b, 1, b.length ) : b );
    }

    private static String base64( final byte[] b ) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString( b );
    }
}
