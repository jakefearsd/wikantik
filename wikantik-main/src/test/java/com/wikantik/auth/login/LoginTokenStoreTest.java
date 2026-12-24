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
package com.wikantik.auth.login;

import com.wikantik.auth.login.LoginTokenStore.Origin;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@RequiresPostgres
class LoginTokenStoreTest {

    private static final Instant NOW = Instant.parse( "2026-12-03T12:00:00Z" );
    private DataSource ds;
    private LoginTokenStore store;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "login_token", "deleted_logins" );
        store = new LoginTokenStore( ds );
    }

    @Test
    void issuedTokenResolvesToItsOwner() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW.plus( Duration.ofDays( 14 ) ) );
        assertEquals( Optional.of( "alice" ), store.ownerOf( "t1", NOW ) );
        assertEquals( Optional.empty(), store.ownerOf( "other", NOW ) );
    }

    @Test
    void aDeletedLoginOwnsNoToken() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW.plus( Duration.ofDays( 14 ) ) );
        store.issue( "t2", "bob", Origin.SSO, NOW.plus( Duration.ofDays( 14 ) ) );
        new com.wikantik.auth.user.DeletedLoginRepository( new com.wikantik.jdbc.Jdbc( ds ) ).record( "ALICE" );
        assertEquals( Optional.empty(), store.ownerOf( "t1", NOW ), "tombstones match case-insensitively" );
        assertEquals( Optional.of( "bob" ), store.ownerOf( "t2", NOW ) );
    }

    @Test
    void expiredRecordIsRefusedBeforeScrub() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW.minusSeconds( 1 ) );
        assertTrue( store.ownerOf( "t1", NOW ).isEmpty() );
    }

    @Test
    void recordExpiringExactlyNowIsRefused() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW );
        assertTrue( store.ownerOf( "t1", NOW ).isEmpty() );
    }

    @Test
    void onlyTheHashIsStored() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW.plusSeconds( 60 ) );
        try ( Connection c = ds.getConnection();
              Statement st = c.createStatement();
              ResultSet rs = st.executeQuery( "SELECT token_hash, login_name, origin FROM login_token" ) ) {
            assertTrue( rs.next() );
            final String hash = rs.getString( 1 );
            assertEquals( LoginTokenStore.hash( "t1" ), hash );
            assertEquals( 64, hash.length() );
            assertNotEquals( "t1", rs.getString( 2 ) );
            assertNotEquals( "t1", rs.getString( 3 ) );
            assertFalse( rs.next() );
        }
    }

    @Test
    void deleteRemovesOneToken() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW.plusSeconds( 60 ) );
        store.issue( "t2", "alice", Origin.PASSWORD, NOW.plusSeconds( 60 ) );
        store.delete( "t1" );
        assertTrue( store.ownerOf( "t1", NOW ).isEmpty() );
        assertTrue( store.ownerOf( "t2", NOW ).isPresent() );
    }

    @Test
    void deleteForRemovesEveryTokenOfThatLoginOnly() throws Exception {
        store.issue( "t1", "alice", Origin.PASSWORD, NOW.plusSeconds( 60 ) );
        store.issue( "t2", "alice", Origin.SSO, NOW.plusSeconds( 60 ) );
        store.issue( "t3", "bob", Origin.PASSWORD, NOW.plusSeconds( 60 ) );
        assertEquals( 2, store.deleteFor( "alice" ) );
        assertTrue( store.ownerOf( "t1", NOW ).isEmpty() );
        assertTrue( store.ownerOf( "t2", NOW ).isEmpty() );
        assertEquals( Optional.of( "bob" ), store.ownerOf( "t3", NOW ) );
    }

    @Test
    void scrubExpiredDeletesOnlyExpired() throws Exception {
        store.issue( "old1", "alice", Origin.PASSWORD, NOW.minusSeconds( 10 ) );
        store.issue( "old2", "bob", Origin.PASSWORD, NOW );
        store.issue( "live", "carol", Origin.PASSWORD, NOW.plusSeconds( 10 ) );
        assertEquals( 2, store.scrubExpired( NOW ) );
        assertEquals( Optional.of( "carol" ), store.ownerOf( "live", NOW ) );
    }

    @Test
    void insertIfAbsentDoesNotOverwrite() throws Exception {
        final Instant exp = NOW.plusSeconds( 60 );
        assertTrue( store.insertIfAbsent( "t1", "alice", Origin.PASSWORD, exp ) );
        assertFalse( store.insertIfAbsent( "t1", "mallory", Origin.SSO, exp ) );
        assertEquals( Optional.of( "alice" ), store.ownerOf( "t1", NOW ) );
    }

    @Test
    void originIsStoredLowercase() throws Exception {
        store.issue( "t1", "alice", Origin.SSO, NOW.plusSeconds( 60 ) );
        try ( Connection c = ds.getConnection();
              Statement st = c.createStatement();
              ResultSet rs = st.executeQuery( "SELECT origin FROM login_token" ) ) {
            assertTrue( rs.next() );
            assertEquals( "sso", rs.getString( 1 ) );
        }
    }

    @Test
    void hourlyScrubRunsOncePerHourPerStore() throws Exception {
        store.issue( "old", "alice", Origin.PASSWORD, NOW.minusSeconds( 1 ) );
        assertEquals( 1, store.scrubExpiredHourly( NOW ) );
        store.issue( "old2", "alice", Origin.PASSWORD, NOW.minusSeconds( 1 ) );
        assertEquals( 0, store.scrubExpiredHourly( NOW.plusSeconds( 60 ) ), "within the hour: skipped" );
        assertEquals( 1, store.scrubExpiredHourly( NOW.plus( Duration.ofMinutes( 61 ) ) ) );
    }

    @Test
    void aRecordSaysWhetherItCameFromSingleSignOn() throws Exception {
        final Instant later = Instant.now().plusSeconds( 60 );
        store.issue( "sso-token", "alice", LoginTokenStore.Origin.SSO, later );
        store.issue( "pw-token", "alice", LoginTokenStore.Origin.PASSWORD, later );

        assertTrue( store.isFromSso( "sso-token" ) );
        assertFalse( store.isFromSso( "pw-token" ) );
        assertFalse( store.isFromSso( "unknown" ) );
    }

    // ---- The provider session a record came from (V106) ----

    private static final String REALM = "https://auth.example/realms/accounts";
    private static final Instant LATER = NOW.plus( Duration.ofHours( 12 ) );

    private static ProviderSession from( final String issuer, final String sid, final String subject ) {
        return new ProviderSession( issuer, sid, subject, NOW );
    }

    private static SsoLogin login( final String issuer, final String sid, final String subject ) {
        return new SsoLogin( from( issuer, sid, subject ), "id." + sid + ".token" );
    }

    private void twoBrowsersOfAliceAndOthers() throws Exception {
        store.issue( "one", "alice", login( REALM, "s1", "alice-sub" ), LATER );
        store.issue( "two", "alice", login( REALM, "s2", "alice-sub" ), LATER );
        store.issue( "elsewhere", "alice", login( "https://other.example", "s1", "alice-sub" ), LATER );
        store.issue( "password", "alice", Origin.PASSWORD, LATER );
        store.issue( "before-v106", "alice", Origin.SSO, LATER );
    }

    private java.util.Set< String > left() throws Exception {
        final java.util.Set< String > left = new java.util.TreeSet<>();
        for( final String token : new String[] { "one", "two", "elsewhere", "password", "before-v106" } ) {
            if( store.ownerOf( token, NOW ).isPresent() ) {
                left.add( token );
            }
        }
        return left;
    }

    @Test
    void aRecordKnowsTheProviderSessionItCameFrom() throws Exception {
        final Instant before = Instant.now().minusSeconds( 5 );
        twoBrowsersOfAliceAndOthers();

        final ProviderSession one = store.ssoLoginOf( "one" ).orElseThrow().from();
        assertEquals( REALM, one.issuer() );
        assertEquals( "s1", one.sid() );
        assertEquals( "alice-sub", one.subject() );
        assertTrue( one.issuedAt().isAfter( before ), "the time the record was made" );
        assertTrue( store.isFromSso( "one" ) );
        assertEquals( Optional.of( "alice" ), store.ownerOf( "one", NOW ) );
        assertEquals( Optional.empty(), store.ssoLoginOf( "password" ) );
        assertEquals( Optional.empty(), store.ssoLoginOf( "before-v106" ) );
        assertEquals( Optional.empty(), store.ssoLoginOf( "unknown" ) );
    }

    /** V107: without the token the provider asks a person whose session was restored whether they mean to sign out. */
    @Test
    void aRecordKeepsTheIdTokenForTheSignOut() throws Exception {
        twoBrowsersOfAliceAndOthers();
        assertEquals( "id.s1.token", store.ssoLoginOf( "one" ).orElseThrow().idToken() );
        assertEquals( "id.s2.token", store.ssoLoginOf( "two" ).orElseThrow().idToken() );

        try( Connection c = ds.getConnection(); Statement st = c.createStatement() ) {
            st.executeUpdate( "UPDATE login_token SET sso_id_token = NULL" ); // what 2.11.1 leaves behind
        }
        final SsoLogin before = store.ssoLoginOf( "one" ).orElseThrow();
        assertNull( before.idToken() );
        assertEquals( "s1", before.from().sid() );
    }

    @Test
    void anSsoLoginNeverShowsItsTokenInALog() {
        assertFalse( login( REALM, "s1", "alice-sub" ).toString().contains( "id.s1.token" ) );
    }

    @Test
    void aProviderWithoutSessionIdsStoresNone() throws Exception {
        store.issue( "one", "alice", login( REALM, null, "alice-sub" ), LATER );
        assertNull( store.ssoLoginOf( "one" ).orElseThrow().from().sid() );
    }

    @Test
    void endingOneProviderSessionDeletesOnlyItsRecords() throws Exception {
        twoBrowsersOfAliceAndOthers();
        assertEquals( 1, store.deleteFor( from( REALM, "s1", "alice-sub" ) ) );
        assertEquals( java.util.Set.of( "two", "elsewhere", "password", "before-v106" ), left() );
    }

    @Test
    void endingAPersonsSessionsDeletesAllOfThatProvidersRecords() throws Exception {
        twoBrowsersOfAliceAndOthers();
        assertEquals( 2, store.deleteFor( from( REALM, null, "alice-sub" ) ) );
        assertEquals( java.util.Set.of( "elsewhere", "password", "before-v106" ), left() );
    }
}
