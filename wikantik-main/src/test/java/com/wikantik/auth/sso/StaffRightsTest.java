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

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.DefaultAuthenticationManager;
import com.wikantik.auth.Users;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.auth.login.ProviderSession;
import com.wikantik.auth.login.SsoLogin;
import com.wikantik.auth.login.UserDatabaseLoginModule;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.permissions.PagePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.spi.LoginModule;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * The rights of an administrator come with the provider they signed in through (SSI-21): the same account is a reader
 * through the readers' provider, and an administrator through the staff one for some hours.
 */
class StaffRightsTest {

    private static final String READERS = "https://auth.example/realms/accounts";
    private static final String STAFF = "https://auth.example/realms/internal";

    private TestEngine engine;
    private HttpServletRequest request;
    private HttpSession browser;
    private Class< ? extends LoginModule > recognisedBy;
    private DefaultAuthenticationManager mgr;
    private String who = Users.ADMIN;

    private void start( final String... more ) throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        props.setProperty( "wikantik.cookieAuthentication", "true" );
        props.setProperty( "wikantik.baseURL", "http://localhost:8080" );
        props.setProperty( StaffRealm.PROP_ENABLED, "true" );
        props.setProperty( StaffRealm.PROP_DISCOVERY_URI, STAFF + "/.well-known/openid-configuration" );
        props.setProperty( StaffRealm.PROP_CLIENT_SECRET, "x" );
        for( int i = 0; i < more.length; i += 2 ) {
            props.setProperty( more[ i ], more[ i + 1 ] );
        }
        engine = new TestEngine( props );
        mgr = new DefaultAuthenticationManager() {
            @Override
            public Set< Principal > doJAASLogin( final Class< ? extends LoginModule > clazz, final CallbackHandler handler,
                                                 final Map< String, String > options ) {
                return clazz == recognisedBy ? Set.of( new WikiPrincipal( who, WikiPrincipal.LOGIN_NAME ) ) : Set.of();
            }
        };
        mgr.initialize( engine, props );
        engine.setManager( AuthenticationManager.class, mgr );

