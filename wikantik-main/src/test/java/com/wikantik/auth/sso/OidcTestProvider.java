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

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * An OpenID Connect provider on this machine that remembers what it was asked. It checks the client and the PKCE proof as
 * a real one does, and every answer can be bent by a test before the browser goes there.
 */
final class OidcTestProvider implements AutoCloseable {

    static final String CLIENT = "wikantik";
    static final String SECRET = "a-client-secret-of-more-than-thirty-two-bytes";

    /** One request to the provider: headers by lower-case name, and the form or query. */
    record Asked( String method, String path, Map< String, String > headers, Map< String, String > parameters ) { }

    static final RSAKey KEY = rsa( "k1" );
    static final RSAKey STRANGERS_KEY = rsa( "k1" );
    static final ECKey EC_KEY = ec();

    private final HttpServer server;
    final String issuer;
    final List< Asked > asked = new CopyOnWriteArrayList<>();

    /** Overrides of the discovery document; a null value leaves the entry out. */
    final Map< String, Object > metadata = new LinkedHashMap<>();
    /** Overrides of the ID token's claims; a null value leaves the claim out. */
    final Map< String, Object > idToken = new LinkedHashMap<>();
    /** The user info answer; null answers 401 with a bearer error. */
    Map< String, Object > userInfo = new LinkedHashMap<>( Map.of( "sub", "alice-sub" ) );
    /** A user info answer that is sent as it is, with this status, in place of {@link #userInfo}. */
    String rawUserInfo;
    int userInfoStatus = 200;
    String userInfoType = "application/json";
    JWSAlgorithm algorithm = JWSAlgorithm.RS256;
    RSAKey signingKey = KEY;
    /** The type in the header of everything signed; null leaves it out. */
    String type;
    boolean unsigned;
    boolean withoutIdToken;
    int metadataStatus = 200;
    int tokenStatus = 200;
    /** Milliseconds the token endpoint takes. */
    long tokenDelay;

    private String challenge;
    private String redirectUri;

    OidcTestProvider() throws IOException {
        this( "accounts" );
    }

    OidcTestProvider( final String realm ) throws IOException {
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.setExecutor( Executors.newVirtualThreadPerTaskExecutor() );
        issuer = "http://localhost:" + server.getAddress().getPort() + "/realms/" + realm;
        server.createContext( "/", this::answer );
        server.start();
    }

    @Override
    public void close() {
        server.stop( 0 );
    }

    String discoveryUri() {
        return issuer + "/.well-known/openid-configuration";
    }

    private static RSAKey rsa( final String id ) {
        try {
            return new RSAKeyGenerator( 2048 ).keyID( id ).generate();
        } catch( final JOSEException e ) {
            throw new IllegalStateException( e );
        }
    }

    private static ECKey ec() {
        try {
            return new ECKeyGenerator( Curve.P_256 ).keyID( "e1" ).generate();
        } catch( final JOSEException e ) {
            throw new IllegalStateException( e );
        }
    }

