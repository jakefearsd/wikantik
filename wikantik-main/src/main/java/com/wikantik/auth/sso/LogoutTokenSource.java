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

import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.wikantik.auth.login.LogThrottle;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.pac4j.oidc.config.OidcConfiguration;

import java.net.MalformedURLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** Makes the check of an OIDC provider's logout tokens from its metadata, at the first call rather than at startup. */
final class LogoutTokenSource {

    private static final Logger LOG = LogManager.getLogger( LogoutTokenSource.class );

    private final OidcConfiguration provider;
    private final String clientId;
    private final BooleanSupplier reachable;
    private final LogThrottle warnings = new LogThrottle( Duration.ofMinutes( 1 ), System::nanoTime );
    private volatile LogoutTokens made;

    LogoutTokenSource( final OidcConfiguration provider, final String clientId, final BooleanSupplier reachable ) {
        this.provider = provider;
        this.clientId = clientId;
        this.reachable = reachable;
    }

    /**
     * Empty while the provider's metadata cannot be read. The keys are cached and fetched at a limited rate, so posting
     * junk does not make the wiki call the provider.
     */
    Optional< LogoutTokens > get() {
        if( made != null ) {
            return Optional.of( made );
        }
        if( !reachable.getAsBoolean() ) {
            return unreadable( null );
        }
        try {
            provider.init();
            final var metadata = provider.getOpMetadataResolver().load();
            made = new LogoutTokens( metadata.getIssuer(), new ClientID( clientId ),
                    // No refresh ahead of time: that keeps a thread running which would hold up a shutdown.
                    JWKSourceBuilder.create( metadata.getJWKSetURI().toURL(), provider.findResourceRetriever() )
                            .refreshAheadCache( false ).build(),
                    Clock.systemUTC() );
            return Optional.of( made );
        } catch( final MalformedURLException | RuntimeException e ) {
            LOG.debug( "The identity provider's metadata cannot be read", e );
            return unreadable( e );
        }
    }

    /** Anybody can post to the sign-out address, so the warning comes at most once a minute. */
    private Optional< LogoutTokens > unreadable( final Exception why ) {
        final long held = warnings.permit();
        if( held != LogThrottle.HELD ) {
            LOG.warn( "Cannot check a sign-out call, so a sign-out at the identity provider is not followed: its metadata "
                    + "cannot be read ({} more since the last of these warnings, which come at most once a minute)", held, why );
        }
        return Optional.empty();
    }
}
