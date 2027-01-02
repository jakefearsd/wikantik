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

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.JWTClaimsSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static com.wikantik.auth.sso.SsoTestBrowser.CONTEXT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sign-ins through an OpenID Connect provider, message by message: what the wiki asks the provider, what it accepts and
 * what is left in the session. Written against pac4j before it was replaced, so a provider that is set up for the wiki
 * notices no difference; apart from {@link StoredAssertion} nothing here knows the implementation.
 */
class OidcSignInConversationTest {

    private static final String WIKI = "https://wiki.example" + CONTEXT;
    private static final String CALLBACK = WIKI + "/sso/callback";
    private static final String FAILED = CONTEXT + "/login?error=sso_callback_failed";
    private static final String NOT_STARTED = CONTEXT + "/login?error=sso_redirect_failed";
    private static final String FRONT_PAGE = CONTEXT + "/wiki/Main";

    private OidcTestProvider provider;
    private final Properties settings = new Properties();
    private final Map< String, String > loginOptions = new HashMap<>();
    private SsoTestBrowser browser;

    @BeforeEach
    void setUp() throws Exception {
        provider = new OidcTestProvider();
        settings.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        settings.setProperty( SSOConfig.PROP_SSO_TYPE, "oidc" );
        settings.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, provider.discoveryUri() );
        settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, OidcTestProvider.CLIENT );
        settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, OidcTestProvider.SECRET );
    }

    @AfterEach
    void tearDown() {
        if( browser != null ) {
            browser.close();
        }
        provider.close();
    }

    /** The browser, made at first use so a test can change settings and provider before. */
    private SsoTestBrowser browser() {
        if( browser == null ) {
            browser = new SsoTestBrowser( new SSOConfig( settings, CALLBACK ), loginOptions );
        }
        return browser;
    }

    private String start() {
        return browser().login( Map.of() ).getRedirectedUrl();
    }

    private MockHttpServletResponse finish( final Map< String, String > back ) {
        return browser().callback( "GET", back );
    }

    private MockHttpServletResponse signIn() {
        return finish( provider.approve( start() ) );
    }

    private void assertSignedIn( final MockHttpServletResponse response ) {
        assertEquals( FRONT_PAGE, response.getHeader( "Location" ) );
        assertEquals( 302, response.getStatus() );
        assertEquals( Set.of( "Location" ), Set.copyOf( response.getHeaderNames() ) );
        assertEquals( "alice", browser.signedInAs );
    }

    private void assertRefused( final MockHttpServletResponse response ) {
        assertEquals( FAILED, response.getHeader( "Location" ) );
        assertEquals( 302, response.getStatus() );
        assertNull( browser.signedInAs );
        assertNull( StoredAssertion.in( browser.session ) );
    }

    // ---- the way to the provider

    @Test
    void theAuthorizationRequestCarriesExactlyThis() {
        final MockHttpServletResponse response = browser().login( Map.of() );
        final String address = response.getRedirectedUrl();
        final Map< String, String > sent = SsoTestBrowser.query( address );

        assertEquals( 302, response.getStatus() );
        assertEquals( Set.of( "Location" ), Set.copyOf( response.getHeaderNames() ) );
        assertEquals( provider.issuer + "/auth", address.substring( 0, address.indexOf( '?' ) ) );
        assertEquals( Set.of( "scope", "response_type", "redirect_uri", "client_id", "state", "code_challenge", "code_challenge_method" ),
                sent.keySet() );
        assertEquals( "openid profile email", sent.get( "scope" ) );
        assertEquals( "code", sent.get( "response_type" ) );
        assertEquals( "wikantik", sent.get( "client_id" ) );
        assertEquals( CALLBACK, sent.get( "redirect_uri" ) );
        assertEquals( "S256", sent.get( "code_challenge_method" ) );
        assertTrue( sent.get( "code_challenge" ).matches( "[A-Za-z0-9_-]{43}" ), sent.get( "code_challenge" ) );
        assertTrue( sent.get( "state" ).matches( "[A-Za-z0-9_-]{10,}" ), sent.get( "state" ) );
        assertTrue( address.contains( "scope=openid%20profile%20email&" ) || address.endsWith( "scope=openid%20profile%20email" ),
                "a space is %20: " + address );
        assertTrue( address.contains( "redirect_uri=https%3A%2F%2Fwiki.example%2Fwiki-app%2Fsso%2Fcallback" ), address );
    }

    /** Every character in its place: a provider's filter, log or test may compare the address as text. */
    @ParameterizedTest
    @CsvSource( { "false, false", "true, false", "false, true", "true, true" } )
    void theAddressIsThisToTheLetter( final boolean hint, final boolean chooser ) {
        if( hint ) {
            settings.setProperty( SSOConfig.PROP_OIDC_IDP_HINT, "google" );
        }
        final String address = browser().login( chooser ? Map.of( "prompt", "select_account" ) : Map.of() ).getRedirectedUrl();
        assertEquals( provider.issuer + "/auth?scope=openid%20profile%20email&response_type=code"
                        + "&redirect_uri=https%3A%2F%2Fwiki.example%2Fwiki-app%2Fsso%2Fcallback&state=STATE&code_challenge_method=S256"
                        + "&client_id=wikantik&code_challenge=CHALLENGE" + ( hint ? "&kc_idp_hint=google" : "" )
                        + ( chooser ? "&prompt=select_account" : "" ),
                address.replaceFirst( "([?&]state=)[A-Za-z0-9_-]+", "$1STATE" ).replaceFirst( "([?&]code_challenge=)[A-Za-z0-9_-]+", "$1CHALLENGE" ) );
    }

    @Test
    void everyAttemptHasItsOwnStateAndProof() {
        final Map< String, String > one = SsoTestBrowser.query( start() );
        final Map< String, String > two = SsoTestBrowser.query( start() );
        assertNotEquals( one.get( "state" ), two.get( "state" ) );
        assertNotEquals( one.get( "code_challenge" ), two.get( "code_challenge" ) );
    }

    @Test
    void theHintForABrokerIsSentOnlyWhenSet() {
        assertFalse( SsoTestBrowser.query( start() ).containsKey( "kc_idp_hint" ) );
        browser.close();
        browser = null;
        settings.setProperty( SSOConfig.PROP_OIDC_IDP_HINT, " google " );
        assertEquals( "google", SsoTestBrowser.query( start() ).get( "kc_idp_hint" ) );
    }

    @Test
    void theAccountChooserIsAskedForAtTheEndOfTheAddress() {
        final String address = browser().login( Map.of( "prompt", "select_account" ) ).getRedirectedUrl();
        assertTrue( address.endsWith( "&prompt=select_account" ), address );
        assertFalse( SsoTestBrowser.query( browser().login( Map.of( "prompt", "none" ) ).getRedirectedUrl() ).containsKey( "prompt" ) );
    }

    @ParameterizedTest
    @CsvSource( delimiter = '|', textBlock = """
            openid                | openid
            openid email groups   | openid email groups
            openid,email          | openid email
            """ )
    void theScopeSettingIsPassedOn( final String setting, final String sent ) {
        settings.setProperty( SSOConfig.PROP_OIDC_SCOPE, setting );
        assertEquals( sent, SsoTestBrowser.query( start() ).get( "scope" ) );
    }

    @Test
    void withoutTheOpenidScopeNoSignInStarts() {
        settings.setProperty( SSOConfig.PROP_OIDC_SCOPE, "profile email" );
        assertEquals( NOT_STARTED, start() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "OidcClient", "oidcclient", " OidcClient ", "" } )
    void theClientIsFoundByName( final String name ) {
        assertTrue( browser().login( Map.of( "client_name", name ) ).getRedirectedUrl().startsWith( provider.issuer + "/auth?" ) );
    }

    @Test
    void anUnknownClientIsReported() {
        assertEquals( CONTEXT + "/login?error=no_sso_client",
                browser().login( Map.of( "client_name", "SAML2Client" ) ).getRedirectedUrl() );
    }

    /** A script cannot follow the redirect to another site, so it is told at once. */
    @Test
    void aScriptIsNotSentToTheProvider() {
        final MockHttpServletRequest request = browser().request( "GET", "/sso/login", Map.of() );
        request.addHeader( "X-Requested-With", "XMLHttpRequest" );
        assertEquals( NOT_STARTED, browser().login( request ).getRedirectedUrl() );
    }

    @Test
    void aProviderWithoutClientSecretBasicIsNotAsked() {
        provider.metadata.put( "token_endpoint_auth_methods_supported", List.of( "private_key_jwt" ) );
        assertEquals( NOT_STARTED, start() );
    }

    /** OpenID Connect Discovery: a provider that lists no methods supports client_secret_basic. */
    @Test
    void aProviderThatListsNoMethodsGetsClientSecretBasic() {
        provider.metadata.put( "token_endpoint_auth_methods_supported", null );
        assertSignedIn( signIn() );
    }

    // ---- a provider that is down

    @Test
    void theProviderIsFirstAskedWhenAReaderSignsIn() {
        browser();
        assertEquals( List.of(), provider.asked );
        start();
        assertFalse( provider.askedAt( "openid-configuration" ).isEmpty() );
        assertEquals( List.of(), provider.askedAt( "token" ) );
    }

    @Test
    void anUnreachableProviderIsSaidAndNoSessionIsMade() throws Exception {
        final int nobody;
        try( ServerSocket free = new ServerSocket( 0 ) ) {
            nobody = free.getLocalPort();
        }
        settings.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, "http://localhost:" + nobody + "/.well-known/openid-configuration" );
        assertEquals( CONTEXT + "/login?error=sso_unavailable", start() );
        assertNull( browser.session );
    }

    @Test
    void theDiscoveryDocumentIsReadOnceForManySignIns() {
        assertSignedIn( signIn() );
        final int reads = provider.askedAt( "openid-configuration" ).size();
        assertSignedIn( signIn() );
        assertSignedIn( signIn() );
        assertEquals( reads, provider.askedAt( "openid-configuration" ).size() );
        assertEquals( 1, provider.askedAt( "keys" ).size() );
    }

    /** A document that cannot be used is read again at a later sign-in; nothing has to be restarted. */
    @Test
    void aBrokenDiscoveryDocumentIsReadAgain() throws Exception {
        provider.metadata.put( "issuer", null );
        assertEquals( NOT_STARTED, start() );
        provider.metadata.clear();
        String address = start();
        for( int i = 0; i < 50 && NOT_STARTED.equals( address ); i++ ) {
            Thread.sleep( 200 );
            address = start();
        }
        assertSignedIn( finish( provider.approve( address ) ) );
    }

    // ---- the way back

    @Test
    void aSignInEndsOnTheFrontPageInANewSession() {
        final String address = start();
        browser.session.setAttribute( "kept", "value" );
        final var before = browser.session;

        assertSignedIn( finish( provider.approve( address ) ) );

        assertTrue( before.isInvalid(), "session fixation" );
        assertNotEquals( before.getId(), browser.session.getId() );
        assertEquals( "value", browser.session.getAttribute( "kept" ) );
        final StoredAssertion stored = StoredAssertion.in( browser.session );
        assertEquals( "alice-sub", stored.id() );
        assertEquals( "alice", stored.username() );
        assertEquals( 3, stored.idToken().split( "\\." ).length );
        assertEquals( stored.idToken(), browser.session.getAttribute( SsoSignOut.ID_TOKEN ) );
    }

    /** 303 turns the provider's form post into a GET of the landing page. */
    @Test
    void anAnswerInAFormPostIsAcceptedToo() {
        final MockHttpServletResponse response = browser().callback( "POST", provider.approve( start() ) );
        assertEquals( FRONT_PAGE, response.getHeader( "Location" ) );
        assertEquals( 303, response.getStatus() );
        assertEquals( "alice", browser.signedInAs );
    }

    @Test
    void theReaderLandsWhereTheSignInStarted() {
        final String address = browser().login( Map.of( "return", CONTEXT + "/wiki/Some%20Page" ) ).getRedirectedUrl();
        final MockHttpServletResponse response = finish( provider.approve( address ) );
        assertEquals( CONTEXT + "/wiki/Some%20Page", response.getHeader( "Location" ) );
        assertNull( browser.session.getAttribute( SsoReturnPath.SESSION_ATTRIBUTE ) );
    }

    @Test
    void theTokenRequestCarriesExactlyThis() {
        final String address = start();
        assertSignedIn( finish( provider.approve( address ) ) );

        final OidcTestProvider.Asked token = provider.askedAt( "token" ).getFirst();
        assertEquals( "POST", token.method() );
        assertEquals( Set.of( "grant_type", "code", "redirect_uri", "code_verifier" ), token.parameters().keySet() );
        assertEquals( "authorization_code", token.parameters().get( "grant_type" ) );
        assertEquals( "the-code", token.parameters().get( "code" ) );
        assertEquals( CALLBACK, token.parameters().get( "redirect_uri" ) );
        assertEquals( "Basic " + Base64.getEncoder().encodeToString(
                ( OidcTestProvider.CLIENT + ":" + OidcTestProvider.SECRET ).getBytes( StandardCharsets.UTF_8 ) ),
                token.headers().get( "authorization" ) );
        assertTrue( token.headers().get( "content-type" ).startsWith( "application/x-www-form-urlencoded" ) );

        final OidcTestProvider.Asked info = provider.askedAt( "userinfo" ).getFirst();
        assertEquals( "GET", info.method() );
        assertEquals( "Bearer the-access-token", info.headers().get( "authorization" ) );
        assertEquals( Map.of(), info.parameters() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "state", "code" } )
    void anAnswerWithoutStateOrCodeIsRefused( final String missing ) {
        final Map< String, String > back = provider.approve( start() );
        back.remove( missing );
        assertRefused( finish( back ) );
        assertEquals( List.of(), provider.askedAt( "token" ) );
    }

    @Test
    void anAnswerWithAnotherStateIsRefused() {
        final Map< String, String > back = provider.approve( start() );
        back.put( "state", back.get( "state" ) + "x" );
        assertRefused( finish( back ) );
        assertEquals( List.of(), provider.askedAt( "token" ) );
    }

    @Test
    void anAnswerToABrowserThatNeverAskedIsRefused() {
        final Map< String, String > back = provider.approve( start() );
        browser.session = null;
        assertRefused( finish( back ) );
        assertEquals( List.of(), provider.askedAt( "token" ) );
    }

    @Test
    void theLastOfTwoAttemptsInOneBrowserCounts() {
        final Map< String, String > first = provider.approve( start() );
        final Map< String, String > second = provider.approve( start() );
        assertRefused( finish( first ) );
        assertSignedIn( finish( second ) );
    }

    /** A reader who goes back and sends the answer again has a provider that decides whether the code is still good. */
    @Test
    void theSameAnswerTwiceIsForTheProviderToJudge() {
        final Map< String, String > back = provider.approve( start() );
        assertSignedIn( finish( back ) );
        assertSignedIn( finish( back ) );
        assertEquals( 2, provider.askedAt( "token" ).size() );
    }

    /** Cancelled at the provider: a guest on the page the sign-in started from. The next attempt fails once, then it works. */
    @Test
    void aCancelledSignInLeavesAGuest() {
        final String address = start();
        final MockHttpServletResponse response = finish( Map.of( "error", "access_denied", "state", SsoTestBrowser.query( address ).get( "state" ) ) );
        assertEquals( FRONT_PAGE, response.getHeader( "Location" ) );
        assertEquals( 302, response.getStatus() );
        assertNull( browser.signedInAs );
        assertNull( StoredAssertion.in( browser.session ) );
        assertEquals( List.of(), provider.askedAt( "token" ) );

        assertEquals( NOT_STARTED, start() );
        assertSignedIn( signIn() );
    }

    /** Any site can link to the callback address with an error. Only the answer to the sign-in under way may count as a cancellation. */
    @ParameterizedTest
    @ValueSource( strings = { "", "x" } )
    void anErrorThatAnswersNoSignInDoesNotSpoilTheNextOne( final String state ) {
        final Map< String, String > forged = state.isEmpty() ? Map.of( "error", "x" ) : Map.of( "error", "x", "state", state );
        assertEquals( FRONT_PAGE, browser().callback( "GET", forged ).getHeader( "Location" ) );
        assertSignedIn( signIn() );

        final Map< String, String > back = provider.approve( start() );
        assertEquals( FRONT_PAGE, finish( forged ).getHeader( "Location" ) );
        assertSignedIn( finish( back ) );
        assertSignedIn( signIn() );
    }

    @Test
    void theIssuerInTheAnswerIsCheckedWhenTheProviderPromisesIt() {
        provider.metadata.put( "authorization_response_iss_parameter_supported", true );
        final Map< String, String > back = provider.approve( start() );
        assertRefused( finish( back ) );
        back.put( "iss", "https://another.example" );
        assertRefused( finish( back ) );
        back.put( "iss", provider.issuer );
        assertSignedIn( finish( back ) );
    }

    @ParameterizedTest
    @ValueSource( ints = { 400, 401, 500 } )
    void aRefusedCodeEndsTheSignIn( final int status ) {
        provider.tokenStatus = status;
        assertRefused( signIn() );
        assertEquals( List.of(), provider.askedAt( "userinfo" ) );
    }

    @Test
    void aSilentTokenEndpointHoldsTheReaderFiveSeconds() {
        provider.tokenDelay = 9_000;
        final long before = System.nanoTime();
        assertRefused( signIn() );
        final long seconds = ( System.nanoTime() - before ) / 1_000_000_000;
        assertTrue( seconds >= 4 && seconds < 8, seconds + " s" );
    }

    /** With one kind of client the answer needs no name, and one that carries another name is still that client's. */
    @Test
    void theOnlyClientNeedsNoNameInTheAnswer() {
        final Map< String, String > back = provider.approve( start() );
        back.put( "client_name", "Nobody" );
        assertSignedIn( finish( back ) );
    }

    // ---- the ID token

    @Test
    void anIdTokenOfAnotherIssuerIsRefused() {
        provider.idToken.put( "iss", "https://another.example" );
        assertRefused( signIn() );
    }

    @Test
    void anIdTokenForAnotherClientIsRefused() {
        provider.idToken.put( "aud", "another-client" );
        assertRefused( signIn() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "iss", "sub", "aud", "exp", "iat" } )
    void anIdTokenWithoutARequiredClaimIsRefused( final String claim ) {
        provider.idToken.put( claim, null );
        assertRefused( signIn() );
    }

    @Test
    void anIdTokenSignedByAStrangerIsRefused() {
        provider.signingKey = OidcTestProvider.STRANGERS_KEY;
        assertRefused( signIn() );
    }

    @Test
    void anUnsignedIdTokenIsRefused() {
        provider.unsigned = true;
        assertRefused( signIn() );
    }

    @Test
    void aProviderThatOffersUnsignedTokensIsNotUsed() {
        provider.metadata.put( "id_token_signing_alg_values_supported", List.of( "RS256", "none" ) );
        assertEquals( NOT_STARTED, start() );
    }

    @Test
    void anAlgorithmTheProviderDoesNotListIsRefused() {
        provider.algorithm = JWSAlgorithm.ES256;
        assertRefused( signIn() );
    }

    @ParameterizedTest
    @ValueSource( strings = { "RS256", "RS512", "PS256", "ES256", "HS256" } )
    void everyListedAlgorithmIsAccepted( final String algorithm ) {
        provider.metadata.put( "id_token_signing_alg_values_supported", List.of( "RS384", algorithm ) );
        provider.algorithm = JWSAlgorithm.parse( algorithm );
        assertSignedIn( signIn() );
    }

    /** The public key as the secret of an HMAC, a classic: the provider lists no HMAC, so none is accepted. */
    @Test
    void anHmacIsRefusedWhenTheProviderSignsWithKeys() {
        provider.algorithm = JWSAlgorithm.HS256;
        assertRefused( signIn() );
    }

    @ParameterizedTest
    @CsvSource( { "exp, -20, true", "exp, -45, false", "iat, 20, true", "iat, 45, false" } )
    void clocksMayDifferByHalfAMinute( final String claim, final int seconds, final boolean accepted ) {
        provider.idToken.put( claim, Date.from( Instant.now().plusSeconds( seconds ) ) );
        final MockHttpServletResponse response = signIn();
        if( accepted ) {
            assertSignedIn( response );
        } else {
            assertRefused( response );
        }
    }

    /** The client among several audiences is enough; the authorized party is not looked at. */
    @ParameterizedTest
    @ValueSource( strings = { "", OidcTestProvider.CLIENT, "another-client" } )
    void theClientMayBeOneOfSeveralAudiences( final String authorizedParty ) {
        provider.idToken.put( "aud", List.of( "another-client", OidcTestProvider.CLIENT ) );
        provider.idToken.put( "azp", authorizedParty.isEmpty() ? null : authorizedParty );
        assertSignedIn( signIn() );
    }

    // ---- the claims

    @Test
    void userInfoWinsAndTheIdTokenFillsTheGaps() {
        provider.idToken.put( "name", "Name In The Token" );
        provider.idToken.put( "google_sub", "g-1" );
        provider.idToken.put( "email_verified", true );
        provider.userInfo = Map.of( "sub", "alice-sub", "name", "Name In User Info", "email", "alice@example.com",
                "groups", List.of( "a", "b" ) );
        assertSignedIn( signIn() );

        final Map< String, Object > claims = StoredAssertion.in( browser.session ).attributes();
        assertEquals( "Name In User Info", claims.get( "name" ) );
        assertEquals( "alice@example.com", claims.get( "email" ) );
        assertEquals( "alice", claims.get( "preferred_username" ) );
        assertEquals( "g-1", claims.get( "google_sub" ) );
        assertEquals( "alice-sub", claims.get( "sub" ) );
        assertEquals( provider.issuer, claims.get( "iss" ) );
        assertEquals( "provider-session", claims.get( "sid" ) );
        assertEquals( List.of( "a", "b" ), claims.get( "groups" ) );
        assertEquals( "true", claims.get( "email_verified" ).toString() );
    }

    /**
     * Without a user info answer the subject is not among the claims, only the profile's id. The login module then goes
     * by the login name, as {@code SSOLoginModule.readClaims} documents.
     */
    @ParameterizedTest
    @ValueSource( booleans = { true, false } )
    void withoutUserInfoTheIdTokenIsEnough( final boolean endpointExists ) {
        if( endpointExists ) {
            provider.userInfo = null; // answers 401
        } else {
            provider.metadata.put( "userinfo_endpoint", null );
        }
        assertSignedIn( signIn() );
        final StoredAssertion stored = StoredAssertion.in( browser.session );
        assertEquals( "alice-sub", stored.id() );
        assertEquals( provider.issuer, stored.attributes().get( "iss" ) );
        assertFalse( stored.attributes().containsKey( "sub" ) );
        assertEquals( endpointExists ? 1 : 0, provider.askedAt( "userinfo" ).size() );
    }

    @Test
    void userInfoAboutSomebodyElseIsRefused() {
        provider.userInfo = Map.of( "sub", "mallory-sub", "email", "mallory@example.com" );
        assertRefused( signIn() );
    }

    @ParameterizedTest
    @CsvSource( { "200, application/json, not json", "200, text/html, <p>hello</p>", "200, application/json, {}" } )
    void userInfoThatCannotBeReadIsRefused( final int status, final String type, final String body ) {
        provider.userInfoStatus = status;
        provider.userInfoType = type;
        provider.rawUserInfo = body;
        assertRefused( signIn() );
    }

    @ParameterizedTest
    @ValueSource( ints = { 403, 404, 500 } )
    void anErrorFromUserInfoLeavesTheIdToken( final int status ) {
        provider.userInfoStatus = status;
        provider.rawUserInfo = "oops";
        provider.userInfoType = "text/plain";
        assertSignedIn( signIn() );
        assertFalse( StoredAssertion.in( browser.session ).attributes().containsKey( "sub" ) );
    }

    @Test
    void signedUserInfoIsRead() {
        provider.userInfoType = "application/jwt";
        provider.rawUserInfo = provider.sign( new JWTClaimsSet.Builder().issuer( provider.issuer ).audience( OidcTestProvider.CLIENT )
                .subject( "alice-sub" ).claim( "name", "Alice Signed" ).build() );
        assertSignedIn( signIn() );
        assertEquals( "Alice Signed", StoredAssertion.in( browser.session ).attributes().get( "name" ) );
    }

    @Test
    void withoutAUserNameTheSubjectSignsIn() {
        provider.idToken.put( "preferred_username", null );
        assertEquals( FRONT_PAGE, signIn().getHeader( "Location" ) );
        assertEquals( "alice-sub", browser.signedInAs );
        assertNull( StoredAssertion.in( browser.session ).username() );
    }

    @Test
    void aConfiguredClaimNamesTheLogin() {
        loginOptions.put( SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "email" );
        provider.userInfo = Map.of( "sub", "alice-sub", "email", "alice@example.com" );
        signIn();
        assertEquals( "alice@example.com", browser.signedInAs );
    }

    /** One claim of every JSON kind, as the login module and the provisioning read them. */
    @Test
    void claimsKeepTheirKind() {
        final Map< String, Object > info = new LinkedHashMap<>();
        info.put( "sub", "alice-sub" );
        info.put( "number", 42 );
        info.put( "flag", Boolean.TRUE );
        info.put( "address", Map.of( "country", "NL" ) );
        info.put( "locale", "nl-NL" );
        info.put( "zoneinfo", "Europe/Amsterdam" );
        info.put( "website", "https://alice.example/" );
        info.put( "picture", "https://alice.example/me.png" );
        info.put( "updated_at", 1_700_000_000L );
        info.put( "none", null );
        provider.userInfo = info;
        assertSignedIn( signIn() );

        final Map< String, Object > claims = StoredAssertion.in( browser.session ).attributes();
        assertEquals( "42", SSOLoginModule.firstScalar( claims.get( "number" ) ) );
        assertEquals( "true", SSOLoginModule.firstScalar( claims.get( "flag" ) ) );
        assertEquals( "Europe/Amsterdam", SSOLoginModule.firstScalar( claims.get( "zoneinfo" ) ) );
        assertEquals( "https://alice.example/", SSOLoginModule.firstScalar( claims.get( "website" ) ) );
        assertEquals( "https://alice.example/me.png", SSOLoginModule.firstScalar( claims.get( "picture" ) ) );
        assertFalse( claims.containsKey( "none" ) );
    }

    // ---- signing out

    @Test
    void theSignOutAddressComesFromTheProvider() {
        assertSignedIn( signIn() );
        final MockHttpServletRequest request = browser.request( "POST", "/api/auth/logout", Map.of() );
        final SSOConfig config = new SSOConfig( settings, CALLBACK );
        final String token = StoredAssertion.in( browser.session ).idToken();
        final var engine = com.wikantik.MockEngineBuilder.engine().build();
        SSOConfigHolder.setConfig( engine, config );
        assertEquals( provider.issuer + "/logout?client_id=wikantik&post_logout_redirect_uri=https%3A%2F%2Fwiki.example%2Fwiki-app%2F"
                + "&id_token_hint=" + token, SsoSignOut.url( engine, request ).orElseThrow() );
        provider.metadata.put( "end_session_endpoint", null );
        SSOConfigHolder.setConfig( engine, new SSOConfig( settings, CALLBACK ) );
        assertTrue( SsoSignOut.url( engine, request ).isEmpty() );
        SSOConfigHolder.removeConfig( engine );
    }

    private String logoutToken( final Map< String, Object > changes ) {
        final Map< String, Object > claims = new LinkedHashMap<>();
        claims.put( "iss", provider.issuer );
        claims.put( "aud", OidcTestProvider.CLIENT );
        claims.put( "iat", new Date() );
        claims.put( "exp", Date.from( Instant.now().plusSeconds( 60 ) ) );
        claims.put( "jti", "j1" );
        claims.put( "sid", "provider-session" );
        claims.put( "events", Map.of( "http://schemas.openid.net/event/backchannel-logout", Collections.emptyMap() ) );
        claims.putAll( changes );
        final JWTClaimsSet.Builder set = new JWTClaimsSet.Builder();
        claims.forEach( set::claim );
        provider.type = "logout+jwt";
        return provider.sign( set.build() );
    }

    /**
     * {@code /sso/backchannel} is where a provider reports the end of a session. The same message at the callback is
     * answered, so a provider set up that way sees no error, but nobody is signed out by it.
     */
    @Test
    void aSignOutReportAtTheCallbackIsOnlyAnswered() throws Exception {
        provider.metadata.put( "backchannel_logout_supported", true );
        assertSignedIn( signIn() );
        final var session = browser.session;
        browser.session = null;

        for( final Map< String, Object > wrong : List.< Map< String, Object > >of( Map.of( "nonce", "n" ), Map.of( "aud", "another" ),
                Map.of( "iss", "https://another.example" ), Map.of( "events", Map.of() ) ) ) {
            assertEquals( 400, browser.callback( "POST", Map.of( "logout_token", logoutToken( wrong ) ) ).getStatus(), wrong.toString() );
        }
        assertEquals( 400, browser.callback( "POST", Map.of( "logout_token", "junk" ) ).getStatus() );
        final MockHttpServletResponse good = browser.callback( "POST", Map.of( "logout_token", logoutToken( Map.of() ) ) );
        assertEquals( 200, good.getStatus() );
        assertEquals( "no-cache, no-store", good.getHeader( "Cache-Control" ) );
        assertEquals( "no-cache", good.getHeader( "Pragma" ) );
        assertEquals( "", good.getContentAsString() );
        assertNull( good.getHeader( "Location" ) );
        assertNull( browser.session );
        assertFalse( session.isInvalid() );
        assertNull( StoredAssertion.in( session ), "no later request signs in with it" );
    }

    /** A provider may have any browser load the address, not only the one that signed in. */
    @Test
    void aSignOutFrameInAnotherBrowserForgetsTheAssertionToo() {
        assertSignedIn( signIn() );
        final var session = browser.session;
        browser.session = null;
        assertEquals( 200, browser.callback( "GET", Map.of( "sid", "another" ) ).getStatus() );
        assertTrue( StoredAssertion.in( session ) != null );
        assertEquals( 200, browser.callback( "GET", Map.of( "sid", "provider-session" ) ).getStatus() );
        assertNull( StoredAssertion.in( session ) );
        assertFalse( session.isInvalid() );
    }

    /** The front-channel variant, which a provider loads in a hidden frame of the reader's browser. */
    @ParameterizedTest
    @CsvSource( { "provider-session, false", "another-session, true" } )
    void aSignOutFrameForgetsOnlyTheAssertionOfThatSession( final String sid, final boolean kept ) throws Exception {
        assertSignedIn( signIn() );
        final MockHttpServletResponse response = browser.callback( "GET", Map.of( "sid", sid, "iss", provider.issuer ) );
        assertEquals( 200, response.getStatus() );
        assertEquals( "no-cache, no-store", response.getHeader( "Cache-Control" ) );
        assertEquals( "", response.getContentAsString() );
        assertNull( response.getHeader( "Location" ) );
        assertEquals( kept, StoredAssertion.in( browser.session ) != null );
        assertFalse( browser.session.isInvalid() );
    }
}
