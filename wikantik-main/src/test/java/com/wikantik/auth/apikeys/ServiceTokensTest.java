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

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which access tokens of the identity provider name a calling program (ICL-11), and which do not. */
class ServiceTokensTest {

    private static final String ISSUER = "https://auth.example.com/realms/internal";

    private RSAKey key;
    private HttpServer provider;
    private volatile String published;

    @BeforeEach
    void setUp() throws Exception {
        key = new RSAKeyGenerator( 2048 ).keyID( "k1" ).generate();
        published = new JWKSet( key.toPublicJWK() ).toString();
        provider = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        provider.createContext( "/certs", exchange -> {
            final byte[] body = published.getBytes( StandardCharsets.UTF_8 );
            exchange.getResponseHeaders().add( "Content-Type", "application/json" );
            exchange.sendResponseHeaders( 200, body.length );
            exchange.getResponseBody().write( body );
            exchange.close();
        } );
        provider.start();
    }

    @AfterEach
    void tearDown() {
        provider.stop( 0 );
    }

    private Properties settings() {
        final Properties p = new Properties();
        p.setProperty( ServiceTokens.PROP_ISSUER, ISSUER );
        p.setProperty( ServiceTokens.PROP_KEYS_URI, "http://localhost:" + provider.getAddress().getPort() + "/certs" );
        return p;
    }

    private ServiceTokens tokens() {
        return ServiceTokens.from( settings() ).orElseThrow();
    }

    /** What Keycloak puts in a client-credentials access token, changed by {@code change}. */
    private static JWTClaimsSet claims( final Consumer< JWTClaimsSet.Builder > change ) {
        final JWTClaimsSet.Builder b = new JWTClaimsSet.Builder().issuer( ISSUER ).subject( "sub-1" ).audience( "api-wikantik" )
                .expirationTime( Date.from( Instant.now().plusSeconds( 300 ) ) ).issueTime( new Date() )
                .claim( "typ", "Bearer" ).claim( "azp", "svc-wikantikoncall" );
        change.accept( b );
        return b.build();
    }

    private String signed( final JOSEObjectType type, final Consumer< JWTClaimsSet.Builder > change ) throws Exception {
        final SignedJWT jwt = new SignedJWT( new JWSHeader.Builder( JWSAlgorithm.RS256 ).keyID( "k1" ).type( type ).build(), claims( change ) );
        jwt.sign( new RSASSASigner( key ) );
        return jwt.serialize();
    }

    private String signed( final Consumer< JWTClaimsSet.Builder > change ) throws Exception {
        return signed( JOSEObjectType.JWT, change );
    }

    @Test
    void anAccessTokenForThisProductNamesItsCallerByIssuerAndSubject() throws Exception {
        final Optional< ApiKeyService.ServiceIdentity > caller = Optional.of( new ApiKeyService.ServiceIdentity( ISSUER, "sub-1" ) );
        final ServiceTokens tokens = tokens();
        assertEquals( caller, tokens.check( signed( b -> { } ) ) );
        assertEquals( caller, tokens.check( signed( new JOSEObjectType( "at+jwt" ), b -> b.claim( "typ", null ) ) ),
                "RFC 9068 says it in the header" );
    }

    @Test
    void aTokenThatIsNotForThisProductAloneIsRefused() throws Exception {
        final ServiceTokens tokens = tokens();
        assertTrue( tokens.check( signed( b -> b.audience( "api-wikantikwork" ) ) ).isEmpty(), "another product's" );
        assertTrue( tokens.check( signed( b -> b.audience( List.of( "api-wikantik", "api-wikantikwork" ) ) ) ).isEmpty(), "two audiences" );
        assertTrue( tokens.check( signed( b -> b.audience( ( String ) null ) ) ).isEmpty(), "no audience" );
        assertTrue( tokens.check( signed( b -> b.issuer( "https://auth.example.com/realms/accounts" ) ) ).isEmpty(), "another realm" );
    }

