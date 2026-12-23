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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Properties;

/**
 * Guards the OAuth/SAML callback URL shape. With two clients
 * {@code ?client_name=<name>} is appended to the callback URL, which becomes
 * the OAuth {@code redirect_uri}. Strict
 * IdPs such as Google require the {@code redirect_uri} to match a registered
 * value exactly and reject query strings, so a single-client deployment must
 * use a clean, parameter-free callback URL.
 *
 * <p>Without the fix in {@link SSOConfig}, the single-client assertion below
 * fails because the redirect_uri names the client.
 */
class SSOConfigCallbackUrlTest {

    /** A provider's discovery document as a file; a sign-in can start with nothing listening. */
    static String discoveryDocument() throws Exception {
        final java.nio.file.Path file = java.nio.file.Files.createTempFile( "openid", ".json" );
        file.toFile().deleteOnExit();
        java.nio.file.Files.writeString( file, """
                {"issuer":"https://auth.example","authorization_endpoint":"https://auth.example/a","token_endpoint":"https://auth.example/t",
                "jwks_uri":"https://auth.example/k","response_types_supported":["code"],"subject_types_supported":["public"],
                "id_token_signing_alg_values_supported":["RS256"],"code_challenge_methods_supported":["plain","S256"]}""" );
        return file.toString();
    }

    /** The parameters a sign-in with the first client starts with. */
    static java.util.Map< String, String > sent( final SSOConfig config ) {
        return SsoTestBrowser.query( config.clientFor( null ).orElseThrow().start(
                new org.springframework.mock.web.MockHttpServletRequest(), new org.springframework.mock.web.MockHttpServletResponse() ).orElseThrow() );
    }

    private static Properties oidcProps() throws Exception {
        final Properties p = new Properties();
        p.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        p.setProperty( SSOConfig.PROP_SSO_TYPE, "oidc" );
        p.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI,
            discoveryDocument() );
        p.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, "test-client-id" );
        p.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, "test-client-secret" );
        return p;
    }

    @Test
    void singleClientUsesParameterFreeCallbackUrl() throws Exception {
        final SSOConfig cfg = new SSOConfig( oidcProps(), "https://wiki.wikantik.com/sso/callback" );

        Assertions.assertEquals( 1, cfg.clients().size(),
            "Precondition: exactly one client should be configured for oidc-only." );
        Assertions.assertEquals( "https://wiki.wikantik.com/sso/callback", sent( cfg ).get( "redirect_uri" ),
            "A single-client deployment must use a clean callback URL so the OAuth "
            + "redirect_uri has no ?client_name= query string (Google rejects it)." );
    }

    @Test
    void bothModeKeepsTheQueryParameterForDisambiguation() throws Exception {
        final Properties p = oidcProps();
        p.setProperty( SSOConfig.PROP_SSO_TYPE, "both" );
        final java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory( "sso-both" );
        p.setProperty( SSOConfig.PROP_SAML_IDP_METADATA, tmp.resolve( "idp-metadata.xml" ).toString() );
        p.setProperty( SSOConfig.PROP_SAML_SP_ENTITY_ID, "wikantik-sp" );
        p.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, tmp.resolve( "sp-keystore.jks" ).toString() );
        p.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PASSWORD, "changeit" );
        p.setProperty( SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD, "changeit" );

        final SSOConfig cfg = new SSOConfig( p, "https://wiki.wikantik.com/sso/callback" );

        // With two clients sharing one callback endpoint, the parameter is needed to tell them apart.
        Assertions.assertEquals( 2, cfg.clients().size() );
        Assertions.assertEquals( "https://wiki.wikantik.com/sso/callback?client_name=OidcClient", sent( cfg ).get( "redirect_uri" ),
            "Multi-client mode must name the client in the callback URL for client disambiguation." );
    }
}
