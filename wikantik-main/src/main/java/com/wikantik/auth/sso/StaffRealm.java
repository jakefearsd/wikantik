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

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.wikantik.auth.AdministrationLimit;
import com.wikantik.util.CredentialAddress;
import com.wikantik.util.TextUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

/**
 * The second OpenID Connect provider, for staff (SA-119): readers go on signing in through the one of
 * {@code wikantik.sso.oidc.*}. It has addresses of its own, so an answer of one provider can never be taken for the
 * other's.
 */
final class StaffRealm {

    private static final Logger LOG = LogManager.getLogger( StaffRealm.class );

    static final String PROP_ENABLED = "wikantik.sso.staff.enabled";
    static final String PROP_DISCOVERY_URI = "wikantik.sso.staff.discoveryUri";
    static final String PROP_CLIENT_ID = "wikantik.sso.staff.clientId";
    static final String PROP_CLIENT_SECRET = "wikantik.sso.staff.clientSecret";
    static final String PROP_SCOPE = "wikantik.sso.staff.scope";
    static final String PROP_ADMINISTRATION_HOURS = "wikantik.sso.staff.administrationHours";
    static final int DEFAULT_ADMINISTRATION_HOURS = 10;
    static final String PROP_LINK_CLAIM = "wikantik.sso.staff.accountLinkClaim";

    private static final String PATH = "/sso/staff/";
    static final String CALLBACK_PATH = PATH + "callback";
    static final String SIGNED_OUT_PATH = PATH + "signed-out";

    private static final String CLIENT_NAME = "StaffClient";
    private static final String DISCOVERY_SUFFIX = "/.well-known/openid-configuration";

    /** What the settings made; null when they do not make a client. */
    private record Parts( String issuer, String clientId, String signedOutUrl, OidcProvider provider, SsoClient client, SsoProviderCheck check,
                          LogoutTokenSource logoutTokens ) { }

    private static final Clock CLOCK = Clock.systemUTC();

    /** Where sign-outs under way go on to from the staff provider, by the word it sends back. Lost with a restart: then it is the front page. */
    private final Cache< String, String > goingOnTo = Caffeine.newBuilder().maximumSize( 1000 ).expireAfterWrite( Duration.ofMinutes( 10 ) ).build();

    private final Parts parts;
    private final Duration administration;
    private final String linkClaim;

    private StaffRealm( final Parts parts, final Duration administration, final String linkClaim ) {
        this.parts = parts;
        this.linkClaim = linkClaim;
        this.administration = administration;
    }

    /**
     * Empty when the setting is off. When it is on but the rest does not make a client, the realm is there without one:
     * the reason is logged, nobody can come through it, and what is kept from readers stays kept from them.
     *
     * @param readersDiscoveryUri the other provider's, which must be another one
     */
    static Optional< StaffRealm > from( final Properties props, final String baseUrl, final String readersDiscoveryUri ) {
        return TextUtil.getBooleanProperty( props, PROP_ENABLED, false )
                ? Optional.of( new StaffRealm( parts( props, baseUrl, readersDiscoveryUri ),
                    Duration.ofHours( TextUtil.getIntegerProperty( props, PROP_ADMINISTRATION_HOURS, DEFAULT_ADMINISTRATION_HOURS ) ),
                    props.getProperty( PROP_LINK_CLAIM, "google_sub" ) ) )
                : Optional.empty();
    }

    private static Parts parts( final Properties props, final String baseUrl, final String readersDiscoveryUri ) {
        final String discoveryUri = props.getProperty( PROP_DISCOVERY_URI, "" ).trim();
        final String clientId = props.getProperty( PROP_CLIENT_ID, "wikantik" ).trim();
        final String secret = props.getProperty( PROP_CLIENT_SECRET );
        if( StringUtils.isAnyBlank( discoveryUri, clientId, secret ) ) {
            LOG.error( "Staff cannot sign in through their provider: {}, {} and {} must all be set",
                    PROP_DISCOVERY_URI, PROP_CLIENT_ID, PROP_CLIENT_SECRET );
            return null;
        }
        if( !discoveryUri.endsWith( DISCOVERY_SUFFIX ) ) {
            LOG.error( "Staff cannot sign in through their provider: {} must end with {}", PROP_DISCOVERY_URI, DISCOVERY_SUFFIX );
            return null;
        }
        if( ProviderDocument.isInTheOpen( discoveryUri ) ) {
            // LOG.error justified: staff cannot sign in through this provider until an administrator corrects the setting.
            LOG.error( "Staff cannot sign in through their provider: {}", CredentialAddress.refusal( PROP_DISCOVERY_URI ) );
            return null;
        }
        if( readersDiscoveryUri != null && discoveryUri.equals( readersDiscoveryUri.trim() ) ) {
            LOG.error( "Staff cannot sign in through their provider: {} names the readers' one ({})", PROP_DISCOVERY_URI,
                    SSOConfig.PROP_OIDC_DISCOVERY_URI );
            return null;
        }
        // The address of the document tells the issuer (OpenID Connect Discovery 4.3), so it is known while the provider is down.
        final String issuer = discoveryUri.substring( 0, discoveryUri.length() - DISCOVERY_SUFFIX.length() );
        final SsoProviderCheck check = new SsoProviderCheck( discoveryUri );
        try {
            final OidcProvider provider = new OidcProvider( discoveryUri, clientId, secret,
                    StringUtils.defaultIfBlank( props.getProperty( PROP_SCOPE ), SSOConfig.DEFAULT_SCOPE ),
                    baseUrl + CALLBACK_PATH, issuer::equals );
            final LogoutTokenSource tokens = new LogoutTokenSource( provider, clientId, check::isReachable );
            LOG.info( "Staff sign in through {}", issuer );
            return new Parts( issuer, clientId, baseUrl + SIGNED_OUT_PATH, provider, new OidcSsoClient( CLIENT_NAME, provider, "", tokens ),
                    check, tokens );
        } catch( final RuntimeException e ) {
            LOG.error( "Staff cannot sign in through their provider: {}", e.getMessage(), e );
            return null;
        }
    }

