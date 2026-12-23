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

import com.nimbusds.oauth2.sdk.ParseException;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import com.nimbusds.oauth2.sdk.token.BearerAccessToken;
import com.nimbusds.openid.connect.sdk.UserInfoRequest;
import com.nimbusds.openid.connect.sdk.UserInfoResponse;
import com.nimbusds.openid.connect.sdk.UserInfoSuccessResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Asks the provider's user info endpoint about the person in an ID token. Not Spring's own service: that one refuses the
 * sign-in when the endpoint answers with an error, where the wiki goes on with the ID token, and it cannot read an
 * answer in the form of a token.
 */
final class OidcUserInfoService implements OAuth2UserService< OidcUserRequest, OidcUser > {

    private static final Logger LOG = LogManager.getLogger( OidcUserInfoService.class );

    private final Supplier< URI > endpoint;

    /** @param endpoint the endpoint's address; gives null when the provider has none */
    OidcUserInfoService( final Supplier< URI > endpoint ) {
        this.endpoint = endpoint;
    }

    /** @throws OAuth2AuthenticationException when the answer cannot be read, or is not about the person in the ID token */
    @Override
    public OidcUser loadUser( final OidcUserRequest request ) {
        final URI address = endpoint.get();
        final Map< String, Object > claims = address == null ? null : claims( address, request.getAccessToken().getTokenValue() );
        if( claims == null ) {
            return new DefaultOidcUser( List.of(), request.getIdToken() );
        }
        if( !request.getIdToken().getSubject().equals( claims.get( "sub" ) ) ) {
            throw refused( "the user info is about somebody else", null );
        }
        return new DefaultOidcUser( List.of(), request.getIdToken(), new OidcUserInfo( claims ) );
    }

    /** Null when the provider refuses to tell. */
    private static Map< String, Object > claims( final URI address, final String accessToken ) {
        try {
            final HTTPRequest http = new UserInfoRequest( address, new BearerAccessToken( accessToken ) ).toHTTPRequest();
            http.setConnectTimeout( OidcProvider.CONNECT_MILLIS );
            http.setReadTimeout( OidcProvider.READ_MILLIS );
            final UserInfoResponse answer = UserInfoResponse.parse( http.send() );
            if( !answer.indicatesSuccess() ) {
                LOG.warn( "The identity provider's user info endpoint answered HTTP {}; going on with the ID token alone",
                        answer.toErrorResponse().getErrorObject() == null ? "error" : answer.toErrorResponse().getErrorObject().getHTTPStatusCode() );
                return null;
            }
            final UserInfoSuccessResponse told = answer.toSuccessResponse();
            // An answer in the form of a token came over the same connection as a plain one, so it is believed for the same reason.
            return told.getUserInfo() != null ? told.getUserInfo().toJWTClaimsSet().getClaims()
                    : told.getUserInfoJWT().getJWTClaimsSet().getClaims();
        } catch( final IOException | ParseException | java.text.ParseException e ) {
            throw refused( "the user info cannot be read", e );
        }
    }

    private static OAuth2AuthenticationException refused( final String why, final Exception cause ) {
        return new OAuth2AuthenticationException( new OAuth2Error( "invalid_user_info_response", why, null ), why, cause );
    }
}
