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

import java.util.Optional;
import java.util.Properties;

/**
 * Pins the selection contract that {@link SSORedirectServlet} and the callback rely on:
 * a name selects the client of that name, and the first configured client is used when
 * no {@code client_name} param is present; an answer at the callback has to name its client.
 */
class SSORedirectServletClientSelectionTest {

    @Test
    void explicitClientNameSelectsThatClient() {
        final Optional< SsoClient > selected = configWithTwoClients().clientFor( "SAML2Client" );
        Assertions.assertTrue( selected.isPresent() );
        Assertions.assertEquals( "SAML2Client", selected.get().name() );
        Assertions.assertEquals( "SAML2Client", configWithTwoClients().clientFor( " saml2client " ).orElseThrow().name() );
        Assertions.assertTrue( configWithTwoClients().clientFor( "other" ).isEmpty() );
    }

    @Test
    void noClientNameFallsBackToFirst() {
        final Optional< SsoClient > first = configWithTwoClients().clientFor( null );
        Assertions.assertTrue( first.isPresent() );
        Assertions.assertEquals( "OidcClient", first.get().name() );
        Assertions.assertEquals( "OidcClient", configWithTwoClients().clientFor( " " ).orElseThrow().name() );
    }

    @Test
    void anAnswerNamesItsClientUnlessThereIsOnlyOne() {
        Assertions.assertEquals( "SAML2Client", configWithTwoClients().clientAnswered( "SAML2Client" ).orElseThrow().name() );
        Assertions.assertTrue( configWithTwoClients().clientAnswered( null ).isEmpty() );
        Assertions.assertTrue( configWithTwoClients().clientAnswered( "other" ).isEmpty() );
        Assertions.assertEquals( "OidcClient", config( "oidc" ).clientAnswered( "other" ).orElseThrow().name() );
    }

    private static SSOConfig configWithTwoClients() {
        return config( "both" );
    }

    private static SSOConfig config( final String type ) {
        final Properties p = new Properties();
        p.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        p.setProperty( SSOConfig.PROP_SSO_TYPE, type );
        p.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, "https://auth.example/.well-known/openid-configuration" );
        p.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, "wikantik" );
        p.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, "s" );
        p.setProperty( SSOConfig.PROP_SAML_IDP_METADATA, "/nowhere/idp.xml" );
        p.setProperty( SSOConfig.PROP_SAML_SP_ENTITY_ID, "wikantik-sp" );
        p.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, "/nowhere/sp.jks" );
        return new SSOConfig( p, "http://localhost/sso/callback" );
    }
}
