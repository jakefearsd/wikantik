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

import com.wikantik.HttpMockFactory;
import com.wikantik.auth.AbstractJdbcUsersEngineTest;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.login.WebContainerCallbackHandler;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.security.auth.Subject;
import javax.security.auth.login.FailedLoginException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/**
 * How a sign-in through a broker (Keycloak, claim {@code google_sub}) finds its account: a known identity, then the
 * account from before the move, then a new account; never an account that is not linked to the person.
 */
class SsoAccountLookupTest extends AbstractJdbcUsersEngineTest {

    private static final String KEYCLOAK = "https://auth.example/realms/accounts";
    private static final String GOOGLE = "https://accounts.google.com";
    private static final Map< String, String > BROKER_OPTIONS = Map.of(
            SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "email", SSOLoginModule.OPTION_LINK_CLAIM, "google_sub" );
    private static final Map< String, String > DIRECT_OPTIONS = Map.of( SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "email" );

    private SsoIdentityStore store;
    private HttpServletRequest lastRequest;

    @BeforeEach
    void setUpSso() throws Exception {
        store = new SsoIdentityStore( ds );
        engine.setManager( SsoIdentityStore.class, store );
        final Properties sso = new Properties();
        sso.setProperty( SSOConfig.PREFIX_CLAIM_MAPPING + "loginName", "email" );
        SSOConfigHolder.setConfig( engine, new SSOConfig( sso, "http://localhost/sso/callback" ) );
        deleteTestAccounts();
    }

    @AfterEach
    void tearDownSso() throws Exception {
        SSOConfigHolder.removeConfig( engine );
        deleteTestAccounts();
    }

    /** Straight from the tables: deleting through the user store would block the login names for the next test. */
    private void deleteTestAccounts() throws Exception {
        sql( "DELETE FROM users WHERE login_name LIKE '%@lookup.test'" );
        sql( "DELETE FROM deleted_logins WHERE login_name LIKE '%@lookup.test'" );
    }

    private void sql( final String statement ) throws Exception {
        try( Connection c = ds.getConnection(); Statement s = c.createStatement() ) {
            s.executeUpdate( statement );
        }
    }

    private static AssertionBuilder assertion( final String issuer, final String sub, final String googleSub, final String email ) {
        final AssertionBuilder p = AssertionBuilder.oidc();
        p.setId( sub );
        p.addAttribute( "iss", issuer );
        p.addAttribute( "sub", sub );
        p.addAttribute( "email", email );
        if( googleSub != null ) {
            p.addAttribute( "google_sub", googleSub );
        }
        return p;
    }

    private void account( final String login, final String ssoSubject ) throws Exception {
        final UserProfile p = db.newProfile();
        p.setLoginName( login );
        p.setFullname( "Name " + login.replace( "@lookup.test", "" ) );
        if( ssoSubject != null ) {
            p.getAttributes().put( SSOAutoProvisionService.ATTR_SSO_SUBJECT, ssoSubject );
        }
        db.save( p );
    }

