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

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The client secret, the codes and the provider's keys travel over HTTPS, or inside a private network only (SA-131). */
class SsoAddressRuleTest {

    private static final String DISCOVERY = "/realms/r/.well-known/openid-configuration";

    private static Properties settings( final String type ) {
        final Properties p = new Properties();
        p.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        p.setProperty( SSOConfig.PROP_SSO_TYPE, type );
        p.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, "wikantik" );
        p.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, "s" );
        p.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, "https://auth.example.com" + DISCOVERY );
        p.setProperty( SSOConfig.PROP_SAML_SP_ENTITY_ID, "urn:wiki" );
        return p;
    }

    private static SSOConfig config( final Properties p ) {
        return new SSOConfig( p, "https://wiki.example/sso/callback" );
    }

    @ParameterizedTest
    @CsvSource( { "https://auth.example.com, 1", "http://docker2.lan:8089, 1", "http://auth.example.com, 0" } )
    void readersSignIn( final String provider, final int clients ) {
        final Properties p = settings( "oidc" );
        p.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, provider + DISCOVERY );
        assertEquals( clients, config( p ).clients().size() );
    }

    @ParameterizedTest
    @CsvSource( { "https://staff.example.com, true", "http://docker2.lan:8089, true", "http://staff.example.com, false" } )
    void staffSignIn( final String provider, final boolean open ) {
        final Properties p = settings( "oidc" );
        p.setProperty( StaffRealm.PROP_ENABLED, "true" );
        p.setProperty( StaffRealm.PROP_CLIENT_ID, "wikantik" );
        p.setProperty( StaffRealm.PROP_CLIENT_SECRET, "t" );
        p.setProperty( StaffRealm.PROP_DISCOVERY_URI, provider + DISCOVERY );
        assertEquals( open, config( p ).staff().orElseThrow().client().isPresent() );
    }

    @ParameterizedTest
    @CsvSource( { "https://idp.example.com/metadata, 1", "http://idp.lan/metadata, 1", "http://idp.example.com/metadata, 0", "/etc/wiki/idp.xml, 1" } )
    void samlMetadata( final String location, final int clients, @TempDir final Path dir ) {
        final Properties p = settings( "saml" );
        p.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, dir.resolve( "sp-keystore.jks" ).toString() );
        p.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PASSWORD, "secret" );
        p.setProperty( SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD, "secret" );
        p.setProperty( SSOConfig.PROP_SAML_IDP_METADATA, location );
        assertEquals( clients, config( p ).clients().size() );
    }

    /** The document comes over a good way and then sends the secret, the access token or the look for the keys over another. */
    @ParameterizedTest
    @ValueSource( strings = { "token_endpoint", "jwks_uri", "userinfo_endpoint" } )
    void theDocumentCannotNameAnOpenAddress( final String field, @TempDir final Path dir ) throws Exception {
        final String good = document( "nothing" );
        assertDoesNotThrow( provider( Files.writeString( dir.resolve( "good.json" ), good ) )::known );
        final OidcProvider bad = provider( Files.writeString( dir.resolve( "bad.json" ), document( field ) ) );
        final Throwable why = assertThrows( IllegalStateException.class, bad::known ).getCause();
        assertTrue( why.getMessage().startsWith( field + " must be https" ), why.getMessage() );
    }

    private static OidcProvider provider( final Path document ) {
        return new OidcProvider( document.toString(), "wikantik", "s", "openid", "https://wiki.example/sso/callback", issuer -> true );
    }

    private static String document( final String open ) {
        final StringBuilder json = new StringBuilder( "{\"issuer\":\"https://auth.example.com\",\"subject_types_supported\":[\"public\"],"
                + "\"response_types_supported\":[\"code\"],\"id_token_signing_alg_values_supported\":[\"RS256\"]" );
        for( final String field : new String[] { "authorization_endpoint", "token_endpoint", "jwks_uri", "userinfo_endpoint" } ) {
            json.append( ",\"" ).append( field ).append( "\":\"" ).append( field.equals( open ) ? "http" : "https" )
                    .append( "://auth.example.com/" ).append( field ).append( '"' );
        }
        return json.append( '}' ).toString();
    }
}
