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

    private void staffSignIn() {
        browser.staffCallback( internal.approve( browser.staffLogin( Map.of() ).getRedirectedUrl() ) );
    }

    private void readerSignIn() {
        browser.callback( "GET", accounts.approve( browser.login( Map.of() ).getRedirectedUrl() ) );
    }

    /** The sign-out at the staff provider, checked; returns the value it has to send back. */
    private String stateOfStaffSignOut( final String address ) {
        assertTrue( address.startsWith( internal.issuer + "/logout?" ), address );
        final Map< String, String > sent = SsoTestBrowser.query( address );
        assertEquals( WIKI + "/sso/staff/signed-out", sent.get( "post_logout_redirect_uri" ) );
        assertEquals( OidcTestProvider.CLIENT, sent.get( "client_id" ) );
        assertEquals( internal.issuer, issuerOf( sent.get( "id_token_hint" ) ) );
        return sent.get( "state" );
    }

    private static String issuerOf( final String token ) {
        try {
            return com.nimbusds.jwt.JWTParser.parse( token ).getJWTClaimsSet().getIssuer();
        } catch( final java.text.ParseException e ) {
            throw new IllegalStateException( e );
        }
    }

    @Test
    void signingOutEndsTheStaffSessionAndThenTheReadersOne() {
        browser( settings() );
        readerSignIn();
        staffSignIn();
        final String state = stateOfStaffSignOut( browser.signOut().orElseThrow() );

        final String next = browser.staffSignedOut( Map.of( "state", state ) ).getRedirectedUrl();
        assertTrue( next.startsWith( accounts.issuer + "/logout?" ), next );
        assertEquals( WIKI + "/", SsoTestBrowser.query( next ).get( "post_logout_redirect_uri" ) );
        assertEquals( accounts.issuer, issuerOf( SsoTestBrowser.query( next ).get( "id_token_hint" ) ) );

        assertEquals( SsoTestBrowser.CONTEXT + "/", browser.staffSignedOut( Map.of( "state", state ) ).getRedirectedUrl(), "it works once" );
    }

    /** A reader's sign-in over a staff one takes the rights away, but the staff provider still has its session. */
    @Test
    void theStaffSessionIsNotForgottenWhenTheReaderSignsInAfterIt() {
        browser( settings() );
        staffSignIn();
        readerSignIn();
        final String state = stateOfStaffSignOut( browser.signOut().orElseThrow() );
        assertTrue( browser.staffSignedOut( Map.of( "state", state ) ).getRedirectedUrl().startsWith( accounts.issuer + "/logout?" ) );
    }

    @Test
    void whoOnlySignedInAsStaffComesBackToTheFrontPage() {
        browser( settings() );
        staffSignIn();
        final String state = stateOfStaffSignOut( browser.signOut().orElseThrow() );
        assertEquals( SsoTestBrowser.CONTEXT + "/",
                browser.staffSignedOut( state == null ? Map.of() : Map.of( "state", state ) ).getRedirectedUrl() );
        assertEquals( SsoTestBrowser.CONTEXT + "/", browser.staffSignedOut( Map.of( "state", "https://evil.example" ) ).getRedirectedUrl() );
    }

    @Test
    void aStaffProviderWithoutASignOutAddressDoesNotStopTheReadersSignOut() {
        internal.metadata.put( "end_session_endpoint", null );
        browser( settings() );
        readerSignIn();
        staffSignIn();
        assertTrue( browser.signOut().orElseThrow().startsWith( accounts.issuer + "/logout?" ) );
    }

    @Test
    void withoutTheSettingThereIsNoPlaceToComeBackTo() {
        final Properties settings = settings();
        settings.remove( StaffRealm.PROP_ENABLED );
        browser( settings );
        assertEquals( 404, browser.staffSignedOut( Map.of() ).getStatus() );
    }

    private static String logoutToken( final OidcTestProvider provider, final String issuer, final String sid ) {
        final java.time.Instant now = java.time.Instant.now();
        return provider.sign( new com.nimbusds.jwt.JWTClaimsSet.Builder().issuer( issuer ).audience( OidcTestProvider.CLIENT )
                .subject( "alice-sub" ).jwtID( java.util.UUID.randomUUID().toString() ).issueTime( java.util.Date.from( now ) )
                .expirationTime( java.util.Date.from( now.plusSeconds( 60 ) ) ).claim( "sid", sid )
                .claim( "events", Map.of( "http://schemas.openid.net/event/backchannel-logout", Map.of() ) ).build() );
    }

    @Test
    void eitherProviderEndsTheSessionsItMadeAndOnlyThose() {
        final SSOConfig config = new SSOConfig( settings(), WIKI + SSOConfig.CALLBACK_PATH );
        browser = new SsoTestBrowser( config, Map.of() );
        final var reader = new org.springframework.mock.web.MockHttpSession();
        final var staff = new org.springframework.mock.web.MockHttpSession();
        // The same session id at both: they number their sessions on their own.
        config.sessions().bind( reader, new com.wikantik.auth.login.ProviderSession( accounts.issuer, "7", "a", java.time.Instant.now() ) );
        config.sessions().bind( staff, new com.wikantik.auth.login.ProviderSession( internal.issuer, "7", "b", java.time.Instant.now() ) );

        internal.signingKey = OidcTestProvider.STRANGERS_KEY;
        assertEquals( 400, browser.backChannel( logoutToken( internal, internal.issuer, "7" ) ), "not signed by the provider" );
        internal.signingKey = OidcTestProvider.KEY;
        assertEquals( 400, browser.backChannel( logoutToken( internal, "https://elsewhere.example", "7" ) ) );
        assertEquals( 400, browser.backChannel( "junk" ) );
        assertFalse( staff.isInvalid() || reader.isInvalid() );

        assertEquals( 200, browser.backChannel( logoutToken( internal, internal.issuer, "7" ) ) );
        assertTrue( staff.isInvalid() );
        assertFalse( reader.isInvalid() );
        assertEquals( 200, browser.backChannel( logoutToken( accounts, accounts.issuer, "7" ) ) );
        assertTrue( reader.isInvalid() );
    }

    /** "Cancel" at a provider, or a link that only looks like it, completes nothing: both sessions sign out as before. */
    @Test
    void aCancelledSignInChangesNothing() {
        browser( settings() );
        readerSignIn();
        browser.staffCallback( Map.of( "error", "access_denied" ) );
        assertTrue( browser.signOut().orElseThrow().startsWith( accounts.issuer + "/logout?" ), "there is no staff session to end" );

        readerSignIn();
        staffSignIn();
        browser.callback( "GET", Map.of( "error", "access_denied" ) );
        final String state = stateOfStaffSignOut( browser.signOut().orElseThrow() );
        final String next = browser.staffSignedOut( Map.of( "state", state ) ).getRedirectedUrl();
        assertEquals( accounts.issuer, issuerOf( SsoTestBrowser.query( next ).get( "id_token_hint" ) ) );
    }

    private void assertRefused( final MockHttpServletResponse response, final String from ) {
        assertEquals( SsoTestBrowser.CONTEXT + "/login?error=sso_callback_failed" + from, response.getRedirectedUrl() );
        assertNull( browser.signedInAs );
    }
}
