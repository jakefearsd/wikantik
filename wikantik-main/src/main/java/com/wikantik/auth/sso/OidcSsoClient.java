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

import com.nimbusds.jwt.JWTParser;
import com.wikantik.auth.login.ProviderSession;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.crypto.keygen.StringKeyGenerator;
import org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationToken;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.authentication.OidcAuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.client.RestClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Signs in through an OpenID Connect provider with the authorization code flow, S256 proof and state. Spring Security
 * exchanges the code and checks the ID token; this class decides what is sent, because the provider's side is
 * registered and must see the same as ever.
 */
final class OidcSsoClient implements SsoClient {

    private static final Logger LOG = LogManager.getLogger( OidcSsoClient.class );

    static final String NAME = "OidcClient";

    /** The session attribute with the request the provider's answer must fit. A new sign-in replaces it. Each client has its own. */
    private final String requestAttribute;
    /** The session attribute that says the last sign-in ended at the provider without a person. */
    private final String cancelledAttribute;

    private final String name;
    private final OidcProvider provider;
    private final String idpHint;
    private final LogoutTokenSource signOutTokens;
    private final StringKeyGenerator states = new Base64StringKeyGenerator( Base64.getUrlEncoder().withoutPadding() );
    private final AuthenticationProvider checks;

    /**
     * @param name          names it among the clients of the wiki, and keeps its sign-ins apart from another's
     * @param idpHint       sent as {@code kc_idp_hint}; empty for none
     * @param signOutTokens checks a logout token that is sent to the callback address
     */
    OidcSsoClient( final String name, final OidcProvider provider, final String idpHint, final LogoutTokenSource signOutTokens ) {
        this.name = name;
        final String suffix = NAME.equals( name ) ? "" : "." + name;
        this.requestAttribute = "sso.oidc.request" + suffix;
        this.cancelledAttribute = "sso.oidc.cancelled" + suffix;
        this.provider = provider;
        this.idpHint = idpHint;
        this.signOutTokens = signOutTokens;
        final var made = new OidcAuthorizationCodeAuthenticationProvider( tokenEndpoint(),
                new OidcUserInfoService( () -> provider.known().metadata().getUserInfoEndpointURI() ) );
        made.setJwtDecoderFactory( registration -> provider.known().idTokens() );
        this.checks = made;
    }