        browser = SsoSessionsTest.browser();
        doReturn( "browser-1" ).when( browser ).getId();
        request = HttpMockFactory.createHttpRequest();
        doReturn( browser ).when( request ).getSession();
        doReturn( browser ).when( request ).getSession( anyBoolean() );
        final Map< String, Object > attributes = new HashMap<>();
        doAnswer( inv -> attributes.put( inv.getArgument( 0 ), inv.getArgument( 1 ) ) ).when( request ).setAttribute( anyString(), any() );
        doAnswer( inv -> attributes.get( inv.getArgument( 0, String.class ) ) ).when( request ).getAttribute( anyString() );
    }

    @AfterEach
    void tearDown() {
        SSOConfigHolder.removeConfig( engine );
        engine.stop();
    }

    private void comesThrough( final String issuer, final Duration sinceAuthentication ) throws Exception {
        final JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer( issuer ).subject( "admin-sub" ).claim( "sid", "s1" )
                .issueTime( Date.from( Instant.now().minusSeconds( 1 ) ) );
        if( sinceAuthentication != null ) {
            claims.claim( "auth_time", Instant.now().minus( sinceAuthentication ).getEpochSecond() );
        }
        final AssertionBuilder answer = AssertionBuilder.oidc();
        answer.setIdTokenString( new PlainJWT( claims.build() ).serialize() );
        browser.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, answer.build() );
        recognisedBy = SSOLoginModule.class;
        mgr.login( request );
    }

    private Session session() {
        return Wiki.session().find( engine, request );
    }

    private boolean permitted( final java.security.Permission permission ) {
        return engine.getManager( AuthorizationManager.class ).isPermitted( session(), permission );
    }

    private boolean administers() {
        final boolean permitted = permitted( new AllPermission( engine.getApplicationName() ) );
        assertEquals( permitted, Arrays.stream( session().getRoles() ).anyMatch( r -> "Admin".equals( r.getName() ) ),
                "what the roles say and what is permitted must agree" );
        return permitted;
    }

    private void assertReader() {
        assertTrue( session().isAuthenticated() );
        assertEquals( Users.ADMIN, session().getLoginPrincipal().getName() );
        assertTrue( session().isAdministrationWithheld() );
        assertFalse( administers() );
        assertTrue( session().hasPrincipal( Role.AUTHENTICATED ) );
        assertTrue( permitted( new PagePermission( engine.getApplicationName() + ":SomePage", "edit" ) ), "a reader's rights stay" );
    }

    @Test
    void throughTheStaffProviderAnAdministratorAdministers() throws Exception {
        start();
        comesThrough( STAFF, Duration.ofMinutes( 1 ) );
        assertTrue( administers() );
        assertFalse( session().isAdministrationWithheld() );
    }

    @Test
    void throughTheReadersProviderTheSameAccountIsAReader() throws Exception {
        start();
        comesThrough( READERS, Duration.ofMinutes( 1 ) );
        assertReader();
    }

    @Test
    void administrationEndsTenHoursAfterTheProviderAskedWhoItWas() throws Exception {
        start();
        comesThrough( STAFF, Duration.ofHours( 10 ).minusMinutes( 1 ) );
        assertTrue( administers() );
        session().invalidate();
        comesThrough( STAFF, Duration.ofHours( 10 ).plusMinutes( 1 ) );
        assertReader();
    }

    @Test
    void theHoursAreASetting() throws Exception {
        start( StaffRealm.PROP_ADMINISTRATION_HOURS, "1" );
        comesThrough( STAFF, Duration.ofMinutes( 59 ) );
        assertTrue( administers() );
        session().invalidate();
        comesThrough( STAFF, Duration.ofMinutes( 61 ) );
        assertReader();
    }

    @ParameterizedTest
    @ValueSource( strings = { "0", "-1" } )
    void withoutHoursNobodyAdministersThroughAProvider( final String hours ) throws Exception {
        start( StaffRealm.PROP_ADMINISTRATION_HOURS, hours );
        comesThrough( STAFF, Duration.ZERO );
        assertReader();
    }

    /** A time from a clock that runs ahead must not lengthen the hours. */
    @Test
    void aSignInFromTheFutureIsCountedFromNow() throws Exception {
        start( StaffRealm.PROP_ADMINISTRATION_HOURS, "1" );
        final StaffRealm staff = SSOConfigHolder.getConfig( engine ).staff().orElseThrow();
        final String token = new PlainJWT( new JWTClaimsSet.Builder().issuer( STAFF ).subject( "s" )
                .claim( "auth_time", Instant.now().plus( Duration.ofDays( 3 ) ).getEpochSecond() ).build() ).serialize();
        assertFalse( staff.administrationLimit( token ).endsAt().isAfter( Instant.now().plus( Duration.ofHours( 1 ) ) ) );
    }

    /** The provider leaves the time out when its client lacks the mapper: then nobody can say how old the sign-in is. */
    @Test
    void withoutTheTimeOfTheSignInThereIsNoAdministration() throws Exception {
        start();
        comesThrough( STAFF, null );
        assertReader();
    }

    @Test
    void aSamlSignInIsAReaders() throws Exception {
        start();
        browser.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, AssertionBuilder.saml().build() );
        recognisedBy = SSOLoginModule.class;
        mgr.login( request );
        assertReader();
    }

    /** The switch says that administrators come through the staff provider. A mistake in its settings must not undo that. */
    @Test
    void aStaffProviderThatIsNotSetUpLeavesReadersWithoutAdministration() throws Exception {
        start( StaffRealm.PROP_CLIENT_SECRET, "" );
        comesThrough( READERS, Duration.ZERO );
        assertReader();
        session().invalidate();
        comesThrough( STAFF, Duration.ZERO );
        assertReader();
    }

    @Test
    void withTheSwitchOffNothingChanges() throws Exception {
        start( StaffRealm.PROP_ENABLED, "false" );
        comesThrough( READERS, Duration.ofDays( 30 ) );
        assertTrue( administers() );
        assertFalse( session().isAdministrationWithheld() );
    }

    private void comesBackRemembered( final SsoLogin login, final boolean byPassword ) throws Exception {
        if( login != null ) {
            request.setAttribute( CookieAuthenticationLoginModule.SSO_LOGIN, login );
        }
        if( byPassword ) {
            request.setAttribute( CookieAuthenticationLoginModule.PASSWORD_LOGIN, Boolean.TRUE );
        }
        recognisedBy = CookieAuthenticationLoginModule.class;
        mgr.login( request );
    }

    @ParameterizedTest
    @ValueSource( strings = { READERS, STAFF } )
    void aRememberMeCookieFromAProviderBringsAReaderBack( final String issuer ) throws Exception {
        start();
        comesBackRemembered( new SsoLogin( new ProviderSession( issuer, "s1", "admin-sub", Instant.now() ), null ), false );
        assertReader();
    }

    /** From before the records named their provider. */
    @Test
    void aRememberMeCookieOfUnknownOriginBringsAReaderBack() throws Exception {
        start();
        comesBackRemembered( null, false );
        assertReader();
    }

    @Test
    void aRememberMeCookieFromAPasswordIsNotLimited() throws Exception {
        start();
        comesBackRemembered( null, true );
        assertTrue( administers() );
    }

    /** The way in when the provider is down (SSI-24), also in a browser that is signed in as a reader. */
    @Test
    void aPasswordGivesAdministrationAlsoOverAReadersSession() throws Exception {
        start();
        comesThrough( READERS, Duration.ZERO );
        assertReader();
        recognisedBy = null;
        mgr.login( session(), request, Users.ADMIN, "wrong" );
        assertReader();
        recognisedBy = UserDatabaseLoginModule.class;
        assertTrue( mgr.login( session(), request, Users.ADMIN, Users.ADMIN_PASS ) );
        assertTrue( administers() );
    }

    // ---- two sign-ins in one browser, and how each ends

    /** As the callback does: everything in the browser's session stays, and the wiki signs the person in afresh. */
    private void thenComesThrough( final String issuer ) throws Exception {
        session().invalidate();
        comesThrough( issuer, Duration.ZERO );
    }

    private void signedOutAt( final String issuer ) throws Exception {
        SSOConfigHolder.getConfig( engine ).sessions().end( new ProviderSession( issuer, "s1", "admin-sub", Instant.now() ), null );
    }

    private void assertBrowserSessionEnded( final boolean ended ) {
        org.mockito.Mockito.verify( browser, org.mockito.Mockito.times( ended ? 1 : 0 ) ).invalidate();
    }

    @Test
    void endingTheStaffSessionLeavesTheReadersSession() throws Exception {
        start();
        comesThrough( READERS, Duration.ZERO );
        thenComesThrough( STAFF );
        assertTrue( administers() );

        signedOutAt( STAFF );
        assertBrowserSessionEnded( false );
        assertReader();

        // A session the wiki lost is made again from what the browser's session holds.
        session().invalidate();
        recognisedBy = browser.getAttribute( SsoAssertion.SESSION_ATTRIBUTE ) == null ? null : SSOLoginModule.class;
        mgr.login( request );
        assertFalse( administers(), "the staff sign-in must not come back" );
        signedOutAt( READERS );
        assertBrowserSessionEnded( true );
    }

    @Test
    void endingTheReadersSessionEndsItForStaffToo() throws Exception {
        start();
        comesThrough( READERS, Duration.ZERO );
        thenComesThrough( STAFF );
        signedOutAt( READERS );
        assertBrowserSessionEnded( true );
    }

    @Test
    void aSessionThatBeganAtTheStaffProviderEndsWithIt() throws Exception {
        start();
        comesThrough( STAFF, Duration.ZERO );
        signedOutAt( READERS );
        assertBrowserSessionEnded( false );
        signedOutAt( STAFF );
        assertBrowserSessionEnded( true );
    }

    @Test
    void aReadersSessionOfAnotherPersonIsNotBeneathIt() throws Exception {
        start();
        who = Users.BOB;
        comesThrough( READERS, Duration.ZERO );
        who = Users.ADMIN;
        thenComesThrough( STAFF );
        signedOutAt( READERS );
        assertBrowserSessionEnded( false );
        signedOutAt( STAFF );
        assertBrowserSessionEnded( true );
    }

    @Test
    void aReaderSigningInAgainGivesTheStaffSessionUp() throws Exception {
        start();
        comesThrough( STAFF, Duration.ZERO );
        thenComesThrough( READERS );
        assertReader();
        signedOutAt( STAFF );
        assertBrowserSessionEnded( false );
        assertReader();
        signedOutAt( READERS );
        assertBrowserSessionEnded( true );
    }

    @Test
    void aRestoredReadersSessionIsBeneathItToo() throws Exception {
        start();
        comesBackRemembered( new SsoLogin( new ProviderSession( READERS, "s1", "admin-sub", Instant.now() ), null ), false );
        thenComesThrough( STAFF );
        assertTrue( administers() );
        signedOutAt( STAFF );
        assertBrowserSessionEnded( false );
        assertReader();
    }

    /** The sign-out came while the callback carried the reader's binding from the old session to the new one. */
    @Test
    void aReadersSessionThatEndedMeanwhileIsNotBeneathIt() throws Exception {
        start();
        comesThrough( READERS, Duration.ZERO );
        final Object reader = browser.getAttribute( SsoSessions.ATTRIBUTE );
        browser.removeAttribute( SsoSessions.ATTRIBUTE );
        signedOutAt( READERS );
        browser.setAttribute( SsoSessions.ATTRIBUTE, reader );
        thenComesThrough( STAFF );
        org.junit.jupiter.api.Assertions.assertNull( browser.getAttribute( SsoSessions.ATTRIBUTE ) );
        assertTrue( administers() );
        signedOutAt( STAFF );
        assertBrowserSessionEnded( true );
    }

    @Test
    void aStaffSignInThatIsOverAlreadyGivesNothing() throws Exception {
        start();
        signedOutAt( STAFF );
        comesThrough( STAFF, Duration.ZERO );
        assertFalse( session().isAuthenticated() );
    }
}