    @Test
    void aTokenThatIsNoAccessTokenIsRefused() throws Exception {
        final ServiceTokens tokens = tokens();
        for ( final String typ : new String[] { "ID", "Refresh", "Logout", "DPoP" } ) {
            assertTrue( tokens.check( signed( b -> b.claim( "typ", typ ) ) ).isEmpty(), typ );
            assertTrue( tokens.check( signed( new JOSEObjectType( "at+jwt" ), b -> b.claim( "typ", typ ) ) ).isEmpty(), typ );
        }
        assertTrue( tokens.check( signed( b -> b.claim( "typ", null ) ) ).isEmpty(), "nothing says that it is one" );
        assertTrue( tokens.check( signed( new JOSEObjectType( "logout+jwt" ), b -> { } ) ).isEmpty() );
    }

    @Test
    void anExpiredEndlessOrNamelessTokenIsRefused() throws Exception {
        final ServiceTokens tokens = tokens();
        assertTrue( tokens.check( signed( b -> b.expirationTime( Date.from( Instant.now().minusSeconds( 120 ) ) ) ) ).isEmpty() );
        assertTrue( tokens.check( signed( b -> b.expirationTime( null ) ) ).isEmpty() );
        assertTrue( tokens.check( signed( b -> b.notBeforeTime( Date.from( Instant.now().plusSeconds( 120 ) ) ) ) ).isEmpty() );
        assertTrue( tokens.check( signed( b -> b.subject( null ) ) ).isEmpty() );
        assertTrue( tokens.check( signed( b -> b.subject( " " ) ) ).isEmpty() );
    }

    @Test
    void aTokenTheProviderDidNotSignIsRefused() throws Exception {
        final ServiceTokens tokens = tokens();
        final RSAKey stranger = new RSAKeyGenerator( 2048 ).keyID( "k1" ).generate();
        final SignedJWT forged = new SignedJWT( new JWSHeader.Builder( JWSAlgorithm.RS256 ).keyID( "k1" ).build(), claims( b -> { } ) );
        forged.sign( new RSASSASigner( stranger ) );
        assertTrue( tokens.check( forged.serialize() ).isEmpty() );

        final SignedJWT withThePublicKeyAsSecret = new SignedJWT( new JWSHeader.Builder( JWSAlgorithm.HS256 ).keyID( "k1" ).build(), claims( b -> { } ) );
        withThePublicKeyAsSecret.sign( new MACSigner( key.toRSAPublicKey().getEncoded() ) );
        assertTrue( tokens.check( withThePublicKeyAsSecret.serialize() ).isEmpty() );

        assertTrue( tokens.check( new PlainJWT( claims( b -> { } ) ).serialize() ).isEmpty(), "unsigned" );
        assertTrue( tokens.check( "a.b.c" ).isEmpty() );
        assertTrue( tokens.check( "" ).isEmpty() );
        assertTrue( tokens.check( null ).isEmpty() );
    }

    @Test
    void theKeysAreKeptWhileTheProviderIsDown() throws Exception {
        final ServiceTokens tokens = tokens();
        assertTrue( tokens.check( signed( b -> { } ) ).isPresent() );
        provider.stop( 0 );
        assertTrue( tokens.check( signed( b -> b.subject( "sub-2" ) ) ).isPresent() );
    }

    @Test
    void withoutTheKeysNobodyCanSayWhetherATokenIsGood() throws Exception {
        final ServiceTokens tokens = tokens();
        final String token = signed( b -> { } );
        provider.stop( 0 );
        for ( int call = 1; call < 6; call++ ) { // also when asking again so soon is not allowed
            assertThrows( ServiceTokens.KeysUnavailableException.class, () -> tokens.check( token ) );
        }
    }

    @Test
    void offUnlessTheIssuerAndTheAddressOfItsKeysAreSet() {
        assertTrue( ServiceTokens.from( new Properties() ).isEmpty() );
        for ( final String missing : List.of( ServiceTokens.PROP_ISSUER, ServiceTokens.PROP_KEYS_URI ) ) {
            final Properties p = settings();
            p.setProperty( missing, " " );
            assertTrue( ServiceTokens.from( p ).isEmpty(), missing );
        }
        final Properties p = settings();
        p.setProperty( ServiceTokens.PROP_KEYS_URI, "not an address" );
        assertTrue( ServiceTokens.from( p ).isEmpty() );
    }

