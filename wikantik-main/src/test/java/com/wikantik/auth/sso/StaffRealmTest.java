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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two realms at once (SSI-20): readers come through one provider and staff through another, and neither answers for the other. */
class StaffRealmTest {

    private static final String WIKI = "https://wiki.example";
    private static final String STAFF_CALLBACK = WIKI + "/sso/staff/callback";

    private OidcTestProvider accounts;
    private OidcTestProvider internal;
    private SsoTestBrowser browser;

    @BeforeEach
    void setUp() throws Exception {
        accounts = new OidcTestProvider();
        internal = new OidcTestProvider( "internal" );
        internal.idToken.put( "sub", "alice-at-internal" );
        internal.idToken.put( "preferred_username", "alice.staff" );
        internal.userInfo = Map.of( "sub", "alice-at-internal" );
    }

    @AfterEach
    void tearDown() {
        if( browser != null ) {
            browser.close();
        }
        accounts.close();
        internal.close();
    }

    private Properties settings() {
        final Properties settings = new Properties();
        settings.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        settings.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, accounts.discoveryUri() );
        settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, OidcTestProvider.CLIENT );
        settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, OidcTestProvider.SECRET );
        settings.setProperty( SSOConfig.PROP_OIDC_IDP_HINT, "google" );
        settings.setProperty( StaffRealm.PROP_ENABLED, "true" );
        settings.setProperty( StaffRealm.PROP_DISCOVERY_URI, internal.discoveryUri() );
        settings.setProperty( StaffRealm.PROP_CLIENT_ID, OidcTestProvider.CLIENT );
        settings.setProperty( StaffRealm.PROP_CLIENT_SECRET, OidcTestProvider.SECRET );
        return settings;
    }

    private SsoTestBrowser browser( final Properties settings ) {
        browser = new SsoTestBrowser( new SSOConfig( settings, WIKI + SSOConfig.CALLBACK_PATH ), Map.of() );
        return browser;
    }

    @Test
    void staffSignInThroughTheirOwnProviderAndReadersThroughTheirs() {
        browser( settings() );
        final String staff = browser.staffLogin( Map.of( "return", SsoTestBrowser.CONTEXT + "/admin/users" ) ).getRedirectedUrl();
        assertTrue( staff.startsWith( internal.issuer + "/auth?" ), staff );
        assertEquals( STAFF_CALLBACK, SsoTestBrowser.query( staff ).get( "redirect_uri" ) );
        assertFalse( staff.contains( "kc_idp_hint" ), "the readers' hint is not for staff" );

        final MockHttpServletResponse landed = browser.staffCallback( internal.approve( staff ) );
        assertEquals( "alice.staff", browser.signedInAs );
        assertEquals( SsoTestBrowser.CONTEXT + "/admin/users", landed.getRedirectedUrl() );

        final String reader = browser.login( Map.of() ).getRedirectedUrl();
        assertTrue( reader.startsWith( accounts.issuer + "/auth?" ), reader );
        assertEquals( WIKI + "/sso/callback", SsoTestBrowser.query( reader ).get( "redirect_uri" ) );
        browser.callback( "GET", accounts.approve( reader ) );
        assertEquals( "alice", browser.signedInAs );
    }

    @Test
    void anAnswerIsGoodAtItsOwnAddressOnly() {
        browser( settings() );
        final String staff = browser.staffLogin( Map.of() ).getRedirectedUrl();
        assertRefused( browser.callback( "GET", internal.approve( staff ) ), "" );

        final String reader = browser.login( Map.of() ).getRedirectedUrl();
        assertRefused( browser.staffCallback( accounts.approve( reader ) ), "&from=staff" );
    }

    @Test
    void theReadersEntryNeverReachesTheStaffClient() {
        browser( settings() );
        for( final String name : new String[] { "StaffClient", "staffclient", "internal" } ) {
            assertEquals( SsoTestBrowser.CONTEXT + "/login?error=no_sso_client",
                    browser.login( Map.of( "client_name", name ) ).getRedirectedUrl() );
        }
    }

    @Test
    void withoutTheSettingThereIsNoStaffEntry() {
        final Properties settings = settings();
        settings.remove( StaffRealm.PROP_ENABLED );
        browser( settings );
        assertEquals( 404, browser.staffLogin( Map.of() ).getStatus() );
        assertEquals( 404, browser.staffCallback( Map.of( "code", "x", "state", "y" ) ).getStatus() );
        assertTrue( browser.login( Map.of() ).getRedirectedUrl().startsWith( accounts.issuer ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { StaffRealm.PROP_DISCOVERY_URI, StaffRealm.PROP_CLIENT_ID, StaffRealm.PROP_CLIENT_SECRET } )
    void aStaffEntryThatIsNotFullySetUpIsClosedAndReadersGoOn( final String missing ) {
        final Properties settings = settings();
        settings.setProperty( missing, " " );
        browser( settings );
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=no_sso_client&from=staff", browser.staffLogin( Map.of() ).getRedirectedUrl() );
        assertTrue( browser.login( Map.of() ).getRedirectedUrl().startsWith( accounts.issuer ) );
    }

    /** One realm for both would make every reader staff. */
    @Test
    void theReadersProviderCannotBeTheStaffProviderToo() {
        final Properties settings = settings();
        settings.setProperty( StaffRealm.PROP_DISCOVERY_URI, accounts.discoveryUri() );
        browser( settings );
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=no_sso_client&from=staff", browser.staffLogin( Map.of() ).getRedirectedUrl() );
        browser.callback( "GET", accounts.approve( browser.login( Map.of() ).getRedirectedUrl() ) );
        assertEquals( "alice", browser.signedInAs );
    }

    @Test
    void aProviderThatCallsItselfByTheOthersNameIsNotBelieved() {
        internal.metadata.put( "issuer", accounts.issuer );
        browser( settings() );
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=sso_redirect_failed&from=staff", browser.staffLogin( Map.of() ).getRedirectedUrl() );
        browser.close();

        internal.metadata.clear();
        accounts.metadata.put( "issuer", internal.issuer );
        browser( settings() );
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=sso_redirect_failed", browser.login( Map.of() ).getRedirectedUrl() );
    }

    /** The user info answer may say more about a person, but not who vouches for them. */
    @Test
    void theIssuerIsTheOneThatSignedTheIdToken() {
        accounts.userInfo = Map.of( "sub", "alice-sub", "iss", internal.issuer );
        browser( settings() );
        browser.callback( "GET", accounts.approve( browser.login( Map.of() ).getRedirectedUrl() ) );
        assertEquals( accounts.issuer, SsoAssertion.in( browser.session ).orElseThrow().attribute( "iss" ) );
    }

    @Test
    void aStaffProviderThatIsDownLeavesReadersAlone() {
        browser( settings() );
        internal.close();
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=sso_unavailable&from=staff", browser.staffLogin( Map.of() ).getRedirectedUrl() );
        assertTrue( browser.login( Map.of() ).getRedirectedUrl().startsWith( accounts.issuer ) );
    }

    /** The provider may have known the person since this morning; for the administration it asks again after ten hours. */
    @Test
    void onTheWayToTheAdministrationAnOldSignInIsNotEnough() {
        final Properties settings = settings();
        settings.setProperty( StaffRealm.PROP_ADMINISTRATION_HOURS, "3" );
        browser( settings );
        final String admin = SsoTestBrowser.CONTEXT + "/admin";
        for( final String to : new String[] { admin, admin + "/users?q=1", admin + "?x=1" } ) {
            assertEquals( "10800", SsoTestBrowser.query( browser.staffLogin( Map.of( "return", to ) ).getRedirectedUrl() ).get( "max_age" ), to );
        }
        for( final String to : new String[] { SsoTestBrowser.CONTEXT + "/wiki/Main", admin + "istration", "https://evil.example/admin", "" } ) {
            assertNull( SsoTestBrowser.query( browser.staffLogin( Map.of( "return", to ) ).getRedirectedUrl() ).get( "max_age" ), to );
        }
        assertNull( SsoTestBrowser.query( browser.login( Map.of( "return", admin ) ).getRedirectedUrl() ).get( "max_age" ), "readers are not asked" );
    }

    private void assertRefused( final MockHttpServletResponse response, final String from ) {
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=sso_callback_failed" + from, response.getRedirectedUrl() );
        assertNull( browser.signedInAs );
    }
}
