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

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.text.ParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * Checks the access token a program of this suite brings from the identity provider in place of a key (SA-125). A good one
 * only says who calls: what the caller may do stands in its record ({@link ApiKeyService#findService}), and nothing in the
 * token grants a right.
 *
 * <p>Believed is a token signed with a public key of the issuer, for this product and no other, in time, that says it is an
 * access token: a person's ID token is signed with the same keys. A token is never logged.</p>
 */
public final class ServiceTokens {

    private static final Logger LOG = LogManager.getLogger( ServiceTokens.class );

    public static final String PROP_ISSUER = "wikantik.serviceTokens.issuer";
    public static final String PROP_KEYS_URI = "wikantik.serviceTokens.keysUri";
    public static final String PROP_AUDIENCE = "wikantik.serviceTokens.audience";
    static final String DEFAULT_AUDIENCE = "api-wikantik";
    private static final List< String > SIGN_IN_CLIENTS = List.of( "wikantik.sso.oidc.clientId", "wikantik.sso.staff.clientId" );

    private static final int CONNECT_MILLIS = 500;
    private static final int READ_MILLIS = 5_000;
    private static final int CLOCK_SKEW_SECONDS = 30;
    private static final JOSEObjectType ACCESS_TOKEN = new JOSEObjectType( "at+jwt" );
    private static final String TYPE = "typ";

    /** The key a token names is not among those read, and the issuer's keys cannot be read now: whether it is good is unknown. */
    public static final class KeysUnavailableException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        KeysUnavailableException( final Throwable cause ) {
            super( "The identity provider's keys cannot be read", cause );
        }
    }

    private final String issuer;
    private final DefaultJWTProcessor< SecurityContext > processor = new DefaultJWTProcessor<>();

    private ServiceTokens( final String issuer, final URL keys, final String audience ) {
        this.issuer = issuer;
        final Set< JWSAlgorithm > algorithms = new HashSet<>( JWSAlgorithm.Family.RSA );
        algorithms.addAll( JWSAlgorithm.Family.EC ); // never a symmetric one: a public key would do as its secret
        // The keys stay in use while the provider is down (ICL-11). Strangers can ask for a key it does not have, so how
        // often that is looked up is limited. No refresh ahead of time: its thread would hold up a shutdown.
        processor.setJWSKeySelector( new JWSVerificationKeySelector<>( algorithms,
                JWKSourceBuilder.create( keys, new DefaultResourceRetriever( CONNECT_MILLIS, READ_MILLIS ) )
                        .refreshAheadCache( false ).rateLimited( true ).outageTolerantForever().build() ) );
        processor.setJWSTypeVerifier( new DefaultJOSEObjectTypeVerifier<>( JOSEObjectType.JWT, ACCESS_TOKEN, null ) );
        final DefaultJWTClaimsVerifier< SecurityContext > claims = new DefaultJWTClaimsVerifier<>( audience,
                new JWTClaimsSet.Builder().issuer( issuer ).audience( audience ).build(), Set.of( "sub", "exp" ) );
        claims.setMaxClockSkew( CLOCK_SKEW_SECONDS );
        processor.setJWTClaimsSetVerifier( claims );
    }

    /** Empty unless the issuer is set and the other settings can be used; what is wrong with those is logged. */
    public static Optional< ServiceTokens > from( final Properties props ) {
        final String issuer = props.getProperty( PROP_ISSUER, "" ).trim();
        if ( issuer.isEmpty() ) {
            return Optional.empty();
        }
        final String audience = StringUtils.defaultIfBlank( props.getProperty( PROP_AUDIENCE ), DEFAULT_AUDIENCE ).trim();
        try {
            final URI keys = new URI( props.getProperty( PROP_KEYS_URI, "" ).trim() );
            if ( !KeysAddress.isAllowed( keys ) ) {
                logUnusable( PROP_KEYS_URI + " must be an https address, or an http one at a private address or a name of a private network" );
                return Optional.empty();
            }
            for ( final String clientId : SIGN_IN_CLIENTS ) {
                if ( audience.equals( props.getProperty( clientId, "" ).trim() ) ) {
                    logUnusable( PROP_AUDIENCE + " is also " + clientId + ", which people's ID tokens name" );
                    return Optional.empty();
                }
            }
            return Optional.of( new ServiceTokens( issuer, keys.toURL(), audience ) );
        } catch ( final URISyntaxException | IllegalArgumentException | MalformedURLException e ) {
            logUnusable( PROP_KEYS_URI + " is not an address: " + e.getMessage() );
            return Optional.empty();
        }
    }

    private static void logUnusable( final String why ) {
        // LOG.error justified: every program is shut out until an administrator corrects the setting.
        LOG.error( "No program can bring an access token, though {} is set: {}", PROP_ISSUER, why );
    }

    /** The issuer whose tokens count. */
    public String issuer() {
        return issuer;
    }

    /** True for a bearer credential that begins as such a token does, good, bad or cut short; false for a key of the wiki's own. */
    public static boolean looksLikeToken( final String bearer ) {
        return bearer.startsWith( "eyJ" );
    }

    /**
     * Who brought the token; empty when it is refused.
     *
     * @throws KeysUnavailableException when that cannot be said now
     */
    public Optional< ApiKeyService.ServiceIdentity > check( final String token ) {
        try {
            if ( StringUtils.isBlank( token ) || !( JWTParser.parse( token ) instanceof SignedJWT signed ) ) {
                LOG.debug( "Refused a program's credential that is not a signed token" );
                return Optional.empty();
            }
            final JWTClaimsSet claims = processor.process( signed, null );
            if ( !isAccessToken( signed, claims ) || claims.getAudience().size() != 1 || StringUtils.isBlank( claims.getSubject() ) ) {
                LOG.warn( "Refused a token the identity provider signed: it is no access token for this product alone (typ {}, audience {})",
                        claims.getClaim( TYPE ), claims.getAudience() );
                return Optional.empty();
            }
            return Optional.of( new ApiKeyService.ServiceIdentity( claims.getIssuer(), claims.getSubject() ) );
        } catch ( final BadJWTException e ) {
            LOG.warn( "Refused a token the identity provider signed: {}", e.getMessage() );
        } catch ( final ParseException | BadJOSEException e ) {
            LOG.debug( "Refused a token the identity provider did not sign: {}", e.getMessage() );
        } catch ( final JOSEException e ) {
            LOG.warn( "Could not check a program's token: {}", e.getMessage(), e );
            throw new KeysUnavailableException( e );
        }
        return Optional.empty();
    }

    /** Keycloak says it in the claim {@code typ}, RFC 9068 in the header; where both speak, both must. */
    private static boolean isAccessToken( final SignedJWT token, final JWTClaimsSet claims ) {
        final Object type = claims.getClaim( TYPE );
        return type == null ? ACCESS_TOKEN.equals( token.getHeader().getType() ) : "Bearer".equals( type );
    }
}