    private static boolean takesKeysFrom( final String address ) {
        final Properties p = new Properties();
        p.setProperty( ServiceTokens.PROP_ISSUER, ISSUER );
        p.setProperty( ServiceTokens.PROP_KEYS_URI, address );
        return ServiceTokens.from( p ).isPresent();
    }

    /** Whoever can change the keys on their way can make tokens; over plain HTTP that is anybody on the way. */
    @ParameterizedTest
    @ValueSource( strings = { "https://auth.example.com/certs", "HTTPS://auth.example.com/certs", "http://localhost:8089/certs", "http://127.0.0.1/certs",
            "http://[::1]:8089/certs", "http://192.168.5.52:8089/certs", "http://10.0.0.1/certs", "http://172.16.0.1/certs", "http://[fd00::1]/certs",
            "http://docker2.lan:8089/certs", "http://DOCKER2.LAN/certs", "http://keycloak:8080/certs", "http://keys.internal/certs",
            "http://keys.home.arpa/certs", "http://keys.local/certs" } )
    void theKeysComeOverHttpsOrFromAPrivateNetwork( final String address ) {
        assertTrue( takesKeysFrom( address ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "http://auth.example.com/certs", "http://8.8.8.8/certs", "http://169.254.169.254/certs", "http://0.0.0.0/certs", "http://172.32.0.1/certs",
            "http://[2001:db8::1]/certs", "http://[fe80::1]/certs", "http://docker2.lan.example.com/certs", "http://docker2.lan./certs",
            "http://134744072/certs", "http://0x08080808/certs", "http://localhost@evil.com/certs", "https://user:pw@auth.example.com/certs", "http:///certs", "https:///certs",
            "file:///etc/keys", "ftp://localhost/certs", "jar:file:/x.jar!/certs", "docker2.lan:8089/certs", "/certs" } )
    void keysFromAnywhereElseAreNotTaken( final String address ) {
        assertFalse( takesKeysFrom( address ) );
    }

    /** A person's ID token names the sign-in client as its audience and is signed with the same keys (ICL-11). */
    @ParameterizedTest
    @ValueSource( strings = { "wikantik.sso.oidc.clientId", "wikantik.sso.staff.clientId" } )
    void theAudienceIsNeverASignInClient( final String clientId ) {
        final Properties p = settings();
        p.setProperty( clientId, " api-wikantik " );
        assertTrue( ServiceTokens.from( p ).isEmpty() );
        p.setProperty( clientId, "wikantik" );
        assertTrue( ServiceTokens.from( p ).isPresent() );
        p.setProperty( ServiceTokens.PROP_AUDIENCE, "wikantik" );
        assertTrue( ServiceTokens.from( p ).isEmpty() );
    }

    @Test
    void theAudienceIsASetting() throws Exception {
        final Properties p = settings();
        p.setProperty( ServiceTokens.PROP_AUDIENCE, "api-other" );
        final ServiceTokens tokens = ServiceTokens.from( p ).orElseThrow();
        assertTrue( tokens.check( signed( b -> b.audience( "api-other" ) ) ).isPresent() );
        assertTrue( tokens.check( signed( b -> { } ) ).isEmpty() );
    }

    @Test
    void aKeyOfTheWikiIsNotTakenForAToken() {
        assertTrue( ServiceTokens.looksLikeToken( "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2ln" ) );
        assertTrue( ServiceTokens.looksLikeToken( "eyJhbGciOiJSUzI1NiJ9" ), "one cut short is a bad token, not a guest's" );
        assertFalse( ServiceTokens.looksLikeToken( "wkk_abc" ) );
        assertFalse( ServiceTokens.looksLikeToken( "wkk_a.b.c" ) );
        assertFalse( ServiceTokens.looksLikeToken( "" ) );
    }
}
