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

import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The {@code sso_identity} rows: one owner per issuer and subject, following the account through rename and deletion. */
@RequiresPostgres
class SsoIdentityStoreTest {

    private static final String ISSUER = "https://auth.example/realms/accounts";

    private DataSource ds;
    private SsoIdentityStore store;

    @BeforeEach
    void setUp() throws Exception {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "sso_identity" );
        store = new SsoIdentityStore( ds );
        user( "INSERT INTO users ( login_name ) VALUES ( ? ) ON CONFLICT DO NOTHING", "idstore-ann" );
        user( "INSERT INTO users ( login_name ) VALUES ( ? ) ON CONFLICT DO NOTHING", "idstore-bob" );
    }

    @AfterEach
    void removeUsers() throws Exception {
        user( "DELETE FROM users WHERE login_name LIKE ?", "idstore-%" );
    }

    private void user( final String sql, final String login ) throws SQLException {
        try( Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement( sql ) ) {
            ps.setString( 1, login );
            ps.executeUpdate();
        }
    }

    @Test
    void aStoredIdentityIsFoundByIssuerAndSubjectTogether() throws Exception {
        assertTrue( store.link( ISSUER, "s1", "idstore-ann", "google-1" ) );

        assertEquals( Optional.of( new SsoIdentityStore.Link( "idstore-ann", "google-1" ) ), store.find( ISSUER, "s1" ) );
        assertTrue( store.find( ISSUER, "s2" ).isEmpty() );
        assertTrue( store.find( "https://other.example", "s1" ).isEmpty() );
    }

    @Test
    void theFirstOwnerOfAnIdentityKeepsIt() throws Exception {
        assertTrue( store.link( ISSUER, "s1", "idstore-ann", "google-1" ) );
        org.junit.jupiter.api.Assertions.assertFalse( store.link( ISSUER, "s1", "idstore-bob", "google-2" ) );

        assertEquals( "idstore-ann", store.find( ISSUER, "s1" ).orElseThrow().loginName() );
    }

    @Test
    void anIdentityFollowsARenameAndGoesWithADeletedAccount() throws Exception {
        store.link( ISSUER, "s1", "idstore-ann", "google-1" );

        user( "UPDATE users SET login_name = ? WHERE login_name = 'idstore-ann'", "idstore-anna" );
        assertEquals( "idstore-anna", store.find( ISSUER, "s1" ).orElseThrow().loginName() );

        user( "DELETE FROM users WHERE login_name = ?", "idstore-anna" );
        assertTrue( store.find( ISSUER, "s1" ).isEmpty() );
    }

    @Test
    void unlinkRemovesOnlyThatIdentity() throws Exception {
        store.link( ISSUER, "s1", "idstore-ann", "google-1" );
        store.link( ISSUER, "s2", "idstore-ann", "google-1" );

        store.unlink( ISSUER, "s1" );

        assertTrue( store.find( ISSUER, "s1" ).isEmpty() );
        assertTrue( store.find( ISSUER, "s2" ).isPresent() );
    }

    @Test
    void anIdentityNeedsAnAccount() {
        assertThrows( SQLException.class, () -> store.link( ISSUER, "s1", "idstore-nobody", "google-1" ) );
    }
}
