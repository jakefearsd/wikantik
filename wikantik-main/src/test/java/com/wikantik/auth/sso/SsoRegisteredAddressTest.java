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

import com.wikantik.MockEngineBuilder;
import com.wikantik.WikiEngine;
import com.wikantik.auth.DefaultAuthenticationManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * The addresses of the wiki that its identity providers have on file. Google and Keycloak compare the redirect address
 * and the assertion consumer address character for character, so these may never change: not by a library, and not by a
 * tidier way to write the same address. Written against pac4j before it was replaced.
 */
class SsoRegisteredAddressTest {

    private OidcTestProvider provider;
    private WikiEngine engine;
    private SsoTestBrowser browser;

    @TempDir
    private Path files;

    @BeforeEach
    void setUp() throws Exception {
        provider = new OidcTestProvider();
    }

    @AfterEach
    void tearDown() {
        if( browser != null ) {
            browser.close();
        }
        SSOConfigHolder.removeConfig( engine );
        provider.close();
    }

    /** The configuration as the running wiki makes it from its settings. */
    private SSOConfig configuration( final String type, final String baseUrl ) throws Exception {
        final Properties settings = new Properties();
        settings.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        settings.setProperty( SSOConfig.PROP_SSO_TYPE, type );
        settings.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, provider.discoveryUri() );
        settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, OidcTestProvider.CLIENT );
        settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, OidcTestProvider.SECRET );
        settings.setProperty( SSOConfig.PROP_SAML_IDP_METADATA, SamlTestIdp.writeMetadata( files ).toString() );
        settings.setProperty( SSOConfig.PROP_SAML_SP_ENTITY_ID, "wikantik-sp" );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, SamlTestIdp.writeKeystore( files, "JKS" ).toString() );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PASSWORD, SamlTestIdp.PASSWORD );
        settings.setProperty( SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD, SamlTestIdp.PASSWORD );
        settings.setProperty( SSOConfig.PROP_SAML_AUTHN_REQUEST_BINDING, "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" );
        settings.setProperty( SSOConfig.PROP_SAML_SP_METADATA_PATH, files.resolve( "sp-metadata.xml" ).toString() );
        if( baseUrl != null ) {
            settings.setProperty( "wikantik.baseURL", baseUrl );
        }
        engine = MockEngineBuilder.engine().properties( settings ).build();
        when( engine.getBaseURL() ).thenReturn( SsoTestBrowser.CONTEXT );
        SSOConfigHolder.removeConfig( engine );
        new DefaultAuthenticationManager().initialize( engine, settings );
        return SSOConfigHolder.getConfig( engine );
    }

    @ParameterizedTest( name = "{0} at {1}" )
    @CsvSource( textBlock = """
            oidc, https://wiki.example,             https://wiki.example/sso/callback
            oidc, https://wiki.example/,            https://wiki.example/sso/callback
            oidc, https://wiki.example/some/path,   https://wiki.example/some/path/sso/callback
            oidc, https://wiki.example/some/path/,  https://wiki.example/some/path/sso/callback
            oidc, https://Wiki.Example:443/a%20b,   https://Wiki.Example:443/a%20b/sso/callback
            oidc, http://localhost:8080,            http://localhost:8080/sso/callback
            oidc, ,                                 /wiki-app/sso/callback
            both, https://wiki.example,             https://wiki.example/sso/callback?client_name=OidcClient
            both, https://wiki.example/,            https://wiki.example/sso/callback?client_name=OidcClient
            both, https://wiki.example/some/path,   https://wiki.example/some/path/sso/callback?client_name=OidcClient
            both, ,                                 /wiki-app/sso/callback?client_name=OidcClient
            """ )
    void theRedirectAddress( final String type, final String baseUrl, final String registered ) throws Exception {
        browser = new SsoTestBrowser( configuration( type, baseUrl ), Map.of() );
        final String address = browser.login( Map.of() ).getRedirectedUrl();
        assertEquals( registered, SsoTestBrowser.query( address ).get( "redirect_uri" ) );

        browser.callback( "GET", withClient( type, "OidcClient", provider.approve( address ) ) );
        assertEquals( registered, provider.askedAt( "token" ).getFirst().parameters().get( "redirect_uri" ), "and again with the code" );
        assertEquals( "alice", browser.signedInAs );
    }

    @ParameterizedTest( name = "{0} at {1}" )
    @CsvSource( textBlock = """
            saml, https://wiki.example,             https://wiki.example/sso/callback
            saml, https://wiki.example/,            https://wiki.example/sso/callback
            saml, https://wiki.example/some/path,   https://wiki.example/some/path/sso/callback
            saml, https://Wiki.Example:443/a%20b,   https://Wiki.Example:443/a%20b/sso/callback
            saml, ,                                 /wiki-app/sso/callback
            both, https://wiki.example,             https://wiki.example/sso/callback?client_name=SAML2Client
            both, https://wiki.example/some/path/,  https://wiki.example/some/path/sso/callback?client_name=SAML2Client
            both, ,                                 /wiki-app/sso/callback?client_name=SAML2Client
            """ )
    void theAssertionConsumerAddress( final String type, final String baseUrl, final String registered ) throws Exception {
        browser = new SsoTestBrowser( configuration( type, baseUrl ), Map.of() );
        final Map< String, String > sent = SsoTestBrowser.query(
                browser.login( Map.of( "client_name", "SAML2Client" ) ).getRedirectedUrl() );
        assertTrue( request( sent ).contains( "AssertionConsumerServiceURL=\"" + registered + "\"" ), request( sent ) );
        assertEquals( registered, sent.get( "RelayState" ) );
        assertTrue( Files.readString( files.resolve( "sp-metadata.xml" ) ).contains(
                "Binding=\"urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST\" Location=\"" + registered + "\" index=\"0\"" ),
                Files.readString( files.resolve( "sp-metadata.xml" ) ) );

        if( baseUrl != null ) { // a response is only ever addressed to an absolute address
            browser.callback( "POST", withClient( type, "SAML2Client", Map.of( "SAMLResponse", new SamlTestIdp( registered ).post() ) ) );
            assertEquals( "alice", browser.signedInAs );
        }
    }

    @Test
    void withBothKindsTheFirstIsOpenIdConnectAndAnAnswerMustNameItsClient() throws Exception {
        browser = new SsoTestBrowser( configuration( "both", "https://wiki.example" ), Map.of() );
        final String address = browser.login( Map.of() ).getRedirectedUrl();
        assertTrue( address.startsWith( provider.issuer ), address );
        final Map< String, String > back = provider.approve( address );
        for( final Map< String, String > unnamed : List.of( back, withClient( "both", "Nobody", back ) ) ) {
            assertEquals( SsoTestBrowser.CONTEXT + "/login?error=sso_callback_failed", browser.callback( "GET", unnamed ).getRedirectedUrl() );
        }
        browser.callback( "GET", withClient( "both", "oidcclient", back ) );
        assertEquals( "alice", browser.signedInAs );
    }

    /** With both kinds configured the browser comes back to the address that names the client. */
    private static Map< String, String > withClient( final String type, final String client, final Map< String, String > back ) {
        final Map< String, String > all = new java.util.LinkedHashMap<>( back );
        if( "both".equals( type ) ) {
            all.put( "client_name", client );
        }
        return all;
    }

    static String request( final Map< String, String > sent ) throws Exception {
        return new String( new InflaterInputStream( new ByteArrayInputStream( Base64.getDecoder().decode( sent.get( "SAMLRequest" ) ) ),
                new Inflater( true ) ).readAllBytes(), StandardCharsets.UTF_8 );
    }
}
