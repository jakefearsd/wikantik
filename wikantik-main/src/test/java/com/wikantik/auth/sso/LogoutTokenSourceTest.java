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

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Logout tokens against a provider that is asked over HTTP, and what an operator gets to read about them. */
class LogoutTokenSourceTest {

    private HttpServer provider;
    private String issuer;
    private RSAKey key;
    private volatile int keysStatus = 200;
    private final AtomicInteger keyReads = new AtomicInteger();
    private final List< String > warnings = new CopyOnWriteArrayList<>();
    private static final String LOGGER = LogoutTokens.class.getPackageName();
    private AbstractAppender appender;
    private LoggerConfig logger;

    @BeforeEach
    void setUp() throws Exception {
        key = new RSAKeyGenerator( 2048 ).keyID( "k1" ).generate();
        provider = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        issuer = "http://localhost:" + provider.getAddress().getPort();
        answer( "/.well-known/openid-configuration", "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/keys\","
                + "\"authorization_endpoint\":\"" + issuer + "/a\",\"token_endpoint\":\"" + issuer + "/t\","
                + "\"response_types_supported\":[\"code\"],\"subject_types_supported\":[\"public\"],"
                + "\"id_token_signing_alg_values_supported\":[\"RS256\"]}" );
        answer( "/keys", new JWKSet( key.toPublicJWK() ).toString() );
        provider.start();
        appender = new AbstractAppender( "logout-tokens", null, null, true, Property.EMPTY_ARRAY ) {
            @Override
            public void append( final LogEvent event ) {
                if( event.getLevel().isMoreSpecificThan( Level.WARN ) ) {
                    warnings.add( event.getMessage().getFormattedMessage() + ( event.getThrown() == null ? "" : " " + event.getThrown() ) );
                }
            }
        };
        appender.start();
        final LoggerContext context = ( LoggerContext ) LogManager.getContext( false );
        // Above both classes, so one logger configuration serves them.
        logger = LoggerConfig.newBuilder().setAdditivity( false ).setLevel( Level.WARN ).setLoggerName( LOGGER )
                .setIncludeLocation( "false" ).setRefs( new AppenderRef[ 0 ] ).setConfig( context.getConfiguration() ).build();
        assertNotEquals( LOGGER, context.getConfiguration().getLoggerConfig( LOGGER ).getName(), "none to preserve" );
        logger.addAppender( appender, Level.WARN, null );
        context.getConfiguration().addLogger( LOGGER, logger );
        context.updateLoggers();
    }

    @AfterEach
    void tearDown() {
        final LoggerContext context = ( LoggerContext ) LogManager.getContext( false );
        context.getConfiguration().removeLogger( LOGGER );
        context.updateLoggers();
        appender.stop();
        provider.stop( 0 );
    }

    private void answer( final String path, final String json ) {
        provider.createContext( path, exchange -> {
            final boolean keys = "/keys".equals( path );
            if( keys ) {
                keyReads.incrementAndGet();
            }
            final byte[] body = json.getBytes( StandardCharsets.UTF_8 );
            exchange.getResponseHeaders().add( "Content-Type", "application/json" );
            exchange.sendResponseHeaders( keys ? keysStatus : 200, body.length );
            exchange.getResponseBody().write( body );
            exchange.close();
        } );
    }

    private LogoutTokenSource source( final boolean reachable ) {
        final OidcProvider config = new OidcProvider( issuer + "/.well-known/openid-configuration", "wikantik", "secret", "openid",
                "http://localhost/sso/callback", issuer -> true );
        return new LogoutTokenSource( config, "wikantik", () -> reachable );
    }

    private LogoutTokens working() {
        return source( true ).get().orElseThrow( () -> new AssertionError( warnings.toString() ) );
    }

    private String token() throws Exception {
        return token( "k1" );
    }

    private String token( final String keyId ) throws Exception {
        final SignedJWT jwt = new SignedJWT( new JWSHeader.Builder( JWSAlgorithm.RS256 ).keyID( keyId ).build(),
                new JWTClaimsSet.Builder().issuer( issuer ).audience( "wikantik" ).issueTime( Date.from( Instant.now() ) )
                        .expirationTime( Date.from( Instant.now().plusSeconds( 120 ) ) ).jwtID( "j1" ).subject( "alice-sub" )
                        .claim( "sid", "s1" ).claim( "events", Map.of( "http://schemas.openid.net/event/backchannel-logout", Map.of() ) )
                        .build() );
        jwt.sign( new RSASSASigner( key ) );
        return jwt.serialize();
    }

    private static String unsigned( final String payload ) {
        final Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        return base64.encodeToString( "{\"alg\":\"RS256\",\"kid\":\"k1\"}".getBytes( StandardCharsets.UTF_8 ) ) + "."
                + base64.encodeToString( payload.getBytes( StandardCharsets.UTF_8 ) ) + "." + base64.encodeToString( new byte[ 256 ] );
    }

    @Test
    void theProvidersKeysAreReadOnceForManyTokens() throws Exception {
        final LogoutTokenSource source = source( true );
        final LogoutTokens tokens = source.get().orElseThrow( () -> new AssertionError( warnings.toString() ) );
        for( int i = 0; i < 5; i++ ) {
            assertEquals( "s1", tokens.check( token() ).orElseThrow().sid() );
        }
        assertSame( tokens, source.get().orElseThrow() );
        assertEquals( 1, keyReads.get() );
        assertEquals( List.of(), warnings );
    }

    /** A key the wiki does not know may be a new one, so it looks. But anybody can name one, as often as they like. */
    @Test
    void unknownKeysMakeTheWikiAskTheProviderTwiceAtMost() throws Exception {
        final LogoutTokens tokens = working();
        for( int i = 0; i < 20; i++ ) {
            assertTrue( tokens.check( token( "unknown-" + i ) ).isEmpty() );
        }
        assertTrue( keyReads.get() <= 2, keyReads + " times" );
        assertTrue( tokens.check( token() ).isPresent(), "the known key goes on working" );
    }

    /** Anybody can send these. A warning would also be false: it says that the provider signed them. */
    @ParameterizedTest
    @ValueSource( strings = { "junk", "{\"exp\":\"x\"}", "{\"aud\":5}", "{}", "{\"iss\":\"x\"}" } )
    void whatTheProviderDidNotSignCausesNoWarning( final String payload ) {
        assertTrue( working().check( unsigned( payload ) ).isEmpty() );
        assertEquals( List.of(), warnings );
    }

    @Test
    void keysThatCannotBeReadRefuseTheTokenWithAWarning() throws Exception {
        keysStatus = 503;
        assertTrue( working().check( token() ).isEmpty() );
        assertEquals( 1, warnings.size(), warnings.toString() );
        assertTrue( warnings.getFirst().contains( "is not followed" ), warnings.toString() );
    }

    @Test
    void aProviderThatIsDownIsWarnedAboutOnceAMinute() {
        final LogoutTokenSource source = source( false );
        for( int i = 0; i < 20; i++ ) {
            assertTrue( source.get().isEmpty() );
        }
        assertEquals( 1, warnings.size(), warnings.toString() );
    }
}