    /** Spring's client with Spring's converters and error handling, but it does not wait for ever. */
    private static RestClientAuthorizationCodeTokenResponseClient tokenEndpoint() {
        final SimpleClientHttpRequestFactory impatient = new SimpleClientHttpRequestFactory();
        impatient.setConnectTimeout( OidcProvider.CONNECT_MILLIS );
        impatient.setReadTimeout( OidcProvider.READ_MILLIS );
        final OAuth2ErrorResponseErrorHandler errors = new OAuth2ErrorResponseErrorHandler();
        final RestClientAuthorizationCodeTokenResponseClient client = new RestClientAuthorizationCodeTokenResponseClient();
        client.setRestClient( RestClient.builder().requestFactory( impatient )
                .configureMessageConverters( converters -> {
                    converters.addCustomConverter( new FormHttpMessageConverter() );
                    converters.addCustomConverter( new OAuth2AccessTokenResponseHttpMessageConverter() );
                } )
                .defaultStatusHandler( HttpStatusCode::isError,
                        ( request, response ) -> errors.handleError( request.getURI(), request.getMethod(), response ) )
                .build() );
        return client;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Optional< String > start( final HttpServletRequest request, final HttpServletResponse response ) {
        SsoClient.requireBrowser( request );
        final HttpSession before = request.getSession( false );
        if( before != null && before.getAttribute( cancelledAttribute ) != null ) {
            // Said once, so that a page which starts a sign-in by itself does not send the person round in circles.
            before.removeAttribute( cancelledAttribute );
            throw new IllegalStateException( "The last sign-in was cancelled at the identity provider" );
        }
        final var registration = provider.known().registration();
        if( !registration.getScopes().contains( OidcScopes.OPENID ) ) {
            throw new IllegalStateException( SSOConfig.PROP_OIDC_SCOPE + " lacks the scope 'openid'" );
        }
        final OAuth2AuthorizationRequest.Builder made = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri( registration.getProviderDetails().getAuthorizationUri() )
                .clientId( registration.getClientId() )
                .redirectUri( registration.getRedirectUri() )
                .scopes( registration.getScopes() )
                .state( states.generateKey() );
        OAuth2AuthorizationRequestCustomizers.withPkce().accept( made );
        final OAuth2AuthorizationRequest sent = made.build();
        request.getSession().setAttribute( requestAttribute, sent );
        return Optional.of( address( sent ) );
    }

    /**
     * The address in the order it has always had. Spring's own has another one, and leaves colons and slashes of the
     * redirect address as they are.
     */
    private String address( final OAuth2AuthorizationRequest sent ) {
        final Map< String, Object > parameters = new LinkedHashMap<>();
        parameters.put( "scope", String.join( " ", sent.getScopes() ) );
        parameters.put( "response_type", "code" );
        parameters.put( "redirect_uri", sent.getRedirectUri() );
        parameters.put( "state", sent.getState() );
        parameters.put( PkceParameterNames.CODE_CHALLENGE_METHOD, sent.getAdditionalParameters().get( PkceParameterNames.CODE_CHALLENGE_METHOD ) );
        parameters.put( "client_id", sent.getClientId() );
        parameters.put( PkceParameterNames.CODE_CHALLENGE, sent.getAdditionalParameters().get( PkceParameterNames.CODE_CHALLENGE ) );
        if( !idpHint.isEmpty() ) {
            parameters.put( "kc_idp_hint", idpHint );
        }
        final String endpoint = sent.getAuthorizationUri();
        return endpoint + ( endpoint.indexOf( '?' ) < 0 ? "?" : "&" ) + parameters.entrySet().stream()
                .map( p -> p.getKey() + "=" + URLEncoder.encode( p.getValue().toString(), StandardCharsets.UTF_8 ).replace( "+", "%20" ) )
                .collect( Collectors.joining( "&" ) );
    }

    @Override
    public SsoAnswer finish( final HttpServletRequest request ) {
        final String logoutToken = request.getParameter( "logout_token" );
        if( logoutToken != null ) {
            final String over = endedSession( logoutToken );
            return new SsoAnswer.SignOut( over != null, over, "" );
        }
        if( request.getParameter( "sid" ) != null ) {
            return new SsoAnswer.SignOut( true, request.getParameter( "sid" ), "" );
        }
        if( request.getParameter( "error" ) != null ) {
            LOG.warn( "The identity provider reports that the sign-in did not take place: {}", oneLine( request.getParameter( "error" ) ) );
            if( answersTheSignInUnderWay( request ) ) {
                request.getSession().setAttribute( cancelledAttribute, Boolean.TRUE );
            }
            return new SsoAnswer.Cancelled();
        }
        final SsoAssertion assertion = signIn( request );
        request.getSession().removeAttribute( cancelledAttribute );
        return new SsoAnswer.SignedIn( assertion );
    }

    /** False for an error that any site can put in a link to the callback address: it must not spoil the next sign-in. */
    private boolean answersTheSignInUnderWay( final HttpServletRequest request ) {
        final HttpSession session = request.getSession( false );
        return session != null && session.getAttribute( requestAttribute ) instanceof OAuth2AuthorizationRequest sent
                && sent.getState().equals( request.getParameter( "state" ) );
    }

    /** The provider's session that a logout token names; null when the token cannot be believed or names none. */
    private String endedSession( final String logoutToken ) {
        return provider.known().metadata().supportsBackChannelLogout()
                ? signOutTokens.get().flatMap( tokens -> tokens.check( logoutToken ) ).map( ProviderSession::sid ).orElse( null ) : null;
    }

    /** Anybody can send an error to the callback address, so it must not write lines of its own into the log. */
    private static String oneLine( final String value ) {
        final String clean = value.replaceAll( "[^\\x20-\\x7e]", "?" );
        return clean.length() > 100 ? clean.substring( 0, 100 ) : clean;
    }

    private SsoAssertion signIn( final HttpServletRequest request ) {
        final OidcProvider.Known known = provider.known();
        final String issuer = known.metadata().getIssuer().getValue();
        if( known.metadata().supportsAuthorizationResponseIssuerParam() && !issuer.equals( request.getParameter( "iss" ) ) ) {
            throw new IllegalArgumentException( "The answer does not come from the identity provider that was asked" );
        }
        final HttpSession session = request.getSession( false );
        if( session == null || !( session.getAttribute( requestAttribute ) instanceof OAuth2AuthorizationRequest sent ) ) {
            throw new IllegalArgumentException( "No sign-in was started in this browser session" );
        }
        final String code = request.getParameter( "code" );
        final String state = request.getParameter( "state" );
        if( code == null || code.isBlank() || state == null ) {
            throw new IllegalArgumentException( "The answer has no code or no state" );
        }
        final var answer = OAuth2AuthorizationResponse.success( code ).state( state ).redirectUri( sent.getRedirectUri() ).build();
        final var checked = checks.authenticate( new OAuth2LoginAuthenticationToken( known.registration(),
                new OAuth2AuthorizationExchange( sent, answer ) ) );
        return assertion( ( OidcUser ) checked.getPrincipal() );
    }

    /**
     * What the user info endpoint says goes before the ID token, which fills the gaps. Only the subject is not filled
     * in: without a user info answer the sign-in goes by the login name, as {@code SSOLoginModule.readClaims} documents.
     */
    private static SsoAssertion assertion( final OidcUser user ) {
        final String token = user.getIdToken().getTokenValue();
        final Map< String, Object > claims = new HashMap<>();
        if( user.getUserInfo() != null ) {
            claims.putAll( user.getUserInfo().getClaims() );
        }
        try {
            // As they came: the claims Spring keeps are converted, and some are of types a session cannot store.
            JWTParser.parse( token ).getJWTClaimsSet().getClaims().forEach( ( name, value ) -> {
                if( "iss".equals( name ) ) {
                    claims.put( name, value ); // who vouches is not for the user info answer to say
                } else if( !"sub".equals( name ) ) {
                    claims.putIfAbsent( name, value );
                }
            } );
        } catch( final ParseException e ) {
            throw new IllegalArgumentException( "The ID token cannot be read", e );
        }
        claims.values().removeIf( Objects::isNull );
        final String username = SSOLoginModule.firstScalar( claims.get( "preferred_username" ) );
        return new SsoAssertion( user.getSubject(), username, true, token, SSOLoginModule.firstScalar( claims.get( "sid" ) ), claims );
    }
}
