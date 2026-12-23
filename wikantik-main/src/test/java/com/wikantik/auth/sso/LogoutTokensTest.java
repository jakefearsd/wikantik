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

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.wikantik.auth.login.ProviderSession;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which logout tokens (OpenID Connect Back-Channel Logout) the wiki believes. */
class LogoutTokensTest {

    private static final String REALM = "https://auth.example/realms/accounts";
    private static final String EVENT = "http://schemas.openid.net/event/backchannel-logout";
    private static final Instant NOW = Instant.now().truncatedTo( java.time.temporal.ChronoUnit.SECONDS );

    private static RSAKey key;
    private static RSAKey strangersKey;
    private static LogoutTokens tokens;

    @BeforeAll
    static void keys() throws Exception {
        key = new RSAKeyGenerator( 2048 ).keyID( "k1" ).generate();
        strangersKey = new RSAKeyGenerator( 2048 ).keyID( "k1" ).generate();
        tokens = new LogoutTokens( new Issuer( REALM ), new ClientID( "wikantik" ),
                new ImmutableJWKSet<>( new JWKSet( key.toPublicJWK() ) ), Clock.systemUTC() );
    }

    private static JWTClaimsSet claims( final Consumer< JWTClaimsSet.Builder > change ) {
        final JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer( REALM ).audience( "wikantik" )
                .issueTime( Date.from( NOW ) ).expirationTime( Date.from( NOW.plusSeconds( 120 ) ) ).jwtID( "j1" )
                .subject( "alice-sub" ).claim( "sid", "s1" ).claim( "events", Map.of( EVENT, Map.of() ) );
        change.accept( claims );
        return claims.build();
    }

    private static String signed( final JWSHeader header, final JWSSigner signer, final JWTClaimsSet claims ) throws Exception {
        final SignedJWT jwt = new SignedJWT( header, claims );
        jwt.sign( signer );
        return jwt.serialize();
    }

    private static JWSHeader.Builder rs256() {
        return new JWSHeader.Builder( JWSAlgorithm.RS256 ).keyID( "k1" );
    }

    private static String token( final Consumer< JWTClaimsSet.Builder > change ) throws Exception {
        return signed( rs256().type( new JOSEObjectType( "logout+jwt" ) ).build(), new RSASSASigner( key ), claims( change ) );
    }

    private static void assertRefused( final String token ) {
        assertTrue( tokens.check( token ).isEmpty() );
    }

    @Test
    void aSessionAndAPersonAreBothRead() throws Exception {
        assertEquals( new ProviderSession( REALM, "s1", "alice-sub", NOW ), tokens.check( token( c -> { } ) ).orElseThrow() );
    }

    @Test
    void eitherOfTheTwoIsEnough() throws Exception {
        assertNull( tokens.check( token( c -> c.subject( null ) ) ).orElseThrow().subject() );
        assertNull( tokens.check( token( c -> c.claim( "sid", null ) ) ).orElseThrow().sid() );
        assertRefused( token( c -> c.subject( null ).claim( "sid", null ) ) );
    }

    @Test
    void theTypeMayBeAbsentOrPlainJwt() throws Exception {
        assertTrue( tokens.check( signed( rs256().build(), new RSASSASigner( key ), claims( c -> { } ) ) ).isPresent() );
        assertTrue( tokens.check( signed( rs256().type( JOSEObjectType.JWT ).build(), new RSASSASigner( key ), claims( c -> { } ) ) ).isPresent() );
    }

    @Test
    void anotherKindOfTokenIsRefused() throws Exception {
        assertRefused( signed( rs256().type( new JOSEObjectType( "at+jwt" ) ).build(), new RSASSASigner( key ), claims( c -> { } ) ) );
        assertRefused( token( c -> c.claim( "events", null ) ) );
        assertRefused( token( c -> c.claim( "events", Map.of( "http://example/other", Map.of() ) ) ) );
        assertRefused( token( c -> c.claim( "nonce", "n1" ) ) );
    }

    @Test
    void onlyTheProvidersOwnSignatureCounts() throws Exception {
        assertRefused( signed( rs256().build(), new RSASSASigner( strangersKey ), claims( c -> { } ) ) );
        assertRefused( new PlainJWT( claims( c -> { } ) ).serialize() );
        assertRefused( signed( new JWSHeader.Builder( JWSAlgorithm.HS256 ).keyID( "k1" ).build(),
                new MACSigner( key.toRSAPublicKey().getEncoded() ), claims( c -> { } ) ) );
    }

    @Test
    void itMustBeFromThisProviderForThisWiki() throws Exception {
        assertRefused( token( c -> c.issuer( "https://auth.example/realms/internal" ) ) );
        assertRefused( token( c -> c.audience( "pressroom" ) ) );
    }

    @Test
    void anOldOneIsRefused() throws Exception {
        assertRefused( token( c -> c.expirationTime( Date.from( NOW.minus( Duration.ofMinutes( 3 ) ) ) ) ) );
        assertRefused( token( c -> c.issueTime( Date.from( NOW.minus( Duration.ofMinutes( 6 ) ) ) ) ) );
        assertRefused( token( c -> c.issueTime( Date.from( NOW.plus( Duration.ofMinutes( 6 ) ) ) ) ) );
        assertRefused( token( c -> c.issueTime( null ) ) );
        assertTrue( tokens.check( token( c -> c.issueTime( Date.from( NOW.minus( Duration.ofMinutes( 4 ) ) ) ) ) ).isPresent() );
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource( strings = { "junk", "a.b.c", "..", " " } )
    void junkIsRefusedWithoutAnError( final String junk ) {
        assertRefused( junk );
    }
}
