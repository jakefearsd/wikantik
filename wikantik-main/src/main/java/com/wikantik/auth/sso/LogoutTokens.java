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
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RateLimitReachedException;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.openid.connect.sdk.claims.LogoutTokenClaimsSet;
import com.nimbusds.openid.connect.sdk.validators.LogoutTokenValidator;
import com.wikantik.auth.login.ProviderSession;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Checks the logout tokens an OpenID Connect provider posts when a session ends there (OpenID Connect Back-Channel
 * Logout 1.0). The signature is the whole credential of that call, so everything about the token is checked. A replayed
 * one can only end the same sessions again, or, when it names no session, those the person has started in the few minutes
 * since; so none is remembered.
 *
 * <p>Anybody can post junk, so a token that the provider did not sign is logged at DEBUG only. A token is never logged.</p>
 */
final class LogoutTokens {

    private static final Logger LOG = LogManager.getLogger( LogoutTokens.class );

    /** The oldest token believed. */
    static final Duration MAX_AGE = Duration.ofMinutes( 5 );
    private static final Duration CLOCK_SKEW = Duration.ofMinutes( 1 );

    private final LogoutTokenValidator validator;
    private final String issuer;
    private final Clock clock;

    /**
     * @param keys the provider's public keys. Only public-key algorithms are accepted: with a symmetric one, a public
     *             key would do as the secret
     */
    LogoutTokens( final Issuer issuer, final ClientID client, final JWKSource< SecurityContext > keys, final Clock clock ) {
        final Set< JWSAlgorithm > algorithms = new HashSet<>( JWSAlgorithm.Family.RSA );
        algorithms.addAll( JWSAlgorithm.Family.EC );
        // false: the type may be absent or plain JWT, as from providers older than the final specification
        this.validator = new LogoutTokenValidator( issuer, client, false,
                new JWSVerificationKeySelector<>( algorithms, keys ), null );
        this.issuer = issuer.getValue();
        this.clock = clock;
    }

    /** The session a valid token ends, or everything of the person when it names no session; empty when it is refused. */
    Optional< ProviderSession > check( final String token ) {
        if( token == null || token.isBlank() ) {
            LOG.debug( "Refused a sign-out call without a logout token" );
            return Optional.empty();
        }
        try {
            if( !( JWTParser.parse( token ) instanceof SignedJWT signed ) ) {
                LOG.debug( "Refused a logout token that is not signed" );
                return Optional.empty();
            }
            signed.getJWTClaimsSet(); // or the validator reports claims that cannot be read as if the signature were right
            return fresh( validator.validate( signed ) );
        } catch( final BadJWTException e ) {
            LOG.warn( "Refused a logout token that the identity provider signed: {}", e.getMessage() );
        } catch( final ParseException | BadJOSEException | RateLimitReachedException e ) {
            LOG.debug( "Refused a logout token that the identity provider did not sign: {}", e.getMessage() );
        } catch( final JOSEException e ) {
            LOG.warn( "Could not check a logout token, so a sign-out at the identity provider is not followed: {}", e.getMessage(), e );
        }
        return Optional.empty();
    }

    private Optional< ProviderSession > fresh( final LogoutTokenClaimsSet claims ) {
        final Instant now = clock.instant();
        final Date issued = claims.getIssueTime();
        final Date expires = claims.getExpirationTime();
        if( issued == null || issued.toInstant().isBefore( now.minus( MAX_AGE ) )
                || issued.toInstant().isAfter( now.plus( CLOCK_SKEW ) )
                || expires != null && expires.toInstant().isBefore( now.minus( CLOCK_SKEW ) ) ) {
            LOG.warn( "Refused a logout token that the identity provider signed: issued {}, expires {}", issued, expires );
            return Optional.empty();
        }
        return Optional.of( new ProviderSession( issuer,
                claims.getSessionID() == null ? null : claims.getSessionID().getValue(),
                claims.getSubject() == null ? null : claims.getSubject().getValue(), issued.toInstant() ) );
    }
}