    private void answer( final HttpExchange exchange ) throws IOException {
        final Map< String, String > headers = exchange.getRequestHeaders().entrySet().stream()
                .collect( Collectors.toMap( h -> h.getKey().toLowerCase( java.util.Locale.ROOT ), h -> h.getValue().getFirst() ) );
        final String body = new String( exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
        final String query = exchange.getRequestURI().getRawQuery();
        final Asked request = new Asked( exchange.getRequestMethod(), exchange.getRequestURI().getPath(), headers,
                decode( body.isEmpty() ? query : body ) );
        asked.add( request );
        final String path = request.path().substring( request.path().lastIndexOf( '/' ) + 1 );
        switch( path ) {
            case "openid-configuration" -> send( exchange, metadataStatus, "application/json", JSONObjectUtils.toJSONString( metadata() ) );
            case "keys" -> send( exchange, 200, "application/json",
                    new JWKSet( List.of( KEY.toPublicJWK(), EC_KEY.toPublicJWK() ) ).toString() );
            case "token" -> token( exchange, request );
            case "userinfo" -> userInfo( exchange );
            default -> send( exchange, 404, "text/plain", "" );
        }
    }

    private Map< String, Object > metadata() {
        final Map< String, Object > all = new LinkedHashMap<>();
        all.put( "issuer", issuer );
        all.put( "authorization_endpoint", issuer + "/auth" );
        all.put( "token_endpoint", issuer + "/token" );
        all.put( "userinfo_endpoint", issuer + "/userinfo" );
        all.put( "end_session_endpoint", issuer + "/logout" );
        all.put( "jwks_uri", issuer + "/keys" );
        all.put( "response_types_supported", List.of( "code" ) );
        all.put( "subject_types_supported", List.of( "public" ) );
        all.put( "id_token_signing_alg_values_supported", List.of( "RS256" ) );
        all.put( "token_endpoint_auth_methods_supported", List.of( "client_secret_basic", "client_secret_post" ) );
        all.put( "code_challenge_methods_supported", List.of( "plain", "S256" ) );
        return bent( all, metadata );
    }

    private static Map< String, Object > bent( final Map< String, Object > all, final Map< String, Object > overrides ) {
        overrides.forEach( ( name, value ) -> {
            if( value == null ) {
                all.remove( name );
            } else {
                all.put( name, value );
            }
        } );
        return all;
    }

    private void token( final HttpExchange exchange, final Asked request ) throws IOException {
        if( tokenDelay > 0 ) {
            try {
                Thread.sleep( tokenDelay );
            } catch( final InterruptedException e ) {
                Thread.currentThread().interrupt();
            }
        }
        final String basic = "Basic " + Base64.getEncoder().encodeToString( ( CLIENT + ":" + SECRET ).getBytes( StandardCharsets.UTF_8 ) );
        final Map< String, String > sent = request.parameters();
        if( tokenStatus != 200 || !basic.equals( request.headers().get( "authorization" ) ) ) {
            send( exchange, tokenStatus == 200 ? 401 : tokenStatus, "application/json", "{\"error\":\"invalid_client\"}" );
        } else if( !"authorization_code".equals( sent.get( "grant_type" ) ) || !"the-code".equals( sent.get( "code" ) )
                || !redirectUri.equals( sent.get( "redirect_uri" ) ) || !challenge.equals( s256( sent.get( "code_verifier" ) ) ) ) {
            send( exchange, 400, "application/json", "{\"error\":\"invalid_grant\"}" );
        } else {
            send( exchange, 200, "application/json", "{\"access_token\":\"the-access-token\",\"token_type\":\"Bearer\","
                    + "\"expires_in\":300" + ( withoutIdToken ? "" : ",\"id_token\":\"" + idToken() + "\"" ) + "}" );
        }
    }

    private String idToken() {
        final Instant now = Instant.now();
        final Map< String, Object > all = new LinkedHashMap<>();
        all.put( "iss", issuer );
        all.put( "sub", "alice-sub" );
        all.put( "aud", CLIENT );
        all.put( "exp", Date.from( now.plusSeconds( 300 ) ) );
        all.put( "iat", Date.from( now ) );
        all.put( "sid", "provider-session" );
        all.put( "preferred_username", "alice" );
        final JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder();
        bent( all, idToken ).forEach( claims::claim );
        return unsigned ? new PlainJWT( claims.build() ).serialize() : sign( claims.build() );
    }

    String sign( final JWTClaimsSet claims ) {
        try {
            final JWSHeader.Builder header = new JWSHeader.Builder( algorithm );
            if( type != null ) {
                header.type( new JOSEObjectType( type ) );
            }
            final JWSSigner signer;
            if( JWSAlgorithm.Family.HMAC_SHA.contains( algorithm ) ) {
                signer = new MACSigner( SECRET );
            } else if( JWSAlgorithm.Family.EC.contains( algorithm ) ) {
                signer = new ECDSASigner( EC_KEY );
                header.keyID( EC_KEY.getKeyID() );
            } else {
                signer = new RSASSASigner( signingKey );
                header.keyID( signingKey.getKeyID() );
            }
            final SignedJWT jwt = new SignedJWT( header.build(), claims );
            jwt.sign( signer );
            return jwt.serialize();
        } catch( final JOSEException e ) {
            throw new IllegalStateException( e );
        }
    }

    private void userInfo( final HttpExchange exchange ) throws IOException {
        if( rawUserInfo != null ) {
            send( exchange, userInfoStatus, userInfoType, rawUserInfo );
        } else if( userInfo == null ) {
            exchange.getResponseHeaders().add( "WWW-Authenticate", "Bearer error=\"invalid_token\"" );
            send( exchange, 401, "application/json", "" );
        } else {
            send( exchange, 200, "application/json", JSONObjectUtils.toJSONString( userInfo ) );
        }
    }

    private static void send( final HttpExchange exchange, final int status, final String type, final String body ) throws IOException {
        final byte[] bytes = body.getBytes( StandardCharsets.UTF_8 );
        exchange.getResponseHeaders().add( "Content-Type", type );
        exchange.sendResponseHeaders( status, bytes.length == 0 ? -1 : bytes.length );
        if( bytes.length > 0 ) {
            exchange.getResponseBody().write( bytes );
        }
        exchange.close();
    }

    /** The person signs in: what the provider sends the browser back with, for the address the wiki sent it to. */
    Map< String, String > approve( final String authorizationAddress ) {
        final Map< String, String > sent = SsoTestBrowser.query( authorizationAddress );
        challenge = sent.get( "code_challenge" );
        redirectUri = sent.get( "redirect_uri" );
        final Map< String, String > back = new LinkedHashMap<>();
        back.put( "state", sent.get( "state" ) );
        back.put( "code", "the-code" );
        return back;
    }

    List< Asked > askedAt( final String endpoint ) {
        return asked.stream().filter( a -> a.path().endsWith( "/" + endpoint ) ).toList();
    }

    private static String s256( final String verifier ) {
        try {
            return verifier == null ? null : Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance( "SHA-256" ).digest( verifier.getBytes( StandardCharsets.US_ASCII ) ) );
        } catch( final java.security.NoSuchAlgorithmException e ) {
            throw new IllegalStateException( e );
        }
    }

    static String encode( final Map< String, String > parameters ) {
        return parameters.entrySet().stream().map( p -> URLEncoder.encode( p.getKey(), StandardCharsets.UTF_8 ) + "="
                + URLEncoder.encode( p.getValue(), StandardCharsets.UTF_8 ) ).collect( Collectors.joining( "&" ) );
    }

    private static Map< String, String > decode( final String form ) {
        final Map< String, String > found = new TreeMap<>();
        if( form != null && !form.isEmpty() ) {
            for( final String pair : form.split( "&" ) ) {
                final int eq = pair.indexOf( '=' );
                found.put( URLDecoder.decode( pair.substring( 0, eq ), StandardCharsets.UTF_8 ),
                        URLDecoder.decode( pair.substring( eq + 1 ), StandardCharsets.UTF_8 ) );
            }
        }
        return found;
    }
}
