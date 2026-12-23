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

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The application as delivered has no SAML library. This module's class path is the application's. */
class SamlIsNotPackagedTest {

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
        return new SSOConfig( p, "https://wiki.example/sso/callback" );
    }

    @Test
    void openIdConnectNeedsNone() {
        assertTrue( config( "oidc" ).hasOidcClient() );
    }

    /** The start of the wiki says so, not the first sign-in. */
    @Test
    void samlFailsAtOnce() {
        assertThrows( NoClassDefFoundError.class, () -> config( "saml" ) );
        assertThrows( NoClassDefFoundError.class, () -> config( "both" ) );
    }
}
