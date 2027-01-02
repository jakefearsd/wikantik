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
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.nimbusds.oauth2.sdk.auth.ClientAuthenticationMethod;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.validators.IDTokenClaimsVerifier;
import com.wikantik.util.CredentialAddress;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.net.MalformedURLException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** The OpenID Connect provider as its discovery document describes it, and the wiki as a client registered there. */
final class OidcProvider {

    /** How long the wiki waits for the provider. */
    static final int CONNECT_MILLIS = 500;
    static final int READ_MILLIS = 5_000;

    /** How far the provider's clock may be off, in seconds. */
    private static final int CLOCK_SKEW = 30;

    /** What one version of the discovery document amounts to. */
    record Known( OIDCProviderMetadata metadata, ClientRegistration registration, JwtDecoder idTokens ) { }

    private final String clientId;
    private final String secret;
    private final Set< String > scopes;
    private final String redirectUri;
    private final Predicate< String > issuers;
    private final ProviderDocument< Known > document;

    /**
     * @param scope       the scopes to ask for, separated by spaces or commas
     * @param redirectUri the wiki's callback address, exactly as registered at the provider
     */
    OidcProvider( final String discoveryUri, final String clientId, final String secret, final String scope, final String redirectUri,
                  final Predicate< String > issuers ) {
        this.clientId = clientId;
        this.secret = secret;
        this.scopes = new LinkedHashSet<>( Arrays.asList( scope.trim().split( "[\\s,]+" ) ) );
        this.redirectUri = redirectUri;
        this.issuers = issuers;
        this.document = new ProviderDocument<>( discoveryUri, CONNECT_MILLIS, READ_MILLIS,
                in -> understand( OIDCProviderMetadata.parse( new String( in.readAllBytes(), StandardCharsets.UTF_8 ) ) ) );
    }

    /** @throws IllegalStateException while the discovery document has never been read, or cannot be used */
    Known known() {
        return document.get();
    }

    private Known understand( final OIDCProviderMetadata metadata ) throws MalformedURLException {
        if( !issuers.test( metadata.getIssuer().getValue() ) ) {
            throw new IllegalArgumentException( "the provider calls itself " + metadata.getIssuer() + ", which is not its name here" );
        }
        requireClosed( "token_endpoint", metadata.getTokenEndpointURI() ); // takes the client secret
        requireClosed( "jwks_uri", metadata.getJWKSetURI() );
        if( metadata.getUserInfoEndpointURI() != null ) {
            requireClosed( "userinfo_endpoint", metadata.getUserInfoEndpointURI() ); // takes the access token
        }
        final List< ClientAuthenticationMethod > methods = metadata.getTokenEndpointAuthMethods();
        if( methods != null && !methods.contains( ClientAuthenticationMethod.CLIENT_SECRET_BASIC ) ) {
            throw new IllegalArgumentException( "the provider does not support client_secret_basic but " + methods );
        }
        return new Known( metadata, registration( metadata ), idTokens( metadata ) );
    }

    private static void requireClosed( final String field, final URI address ) {
        if( address == null || !CredentialAddress.isAllowed( address ) ) {
            throw new IllegalArgumentException( CredentialAddress.refusal( field ) );
        }
    }

    private ClientRegistration registration( final OIDCProviderMetadata metadata ) {
        return ClientRegistration.withRegistrationId( "oidc" )
                .clientId( clientId )
                .clientSecret( secret )
                .clientAuthenticationMethod( org.springframework.security.oauth2.core.ClientAuthenticationMethod.CLIENT_SECRET_BASIC )
                .authorizationGrantType( AuthorizationGrantType.AUTHORIZATION_CODE )
                .scope( scopes )
                .redirectUri( redirectUri )
                .issuerUri( metadata.getIssuer().getValue() )
                .authorizationUri( metadata.getAuthorizationEndpointURI().toString() )
                .tokenUri( metadata.getTokenEndpointURI().toString() )
                .jwkSetUri( metadata.getJWKSetURI().toString() )
                .build();
    }

    /**
     * Checks an ID token: signed with an algorithm the provider lists, by its published keys or, for an HMAC, by the
     * client secret; from this issuer, for this client, and in time. Nimbus checks the claims, with the wiki's
     * tolerance for clocks, so Spring's own check, which allows a minute, has nothing left to do.
     */
    private JwtDecoder idTokens( final OIDCProviderMetadata metadata ) throws MalformedURLException {
        final List< JWSAlgorithm > listed = metadata.getIDTokenJWSAlgs();
        if( listed == null || listed.isEmpty() || listed.stream().anyMatch( a -> "none".equals( a.getName() ) ) ) {
            throw new IllegalArgumentException( "the provider must sign its ID tokens, but lists " + listed );
        }
        final Set< JWSAlgorithm > withSecret = new HashSet<>( listed );
        withSecret.retainAll( JWSAlgorithm.Family.HMAC_SHA );
        final Set< JWSAlgorithm > withKeys = new HashSet<>( listed );
        withKeys.removeAll( withSecret );

        // No limit on how often: a token to check came from the provider itself, and the first one after it changed its keys must do.
        final JWKSource< SecurityContext > keys = keys( metadata, false );
        final var bySecret = withSecret.isEmpty() ? null
                : new JWSVerificationKeySelector<>( withSecret, new ImmutableSecret<>( secret.getBytes( StandardCharsets.UTF_8 ) ) );
        final var byKey = withKeys.isEmpty() ? null : new JWSVerificationKeySelector<>( withKeys, keys );

        final DefaultJWTProcessor< SecurityContext > processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector( ( header, context ) -> {
            final var selector = withSecret.contains( header.getAlgorithm() ) ? bySecret : byKey;
            return selector == null ? List.of() : selector.selectJWSKeys( header, context );
        } );
        processor.setJWTClaimsSetVerifier( new IDTokenClaimsVerifier( metadata.getIssuer(), new ClientID( clientId ), null, CLOCK_SKEW ) );
        final NimbusJwtDecoder decoder = new NimbusJwtDecoder( processor );
        decoder.setJwtValidator( token -> OAuth2TokenValidatorResult.success() );
        // Spring refuses a token that says it expired before it was issued, which clocks that differ can produce. The
        // time of issue is checked above; the wiki reads it from the token itself.
        decoder.setClaimSetConverter( MappedJwtClaimSetConverter.withDefaults( Map.of( "iat", issued -> null ) ) );
        return decoder;
    }

    /**
     * The provider's public keys, cached.
     *
     * @param rateLimited true when strangers can make the wiki look for a key
     */
    static JWKSource< SecurityContext > keys( final OIDCProviderMetadata metadata, final boolean rateLimited ) throws MalformedURLException {
        // No refresh ahead of time: that keeps a thread running which would hold up a shutdown.
        return JWKSourceBuilder.create( metadata.getJWKSetURI().toURL(), new DefaultResourceRetriever( CONNECT_MILLIS, READ_MILLIS ) )
                .refreshAheadCache( false ).rateLimited( rateLimited ).build();
    }
}