    /** True for the addresses of the staff entry. */
    static boolean isAsked( final HttpServletRequest request ) {
        final String path = request.getServletPath();
        return path != null && path.startsWith( PATH );
    }

    /** What the login page needs to know besides the error: which provider "another account" is chosen at. */
    static String errorSuffix( final HttpServletRequest request ) {
        return isAsked( request ) ? "&from=staff" : "";
    }

    /**
     * The parameter for a sign-in on the way to the administration: the provider asks again when it last did longer ago than
     * the administration lasts. Otherwise an older sign-in would come back without the rights it was for. Empty for
     * any other page, for which the provider's own rule is enough.
     */
    String maxAge( final HttpServletRequest request ) {
        final String administrationPath = request.getContextPath() + "/admin";
        return administration.isPositive() && SsoReturnPath.sanitize( request.getParameter( "return" ), request.getContextPath() )
                .filter( path -> path.equals( administrationPath ) || path.startsWith( administrationPath + "/" )
                        || path.startsWith( administrationPath + "?" ) ).isPresent()
                ? "&max_age=" + administration.toSeconds() : "";
    }

    Optional< SsoClient > client() {
        return Optional.ofNullable( parts ).map( Parts::client );
    }

    Optional< LogoutTokenSource > logoutTokens() {
        return Optional.ofNullable( parts ).map( Parts::logoutTokens );
    }

    /**
     * Where the browser goes to end the session at the staff provider, which sends it back to {@link #SIGNED_OUT_PATH}; empty
     * when that one is down or has no such address. May fail as {@link OidcProvider#known()} does.
     *
     * @param next where to go on to from there; null: the front page
     */
    Optional< String > signOutUrl( final String idToken, final String next ) {
        if( parts == null || !parts.signedOutUrl().startsWith( "http" ) || !parts.check().isReachable() ) {
            return Optional.empty();
        }
        return Optional.ofNullable( parts.provider().known().metadata().getEndSessionEndpointURI() ).map( endpoint -> {
            final String url = SsoSignOut.address( endpoint.toString(), parts.clientId(), parts.signedOutUrl(), idToken );
            if( next == null ) {
                return url;
            }
            final String state = UUID.randomUUID().toString();
            goingOnTo.put( state, next );
            return url + "&state=" + state;
        } );
    }

    /** Where a sign-out that comes back with {@code state} goes on to; once, and only to an address put there by this wiki. */
    Optional< String > goOnFrom( final String state ) {
        return state == null ? Optional.empty() : Optional.ofNullable( goingOnTo.asMap().remove( state ) );
    }

    Optional< String > discoveryUri() {
        return Optional.ofNullable( parts ).map( p -> p.issuer() + DISCOVERY_SUFFIX );
    }

    boolean isReachable() {
        return parts != null && parts.check().isReachable();
    }

    /**
     * Until when a sign-in through a provider may administer: for some hours from the moment the staff provider asked who
     * the person is, and not at all through any other.
     *
     * @param idToken the ID token of the sign-in, already checked; null for one without
     */
    AdministrationLimit administrationLimit( final String idToken ) {
        if( idToken == null ) {
            return AdministrationLimit.withheld();
        }
        try {
            final JWTClaimsSet claims = JWTParser.parse( idToken ).getJWTClaimsSet();
            if( !isIssuer( claims.getIssuer() ) ) {
                return AdministrationLimit.withheld();
            }
            final Long asked = claims.getLongClaim( "auth_time" );
            if( asked == null ) {
                LOG.warn( "A staff sign-in without administration: the ID token has no auth_time, so its age is unknown" );
                return AdministrationLimit.withheld();
            }
            final Instant now = CLOCK.instant();
            final Instant from = Instant.ofEpochSecond( asked );
            return AdministrationLimit.until( ( from.isAfter( now ) ? now : from ).plus( administration ), CLOCK );
        } catch( final ParseException e ) {
            LOG.warn( "A staff sign-in without administration: its ID token cannot be read: {}", e.getMessage() );
            return AdministrationLimit.withheld();
        }
    }

    /** The claim with the id a person's account is joined by, as the readers' provider has it; blank: the subject itself. */
    String linkClaim() {
        return linkClaim;
    }

    /** True when this provider, and no other, vouches under that name. */
    boolean isIssuer( final String issuer ) {
        return parts != null && parts.issuer().equals( issuer );
    }
}