    private Object ssoSubject( final String login ) throws Exception {
        return db.findByLoginName( login ).getAttributes().get( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
    }

    /** Signs in and returns the wiki login name the session is bound to. */
    private String signIn( final AssertionBuilder profile, final Map< String, String > options ) throws Exception {
        lastRequest = HttpMockFactory.createHttpRequest();
        final jakarta.servlet.http.HttpSession session = lastRequest.getSession();
        profile.storeIn( session );
        final Subject subject = new Subject();
        final SSOLoginModule module = new SSOLoginModule();
        module.initialize( subject, new WebContainerCallbackHandler( engine, lastRequest ), new HashMap<>(), options );
        assertTrue( module.login() );
        assertTrue( module.commit() );
        return subject.getPrincipals( WikiPrincipal.class ).iterator().next().getName();
    }

    private void assertRefused( final AssertionBuilder profile, final Map< String, String > options, final SsoRefusal reason ) {
        assertThrows( FailedLoginException.class, () -> signIn( profile, options ) );
        verify( lastRequest ).setAttribute( SsoRefusal.REQUEST_ATTRIBUTE, reason );
    }

    @Test
    void anAccountFromBeforeTheMoveIsRecognisedByItsGoogleIdAndThenByTheIdentity() throws Exception {
        account( "ann@lookup.test", "g-ann" );

        assertEquals( "ann@lookup.test", signIn( assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" ), BROKER_OPTIONS ) );

        assertEquals( "ann@lookup.test", store.find( KEYCLOAK, "kc-ann" ).orElseThrow().loginName() );
        assertEquals( "g-ann", ssoSubject( "ann@lookup.test" ), "going back to Google directly must stay possible" );
        // the claim is needed only once
        assertEquals( "ann@lookup.test", signIn( assertion( KEYCLOAK, "kc-ann", null, "ann@lookup.test" ), BROKER_OPTIONS ) );
    }

    @Test
    void aChangedEmailAddressStillReachesTheSameAccount() throws Exception {
        account( "ann@lookup.test", "g-ann" );

        final AssertionBuilder moved = assertion( KEYCLOAK, "kc-ann", "g-ann", "ann.new@lookup.test" );
        assertEquals( "ann@lookup.test", signIn( moved, BROKER_OPTIONS ), "first sign-in after the move" );
        assertEquals( "ann@lookup.test", signIn( moved, BROKER_OPTIONS ), "and by the stored identity" );
        assertThrows( Exception.class, () -> db.findByLoginName( "ann.new@lookup.test" ), "no second account" );
    }

    @Test
    void aKnownIdentityWinsWhenItsNewAddressIsSomeoneElsesAccount() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        account( "bob@lookup.test", "g-bob" );
        signIn( assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" ), BROKER_OPTIONS );

        assertEquals( "ann@lookup.test", signIn( assertion( KEYCLOAK, "kc-ann", "g-ann", "bob@lookup.test" ), BROKER_OPTIONS ) );
    }

    @Test
    void aNewReaderGetsOneAccountThatAlsoWorksWhenGoogleIsUsedDirectlyAgain() throws Exception {
        assertEquals( "new@lookup.test", signIn( assertion( KEYCLOAK, "kc-new", "g-new", "new@lookup.test" ), BROKER_OPTIONS ) );

        assertEquals( "g-new", ssoSubject( "new@lookup.test" ) );
        assertTrue( store.find( KEYCLOAK, "kc-new" ).isPresent() );
        assertEquals( "new@lookup.test", signIn( assertion( GOOGLE, "g-new", null, "new@lookup.test" ), DIRECT_OPTIONS ) );
    }

    @Test
    void aPasswordAccountOfTheSameNameIsNeverAdopted() throws Exception {
        account( "pw@lookup.test", null );

        assertRefused( assertion( KEYCLOAK, "kc-x", "g-x", "pw@lookup.test" ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );

        assertNull( ssoSubject( "pw@lookup.test" ) );
        assertTrue( store.find( KEYCLOAK, "kc-x" ).isEmpty() );
    }

    @Test
    void anAccountLinkedToAnotherPersonIsNeverAdopted() throws Exception {
        account( "ann@lookup.test", "g-ann" );

        assertRefused( assertion( KEYCLOAK, "kc-x", "g-x", "ann@lookup.test" ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
        assertRefused( assertion( KEYCLOAK, "kc-x", null, "ann@lookup.test" ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
    }

    /** The provider's own subject must not stand in for a missing link claim: the two are different kinds of id. */
    @Test
    void withALinkClaimConfiguredTheProvidersOwnSubjectMatchesNoOldAccount() throws Exception {
        account( "ann@lookup.test", "g-ann" );

        assertRefused( assertion( KEYCLOAK, "g-ann", null, "ann@lookup.test" ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
    }

    @Test
    void theLinkClaimIsIgnoredUnlessConfigured() throws Exception {
        account( "ann@lookup.test", "g-ann" );

        assertRefused( assertion( "https://hostile.example", "h-1", "g-ann", "ann@lookup.test" ), DIRECT_OPTIONS,
                SsoRefusal.ACCOUNT_EXISTS );
    }

    @Test
    void twoAccountsWithTheSameGoogleIdAreRefusedUnlessTheLoginNameSettlesIt() throws Exception {
        account( "one@lookup.test", "g-dup" );
        account( "two@lookup.test", "g-dup" );

        assertRefused( assertion( KEYCLOAK, "kc-dup", "g-dup", "three@lookup.test" ), BROKER_OPTIONS, SsoRefusal.AMBIGUOUS );
        assertEquals( "two@lookup.test", signIn( assertion( KEYCLOAK, "kc-dup", "g-dup", "two@lookup.test" ), BROKER_OPTIONS ) );
    }

    @Test
    void aLockedAccountIsRefusedOnEveryPath() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        lock( "ann@lookup.test" );
        final AssertionBuilder ann = assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" );

        assertRefused( ann, BROKER_OPTIONS, SsoRefusal.LOCKED );
        store.link( KEYCLOAK, "kc-ann", "ann@lookup.test", "g-ann" );
        assertRefused( ann, BROKER_OPTIONS, SsoRefusal.LOCKED );
    }

    private void lock( final String login ) throws Exception {
        final UserProfile p = db.findByLoginName( login );
        p.setLockExpiry( Date.from( Instant.now().plusSeconds( 86_400 ) ) );
        db.save( p );
    }

    /** SCIM changes or removes sso.subject to unlink a person; the stored identity must not outlive that. */
    @Test
    void anIdentityEndsWhenTheAccountIsUnlinked() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        final AssertionBuilder ann = assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" );
        signIn( ann, BROKER_OPTIONS );
        final UserProfile p = db.findByLoginName( "ann@lookup.test" );
        p.getAttributes().remove( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
        db.save( p );

        assertRefused( ann, BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
        assertTrue( store.find( KEYCLOAK, "kc-ann" ).isEmpty() );
    }

    @Test
    void aFailedIdentityLookupRefusesTheSignIn() throws Exception {
        final SsoIdentityStore broken = Mockito.mock( SsoIdentityStore.class );
        Mockito.when( broken.find( any(), any() ) ).thenThrow( new SQLException( "down" ) );
        engine.setManager( SsoIdentityStore.class, broken );

        assertRefused( assertion( KEYCLOAK, "kc-new", "g-new", "new@lookup.test" ), BROKER_OPTIONS, SsoRefusal.UNAVAILABLE );
    }

    @Test
    void aFailureToStoreTheIdentityDoesNotBlockASignInThatMatched() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        final SsoIdentityStore broken = Mockito.mock( SsoIdentityStore.class );
        Mockito.when( broken.find( any(), any() ) ).thenReturn( java.util.Optional.empty() );
        Mockito.when( broken.link( any(), any(), any(), any() ) ).thenThrow( new SQLException( "read only" ) );
        engine.setManager( SsoIdentityStore.class, broken );

        assertEquals( "ann@lookup.test", signIn( assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" ), BROKER_OPTIONS ) );
    }

    @Test
    void aSignInWithoutAnIssuerStoresNoIdentity() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        final AssertionBuilder noIssuer = assertion( null, "g-ann", null, "ann@lookup.test" );

        assertEquals( "ann@lookup.test", signIn( noIssuer, DIRECT_OPTIONS ) );
        assertFalse( store.find( "null", "g-ann" ).isPresent() );
    }

    /** The broker can end up with someone else's Google id on a known person (an address given to another owner). */
    @Test
    void aKnownIdentityThatNowCarriesAnotherGoogleIdNoLongerReachesTheAccount() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        signIn( assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" ), BROKER_OPTIONS );

        assertRefused( assertion( KEYCLOAK, "kc-ann", "g-bob", "ann@lookup.test" ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
        account( "bob@lookup.test", "g-bob" );
        assertEquals( "bob@lookup.test", signIn( assertion( KEYCLOAK, "kc-ann", "g-bob", "ann@lookup.test" ), BROKER_OPTIONS ) );
    }

    @Test
    void anAccountMadeWithoutAGoogleIdKeepsWorkingOnceTheBrokerSendsOne() throws Exception {
        assertEquals( "new@lookup.test", signIn( assertion( KEYCLOAK, "kc-new", null, "new@lookup.test" ), BROKER_OPTIONS ) );
        assertEquals( "new@lookup.test", signIn( assertion( KEYCLOAK, "kc-new", "g-new", "new@lookup.test" ), BROKER_OPTIONS ) );
    }

    /** Back at Google directly, {@code accountLinkClaim = sub} finds accounts whose address changed in the meantime. */
    @Test
    void afterGoingBackAnAccountMadeThroughTheBrokerIsFoundUnderAChangedAddress() throws Exception {
        signIn( assertion( KEYCLOAK, "kc-new", "g-new", "new@lookup.test" ), BROKER_OPTIONS );

        assertEquals( "new@lookup.test", signIn( assertion( GOOGLE, "g-new", null, "changed@lookup.test" ), Map.of(
                SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "email", SSOLoginModule.OPTION_LINK_CLAIM, "sub" ) ) );
    }

    @Test
    void aLinkClaimLeavesSamlSignInsAlone() throws Exception {
        final AssertionBuilder saml = AssertionBuilder.saml();
        saml.setId( "saml-1" );
        saml.addAttribute( "sub", "saml-1" );
        saml.addAttribute( "email", "saml@lookup.test" );

        assertEquals( "saml@lookup.test", signIn( saml, BROKER_OPTIONS ) );
        assertEquals( "saml@lookup.test", signIn( saml, BROKER_OPTIONS ), "and again" );
    }

    /** A deleted account's login is never handed out again; without a stored account there is nobody to sign in as. */
    @Test
    void aSignInWhoseAccountCannotBeCreatedIsRefused() throws Exception {
        account( "gone@lookup.test", "g-gone" );
        db.deleteByLoginName( "gone@lookup.test" );
        sql( "INSERT INTO deleted_logins ( login_name ) VALUES ( 'gone@lookup.test' ) ON CONFLICT DO NOTHING" );

        assertRefused( assertion( KEYCLOAK, "kc-gone", "g-gone", "gone@lookup.test" ), BROKER_OPTIONS, SsoRefusal.NOT_CREATED );
    }

    @Test
    void anAccountThatCannotBeReadRefusesTheSignInAndKeepsTheIdentity() throws Exception {
        account( "ann@lookup.test", "g-ann" );
        final AssertionBuilder ann = assertion( KEYCLOAK, "kc-ann", "g-ann", "ann@lookup.test" );
        signIn( ann, BROKER_OPTIONS );
        final UserDatabase broken = Mockito.mock( UserDatabase.class );
        Mockito.when( broken.findByLoginName( any() ) )
                .thenThrow( new com.wikantik.auth.NoSuchPrincipalException( "down", new SQLException( "down" ) ) );

        final SsoSignInRefused refused = assertThrows( SsoSignInRefused.class, () -> new SsoAccounts( engine, broken, store )
                .signIn( new SsoClaims( KEYCLOAK, "kc-ann", "g-ann", true, "ann@lookup.test" ), ann.build() ) );

        assertEquals( SsoRefusal.UNAVAILABLE, refused.refusal() );
        assertTrue( store.find( KEYCLOAK, "kc-ann" ).isPresent() );
    }

    // ---- staff, through a provider of their own

    private static final String INTERNAL = "https://auth.example/realms/internal";

    /** @param staffLinkClaim null: as it comes */
    private void withStaff( final String staffLinkClaim ) {
        final Properties sso = new Properties();
        sso.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        sso.setProperty( SSOConfig.PREFIX_CLAIM_MAPPING + "loginName", "email" );
        sso.setProperty( StaffRealm.PROP_ENABLED, "true" );
        sso.setProperty( StaffRealm.PROP_DISCOVERY_URI, INTERNAL + "/.well-known/openid-configuration" );
        sso.setProperty( StaffRealm.PROP_CLIENT_SECRET, "x" );
        if( staffLinkClaim != null ) {
            sso.setProperty( StaffRealm.PROP_LINK_CLAIM, staffLinkClaim );
        }
        SSOConfigHolder.setConfig( engine, new SSOConfig( sso, "http://localhost/sso/callback" ) );
    }

    /** Whatever the readers' provider calls that id, and whether or not it is a broker. */
    @Test
    void staffReachTheAccountTheyReadWith() throws Exception {
        withStaff( null );
        assertEquals( "eve@lookup.test", signIn( assertion( KEYCLOAK, "kc-eve", "g-eve", "eve@lookup.test" ), BROKER_OPTIONS ) );
        assertEquals( "eve@lookup.test", signIn( assertion( INTERNAL, "in-eve", "g-eve", "eve@work.lookup.test" ), BROKER_OPTIONS ) );
        assertEquals( "eve@lookup.test", signIn( assertion( INTERNAL, "in-eve", "g-eve", "eve@work.lookup.test" ), DIRECT_OPTIONS ) );
        assertEquals( "eve@lookup.test", signIn( assertion( KEYCLOAK, "kc-eve", "g-eve", "eve@lookup.test" ), BROKER_OPTIONS ) );

        assertEquals( "fay@lookup.test", signIn( assertion( GOOGLE, "g-fay", null, "fay@lookup.test" ), DIRECT_OPTIONS ) );
        assertEquals( "fay@lookup.test", signIn( assertion( INTERNAL, "in-fay", "g-fay", "fay@work.lookup.test" ), DIRECT_OPTIONS ) );
    }

    @Test
    void staffAreNeverJoinedByTheirAddress() throws Exception {
        withStaff( null );
        account( "password@lookup.test", null );
        account( "other@lookup.test", "g-other" );
        for( final String address : new String[] { "password@lookup.test", "other@lookup.test" } ) {
            assertRefused( assertion( INTERNAL, "in-x", null, address ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
            assertRefused( assertion( INTERNAL, "in-x", "g-x", address ), BROKER_OPTIONS, SsoRefusal.ACCOUNT_EXISTS );
        }
    }

    /** The two realms number their people on their own: the same number is not the same person. */
    @Test
    void theSameSubjectInTheOtherRealmIsSomebodyElse() throws Exception {
        withStaff( null );
        assertEquals( "one@lookup.test", signIn( assertion( KEYCLOAK, "same", "g-one", "one@lookup.test" ), BROKER_OPTIONS ) );
        assertEquals( "two@lookup.test", signIn( assertion( INTERNAL, "same", "g-two", "two@lookup.test" ), BROKER_OPTIONS ) );
        assertEquals( "one@lookup.test", signIn( assertion( KEYCLOAK, "same", "g-one", "one@lookup.test" ), BROKER_OPTIONS ) );
    }

    @Test
    void theClaimThatJoinsStaffIsASetting() throws Exception {
        withStaff( "employee" );
        account( "gil@lookup.test", "e-7" );
        final AssertionBuilder staff = assertion( INTERNAL, "in-gil", "g-gil", "gil@work.lookup.test" );
        staff.addAttribute( "employee", "e-7" );
        assertEquals( "gil@lookup.test", signIn( staff, BROKER_OPTIONS ) );
    }
}
