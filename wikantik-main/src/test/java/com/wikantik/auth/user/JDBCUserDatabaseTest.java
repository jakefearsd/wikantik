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
package com.wikantik.auth.user;

import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.TestJNDIContext;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.Users;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.util.CryptoUtil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.io.PrintWriter;
import java.io.Serializable;
import java.security.Principal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;

/**
 *
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
public class JDBCUserDatabaseTest {
    private DataSource m_ds;

    private JDBCUserDatabase m_db;

    /** A JDBCUserDatabase backed by a connection-counting DataSource, used by the caching tests. */
    private JDBCUserDatabase m_countingDb;

    private CountingDataSource m_countingDs;

    private static final String COUNTING_DATASOURCE = "jdbc/CountingDatabase";

    private static final String TEST_ATTRIBUTES = "rO0ABXNyABFqYXZhLnV0aWwuSGFzaE1hcAUH2sHDFmDRAwACRgAKbG9hZEZhY3RvckkACXRocmVzaG9sZHhwP0AAAAAAAAx3CAAAABAAAAACdAAKYXR0cmlidXRlMXQAEXNvbWUgcmFuZG9tIHZhbHVldAAKYXR0cmlidXRlMnQADWFub3RoZXIgdmFsdWV4";

    // {SHA-256} (salted SHA-256) of janne's / "user"'s (== Users.ALICE_PASS) test password —
    // {SHA} (unsalted SHA-1) is no longer a supported hash format.
    private static final String INSERT_JANNE = "INSERT INTO users (" +
            "uid,email,full_name,login_name,password,wiki_name,created,attributes) VALUES (" +
            "'-7739839977499061014'," + "'janne@ecyrd.com'," + "'Janne Jalkanen'," + "'janne'," +
            "'{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg=='," +
            "'JanneJalkanen'," +
            "'" + new Timestamp( new Timestamp( System.currentTimeMillis() ).getTime() ) + "'," +
            "'" + TEST_ATTRIBUTES + "'" + ");";

    private static final String INSERT_USER = "INSERT INTO users (" +
            "uid,email,login_name,password,created) VALUES (" +
            "'-8629747547991531672'," + "'wikantik.tests@mailinator.com'," + "'user'," +
            "'{SHA-256}oh3QYZxKrfdUDZJoLExwa5kWG2WlqVWX0X7vKIucZyVtlgLJPZYQKA=='," +
            "'" + new Timestamp( new Timestamp( System.currentTimeMillis() ).getTime() ) + "'" + ");";

    @BeforeAll
    void startDatabase() throws Exception {
        m_ds = PostgresTestDb.createDataSource();
        // Set up the mock JNDI initial context
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch( final NameAlreadyBoundException e ) {
            // ignore
        }
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, m_ds );

        m_db = new JDBCUserDatabase();
        m_db.initialize( null, new Properties() );

        // A second DB instance backed by a connection-counting DataSource, used by the caching tests.
        m_countingDs = new CountingDataSource( m_ds );
        try {
            ctx.bind( COUNTING_DATASOURCE, m_countingDs );
        } catch( final NameAlreadyBoundException e ) {
            // ignore
        }
        final Properties countingProps = new Properties();
        countingProps.setProperty( AbstractJDBCDatabase.PROP_DATASOURCE, COUNTING_DATASOURCE );
        m_countingDb = new JDBCUserDatabase();
        m_countingDb.initialize( null, countingProps );
    }

    @BeforeEach
    public void setUp() throws Exception {
        try( final Connection conn = m_ds.getConnection();
             final Statement stmt = conn.createStatement() ) {
            stmt.executeUpdate( "DELETE FROM users;" );
            stmt.executeUpdate( "DELETE FROM deleted_logins;" );
            stmt.executeUpdate( INSERT_JANNE );
            stmt.executeUpdate( INSERT_USER );
        } catch( final SQLException e ) {
            Assertions.fail( "Looks like your database could not be connected to - " +
                             "please make sure that you have started your database, exception: " + e.getMessage() );
        }
    }

    @AfterAll
    void stopDatabase() {
        TestJNDIContext.reset();
        // Container is managed by PostgresTestDb singleton
    }

    @Test
    public void testDeleteByLoginName() throws WikiSecurityException {
        // First, count the number of users in the db now.
        final int oldUserCount = m_db.getWikiNames().length;

        // Create a new user with random name
        final String loginName = "TestUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "wikantik.tests@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "FullName" + loginName );
        profile.setPassword( Users.ALICE_PASS );
        m_db.save( profile );

        // Make sure the profile saved successfully
        profile = m_db.findByLoginName( loginName );
        Assertions.assertEquals( loginName, profile.getLoginName() );
        Assertions.assertEquals( oldUserCount + 1, m_db.getWikiNames().length );

        // Now delete the profile; should be back to old count
        m_db.deleteByLoginName( loginName );
        Assertions.assertEquals( oldUserCount, m_db.getWikiNames().length );
    }

    @Test
    public void testAttributes() throws Exception {
        UserProfile profile = m_db.findByEmail( "janne@ecyrd.com" );

        Map< String, Serializable > attributes = profile.getAttributes();
        Assertions.assertEquals( 2, attributes.size() );
        Assertions.assertTrue( attributes.containsKey( "attribute1" ) );
        Assertions.assertTrue( attributes.containsKey( "attribute2" ) );
        Assertions.assertEquals( "some random value", attributes.get( "attribute1" ) );
        Assertions.assertEquals( "another value", attributes.get( "attribute2" ) );

        // Change attribute 1, and add another one
        attributes.put( "attribute1", "replacement value" );
        attributes.put( "attribute the third", "some value" );
        m_db.save( profile );

        // Retrieve the profile again and make sure our values got saved
        profile = m_db.findByEmail( "janne@ecyrd.com" );
        attributes = profile.getAttributes();
        Assertions.assertEquals( 3, attributes.size() );
        Assertions.assertTrue( attributes.containsKey( "attribute1" ) );
        Assertions.assertTrue( attributes.containsKey( "attribute2" ) );
        Assertions.assertTrue( attributes.containsKey( "attribute the third" ) );
        Assertions.assertEquals( "replacement value", attributes.get( "attribute1" ) );
        Assertions.assertEquals( "another value", attributes.get( "attribute2" ) );
        Assertions.assertEquals( "some value", attributes.get( "attribute the third" ) );

        // Restore the original attributes and re-save
        attributes.put( "attribute1", "some random value" );
        attributes.remove( "attribute the third" );
        m_db.save( profile );
    }

    @Test
    public void testFindByEmail() {
        try {
            final UserProfile profile = m_db.findByEmail( "janne@ecyrd.com" );
            Assertions.assertEquals( "-7739839977499061014", profile.getUid() );
            Assertions.assertEquals( "janne", profile.getLoginName() );
            Assertions.assertEquals( "Janne Jalkanen", profile.getFullname() );
            Assertions.assertEquals( "JanneJalkanen", profile.getWikiName() );
            Assertions.assertEquals( "{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg==", profile.getPassword() );
            Assertions.assertEquals( "janne@ecyrd.com", profile.getEmail() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNull( profile.getLastModified() );
        } catch( final NoSuchPrincipalException e ) {
            Assertions.fail();
        }
        try {
            m_db.findByEmail( "foo@bar.org" );
            // We should never get here
            Assertions.fail();
        } catch( final NoSuchPrincipalException e ) {
            Assertions.assertTrue( true );
        }
    }

    @Test
    public void testFindByFullName() {
        try {
            final UserProfile profile = m_db.findByFullName( "Janne Jalkanen" );
            Assertions.assertEquals( "-7739839977499061014", profile.getUid() );
            Assertions.assertEquals( "janne", profile.getLoginName() );
            Assertions.assertEquals( "Janne Jalkanen", profile.getFullname() );
            Assertions.assertEquals( "JanneJalkanen", profile.getWikiName() );
            Assertions.assertEquals( "{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg==", profile.getPassword() );
            Assertions.assertEquals( "janne@ecyrd.com", profile.getEmail() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNull( profile.getLastModified() );
        } catch( final NoSuchPrincipalException e ) {
            Assertions.fail();
        }
        try {
            m_db.findByEmail( "foo@bar.org" );
            // We should never get here
            Assertions.fail();
        } catch( final NoSuchPrincipalException e ) {
            Assertions.assertTrue( true );
        }
    }

    @Test
    public void testIsFullNameTakenIgnoreCase() throws Exception {
        // janne ("Janne Jalkanen") is seeded in setUp; "user" has no full name.
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "Janne Jalkanen", null ) );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "janne jalkanen", null ), "case-insensitive" );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "  JANNE JALKANEN  ", null ), "surrounding whitespace is trimmed" );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "Janne Jalkanen", "user" ), "held by a different account" );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "Janne Jalkanen", "janne" ),
                "an account's own name is not a clash with itself" );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "Nobody Atall", null ) );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "   ", null ), "blank is never 'taken'" );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( null, null ) );
    }

    @Test
    public void testIsLoginNameTakenIgnoreCase() throws Exception {
        // logins "janne" and "user" are seeded in setUp
        Assertions.assertTrue( m_db.isLoginNameTakenIgnoreCase( "janne", null ) );
        Assertions.assertTrue( m_db.isLoginNameTakenIgnoreCase( "JANNE", null ), "case-insensitive" );
        Assertions.assertTrue( m_db.isLoginNameTakenIgnoreCase( "  Janne ", "user" ), "trimmed; held by a different account" );
        Assertions.assertFalse( m_db.isLoginNameTakenIgnoreCase( "JANNE", "janne" ), "an account's own login is not a clash" );
        Assertions.assertFalse( m_db.isLoginNameTakenIgnoreCase( "nobody", null ) );
        Assertions.assertFalse( m_db.isLoginNameTakenIgnoreCase( "  ", null ) );
        Assertions.assertFalse( m_db.isLoginNameTakenIgnoreCase( null, null ) );
    }

    @Test
    public void testAccountSummariesReportTheStoredUidAndNullWhenTheColumnIsNull() throws Exception {
        try ( final Connection conn = m_ds.getConnection(); final Statement stmt = conn.createStatement() ) {
            stmt.executeUpdate( "INSERT INTO users (email,login_name,password,created,full_name,wiki_name) VALUES ("
                    + "'nouid@mailinator.com','nouid-user','{SHA-256}x','" + new Timestamp( System.currentTimeMillis() )
                    + "','No Uid User','NoUidUser')" );
        }
        final java.util.Map< String, com.wikantik.auth.user.AccountSummary > byLogin = new java.util.HashMap<>();
        for ( final com.wikantik.auth.user.AccountSummary a : m_db.accountSummaries() ) {
            byLogin.put( a.login(), a );
        }
        Assertions.assertEquals( "-7739839977499061014", byLogin.get( "janne" ).uid() );
        Assertions.assertEquals( "Janne Jalkanen", byLogin.get( "janne" ).fullName() );
        Assertions.assertNull( byLogin.get( "nouid-user" ).uid(), "a NULL uid is reported as null, never an invented one" );
        Assertions.assertNotNull( m_db.findByLoginName( "nouid-user" ).getUid(),
                "documents why accountSummaries exists: findByLoginName invents a uid for such a row" );
    }

    @Test
    public void testIsFullNameTakenIgnoreCaseSeesADuplicateOwnedByAnotherAccountOnly() throws Exception {
        final UserProfile twin = m_db.newProfile();
        twin.setLoginName( "janne-twin" );
        twin.setFullname( "Janne Jalkanen 2" );
        twin.setPassword( Users.ALICE_PASS );
        m_db.save( twin );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "janne jalkanen 2", "janne" ) );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "janne jalkanen 2", "janne-twin" ) );
    }

    @Test
    public void testIsFullNameTakenIgnoreCaseComparesTheNormalisedFormOfBothSides() throws Exception {
        // Stored with a full-width letter, no-break spaces, a run of spaces and a tab: the stored side is normalised too.
        final UserProfile messy = m_db.newProfile();
        messy.setLoginName( "messy" );
        messy.setFullname( "  \uff2dessy\u00a0\u00a0 Name\t " );
        messy.setPassword( Users.ALICE_PASS );
        m_db.save( messy );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "messy name", null ), "NFKC + whitespace runs + case" );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "MESSY\u00a0NAME", null ), "a no-break space is a space" );
        Assertions.assertTrue( m_db.isFullNameTakenIgnoreCase( "\uff2d\uff25\uff33\uff33\uff39 name", null ), "full-width query" );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "messy name", "messy" ), "own name is not a clash" );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "messyname", null ), "a removed space is a different name" );
    }

    @Test
    public void testIsFullNameTakenIgnoreCaseNeverMatchesAnEmptyKey() throws Exception {
        // Rows whose stored name normalises to nothing (empty, or only no-break spaces) must not "hold" a blank query.
        final UserProfile empty = m_db.newProfile();
        empty.setLoginName( "emptyname" );
        empty.setFullname( "" );
        empty.setPassword( Users.ALICE_PASS );
        m_db.save( empty );
        final UserProfile padded = m_db.newProfile();
        padded.setLoginName( "paddedname" );
        padded.setFullname( "\u00a0\u00a0" );
        padded.setPassword( Users.ALICE_PASS );
        m_db.save( padded );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "\u00a0\u00a0", null ), "NBSP-only is an empty key" );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "\u2007\u2007", "janne" ) );
        Assertions.assertFalse( m_db.isFullNameTakenIgnoreCase( "", null ) );
    }

    @Test
    public void testFindByUid() {
        try {
            final UserProfile profile = m_db.findByUid( "-7739839977499061014" );
            Assertions.assertEquals( "-7739839977499061014", profile.getUid() );
            Assertions.assertEquals( "janne", profile.getLoginName() );
            Assertions.assertEquals( "Janne Jalkanen", profile.getFullname() );
            Assertions.assertEquals( "JanneJalkanen", profile.getWikiName() );
            Assertions.assertEquals( "{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg==", profile.getPassword() );
            Assertions.assertEquals( "janne@ecyrd.com", profile.getEmail() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNull( profile.getLastModified() );
        } catch( final NoSuchPrincipalException e ) {
            Assertions.fail();
        }
        try {
            m_db.findByEmail( "foo@bar.org" );
            // We should never get here
            Assertions.fail();
        } catch( final NoSuchPrincipalException e ) {
            Assertions.assertTrue( true );
        }
    }

    @Test
    public void testFindByWikiName() {
        try {
            final UserProfile profile = m_db.findByWikiName( "JanneJalkanen" );
            Assertions.assertEquals( "-7739839977499061014", profile.getUid() );
            Assertions.assertEquals( "janne", profile.getLoginName() );
            Assertions.assertEquals( "Janne Jalkanen", profile.getFullname() );
            Assertions.assertEquals( "JanneJalkanen", profile.getWikiName() );
            Assertions.assertEquals( "{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg==", profile.getPassword() );
            Assertions.assertEquals( "janne@ecyrd.com", profile.getEmail() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNull( profile.getLastModified() );
        } catch( final NoSuchPrincipalException e ) {
            Assertions.fail();
        }
        try {
            m_db.findByEmail( "foo" );
            // We should never get here
            Assertions.fail();
        } catch( final NoSuchPrincipalException e ) {
            Assertions.assertTrue( true );
        }
    }

    @Test
    public void testFindByLoginName() {
        try {
            final UserProfile profile = m_db.findByLoginName( "janne" );
            Assertions.assertEquals( "-7739839977499061014", profile.getUid() );
            Assertions.assertEquals( "janne", profile.getLoginName() );
            Assertions.assertEquals( "Janne Jalkanen", profile.getFullname() );
            Assertions.assertEquals( "JanneJalkanen", profile.getWikiName() );
            Assertions.assertEquals( "{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg==", profile.getPassword() );
            Assertions.assertEquals( "janne@ecyrd.com", profile.getEmail() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNull( profile.getLastModified() );
        } catch( final NoSuchPrincipalException e ) {
            Assertions.fail();
        }
        try {
            m_db.findByEmail( "FooBar" );
            // We should never get here
            Assertions.fail();
        } catch( final NoSuchPrincipalException e ) {
            Assertions.assertTrue( true );
        }
    }

    @Test
    public void testCountLockedUsersNoneLocked() throws WikiSecurityException {
        // The default fixture (janne + user) has no lock_expiry set on anyone.
        Assertions.assertEquals( 0L, m_db.countLockedUsers() );
    }

    @Test
    public void testCountLockedUsersCountsOnlyFutureExpiry() throws Exception {
        // Lock janne with a future expiry (counts) and 'user' with a past expiry (does not count).
        try( final Connection conn = m_ds.getConnection();
             final Statement stmt = conn.createStatement() ) {
            stmt.executeUpdate( "UPDATE users SET lock_expiry = CURRENT_TIMESTAMP + INTERVAL '1 hour' WHERE login_name = 'janne';" );
            stmt.executeUpdate( "UPDATE users SET lock_expiry = CURRENT_TIMESTAMP - INTERVAL '1 hour' WHERE login_name = 'user';" );
        }

        Assertions.assertEquals( 1L, m_db.countLockedUsers(),
            "only the user with a future lock_expiry should be counted" );
    }

    @Test
    public void testGetWikiName() throws WikiSecurityException {
        final Principal[] principals = m_db.getWikiNames();
        Assertions.assertEquals( 1, principals.length );
    }

    @Test
    void findAllProfilesMatchesPerNameLookups() throws Exception {
        final Set< String > viaBulk = m_db.findAllProfiles().stream()
            .map( UserProfile::getLoginName ).collect( Collectors.toSet() );
        final Set< String > viaLoop = new HashSet<>();
        for ( final Principal p : m_db.getWikiNames() ) {
            viaLoop.add( m_db.findByWikiName( p.getName() ).getLoginName() );
        }
        Assertions.assertEquals( viaLoop, viaBulk );
        Assertions.assertFalse( viaBulk.isEmpty(), "fixture must contain seeded users" );
    }

    @Test
    public void testRename() throws Exception {
        // Try renaming a non-existent profile; it should Assertions.fail
        try {
            m_db.rename( "nonexistentname", "renameduser" );
            Assertions.fail( "Should not have allowed rename..." );
        } catch( final NoSuchPrincipalException e ) {
            // Cool; that's what we expect
        }

        // Create new user & verify it saved ok
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "renamed@mailinator.com" );
        profile.setFullname( "Renamed User" );
        profile.setLoginName( "olduser" );
        profile.setPassword( Users.ALICE_PASS );
        m_db.save( profile );
        profile = m_db.findByLoginName( "olduser" );
        Assertions.assertNotNull( profile );

        // Try renaming to a login name that's already taken; it should Assertions.fail
        try {
            m_db.rename( "olduser", "janne" );
            Assertions.fail( "Should not have allowed rename..." );
        } catch( final DuplicateUserException e ) {
            // Cool; that's what we expect
        }

        // Now, rename it to an unused name
        m_db.rename( "olduser", "renameduser" );

        // The old user shouldn't be found
        try {
            m_db.findByLoginName( "olduser" );
            Assertions.fail( "Old user was found, but it shouldn't have been." );
        } catch( final NoSuchPrincipalException e ) {
            // Cool, it's gone
        }

        // The new profile should be found, and its properties should match the old ones
        profile = m_db.findByLoginName( "renameduser" );
        Assertions.assertEquals( "renamed@mailinator.com", profile.getEmail() );
        Assertions.assertEquals( "Renamed User", profile.getFullname() );
        Assertions.assertEquals( "renameduser", profile.getLoginName() );
        Assertions.assertTrue( CryptoUtil.verifySaltedPassword( Users.ALICE_PASS.getBytes(), profile.getPassword() ) );

        // Delete the user
        m_db.deleteByLoginName( "renameduser" );
    }

    @Test
    public void testSave() throws Exception {
        try {
            // Overwrite existing user
            UserProfile profile = m_db.newProfile();
            profile.setEmail( "wikantik.tests@mailinator.com" );
            profile.setFullname( "Test User" );
            profile.setLoginName( "user" );
            profile.setPassword( Users.ALICE_PASS );
            m_db.save( profile );
            profile = m_db.findByEmail( "wikantik.tests@mailinator.com" );
            Assertions.assertEquals( "wikantik.tests@mailinator.com", profile.getEmail() );
            Assertions.assertEquals( "Test User", profile.getFullname() );
            Assertions.assertEquals( "user", profile.getLoginName() );
            Assertions.assertTrue( CryptoUtil.verifySaltedPassword( Users.ALICE_PASS.getBytes(), profile.getPassword() ) );
            Assertions.assertEquals( "TestUser", profile.getWikiName() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNotNull( profile.getLastModified() );
            Assertions.assertNotSame( profile.getCreated(), profile.getLastModified() );

            // Create new user
            profile = m_db.newProfile();
            profile.setEmail( "wikantik.tests2@mailinator.com" );
            profile.setFullname( "Test User 2" );
            profile.setLoginName( "user2" );
            profile.setPassword( Users.ALICE_PASS );
            m_db.save( profile );
            profile = m_db.findByEmail( "wikantik.tests2@mailinator.com" );
            Assertions.assertEquals( "wikantik.tests2@mailinator.com", profile.getEmail() );
            Assertions.assertEquals( "Test User 2", profile.getFullname() );
            Assertions.assertEquals( "user2", profile.getLoginName() );
            Assertions.assertTrue( CryptoUtil.verifySaltedPassword( Users.ALICE_PASS.getBytes(), profile.getPassword() ) );
            Assertions.assertEquals( "TestUser2", profile.getWikiName() );
            Assertions.assertNotNull( profile.getCreated() );
            Assertions.assertNotNull( profile.getLastModified() );
            Assertions.assertEquals( profile.getCreated(), profile.getLastModified() );

            // Make sure we can find it by uid
            final String uid = profile.getUid();
            Assertions.assertNotNull( m_db.findByUid( uid ) );

        } catch( final WikiSecurityException e ) {
            Assertions.fail();
        }
    }

    @Test
    public void testValidatePassword() {
        Assertions.assertFalse( m_db.validatePassword( "janne", "test" ) );
        Assertions.assertTrue( m_db.validatePassword( "janne", Users.JANNE_PASS ) );
        Assertions.assertTrue( m_db.validatePassword( "user", Users.ALICE_PASS ) );
    }

    // ========== Edge Case Tests for Improved Coverage ==========

    @Test
    public void testDeleteNonExistentUser() {
        // Attempting to delete a user that doesn't exist should throw NoSuchPrincipalException
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.deleteByLoginName( "nonexistentuser" );
        });
    }

    @Test
    public void testFindByLoginNameNotFound() {
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.findByLoginName( "nonexistentuser" );
        });
    }

    @Test
    public void testFindByEmailNotFound() {
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.findByEmail( "nonexistent@example.com" );
        });
    }

    @Test
    public void testFindByFullNameNotFound() {
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.findByFullName( "Nonexistent User" );
        });
    }

    @Test
    public void testFindByWikiNameNotFound() {
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.findByWikiName( "NonexistentWikiName" );
        });
    }

    @Test
    public void testFindByUidNotFound() {
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.findByUid( "999999999" );
        });
    }

    @Test
    public void testSaveUserWithLockExpiry() throws WikiSecurityException {
        // Create a user first (lock expiry is only saved in UPDATE, not INSERT)
        final String loginName = "LockedUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "locked@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Locked User" );
        profile.setPassword( Users.ALICE_PASS );
        m_db.save( profile );

        // Now update with a lock expiry date (this tests the UPDATE path with lockExpiry)
        // This covers the non-null lockExpiry branch in save()
        profile = m_db.findByLoginName( loginName );
        profile.setLockExpiry( new java.util.Date( System.currentTimeMillis() + 3600000 ) ); // Lock for 1 hour
        m_db.save( profile );

        // Verify the user still exists and can be retrieved (even if lock expiry
        // isn't properly persisted in the test container)
        profile = m_db.findByLoginName( loginName );
        Assertions.assertEquals( loginName, profile.getLoginName() );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testLockExpiryKeepsTimeOfDay() throws WikiSecurityException {
        final String loginName = "LockTod" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "locktod@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Lock Tod " + System.currentTimeMillis() );
        profile.setPassword( Users.ALICE_PASS );
        m_db.save( profile );

        // A lock that ends later today (but not at midnight): the column is TIMESTAMP, so the time of day must survive.
        final long expiry = ( System.currentTimeMillis() + 3_600_000L ) / 1000L * 1000L;
        profile = m_db.findByLoginName( loginName );
        profile.setLockExpiry( new java.util.Date( expiry ) );
        m_db.save( profile );
        try {
            assertEquals( expiry, m_db.findByLoginName( loginName ).getLockExpiry().getTime() );
            // a later save of the locked profile must not truncate it again
            m_db.save( m_db.findByLoginName( loginName ) );
            assertEquals( expiry, m_db.findByLoginName( loginName ).getLockExpiry().getTime() );

            // the year-9999 "indefinite" sentinel of UserLifecycleService still fits the column
            final java.util.Calendar c = java.util.Calendar.getInstance();
            c.clear();
            c.set( 9999, java.util.Calendar.DECEMBER, 31, 23, 59, 59 );
            profile = m_db.findByLoginName( loginName );
            profile.setLockExpiry( c.getTime() );
            m_db.save( profile );
            assertEquals( c.getTimeInMillis(), m_db.findByLoginName( loginName ).getLockExpiry().getTime() );
        } finally {
            m_db.deleteByLoginName( loginName );
        }
    }

    @Test
    public void testSaveUserWithEmptyPassword() throws WikiSecurityException {
        // Create a user and then update with empty password (should keep existing)
        final String loginName = "EmptyPassUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "emptypass@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Empty Password User" );
        profile.setPassword( "originalpassword" );
        m_db.save( profile );

        // Update with empty password - should retain original
        profile = m_db.findByLoginName( loginName );
        profile.setPassword( "" );
        m_db.save( profile );

        // Verify original password still works
        Assertions.assertTrue( m_db.validatePassword( loginName, "originalpassword" ) );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testSaveUserWithNullPassword() throws WikiSecurityException {
        // Create a user and then update with null password (should keep existing)
        final String loginName = "NullPassUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "nullpass@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Null Password User" );
        profile.setPassword( "originalpassword" );
        m_db.save( profile );

        // Update with null password - should retain original
        profile = m_db.findByLoginName( loginName );
        profile.setPassword( null );
        m_db.save( profile );

        // Verify original password still works
        Assertions.assertTrue( m_db.validatePassword( loginName, "originalpassword" ) );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testUpdateExistingUserPassword() throws WikiSecurityException {
        // Create a user
        final String loginName = "UpdatePassUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "updatepass@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Update Password User" );
        profile.setPassword( "password1" );
        m_db.save( profile );

        // Update the password
        profile = m_db.findByLoginName( loginName );
        profile.setPassword( "newpassword" );
        m_db.save( profile );

        // Verify new password works
        Assertions.assertTrue( m_db.validatePassword( loginName, "newpassword" ) );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testRenameNonExistentUser() {
        // Attempting to rename a user that doesn't exist should throw NoSuchPrincipalException
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> {
            m_db.rename( "nonexistentuser", "newname" );
        });
    }

    @Test
    public void testRenameToExistingLoginName() throws WikiSecurityException {
        // Create a second user
        final String loginName = "RenameUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "rename@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Rename User" );
        profile.setPassword( Users.ALICE_PASS );
        m_db.save( profile );

        // Attempting to rename to existing "janne" login name should throw DuplicateUserException
        Assertions.assertThrows( DuplicateUserException.class, () -> {
            m_db.rename( loginName, "janne" );
        });

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testSaveAndUpdateAttributes() throws WikiSecurityException {
        // Create a user with attributes
        final String loginName = "AttrUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "attr@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Attribute User" );
        profile.setPassword( Users.ALICE_PASS );
        profile.getAttributes().put( "testAttr", "testValue" );
        m_db.save( profile );

        // Retrieve and verify
        profile = m_db.findByLoginName( loginName );
        Assertions.assertEquals( "testValue", profile.getAttributes().get( "testAttr" ) );

        // Update attributes
        profile.getAttributes().put( "testAttr", "newValue" );
        profile.getAttributes().put( "anotherAttr", "anotherValue" );
        m_db.save( profile );

        // Retrieve and verify updated attributes
        profile = m_db.findByLoginName( loginName );
        Assertions.assertEquals( "newValue", profile.getAttributes().get( "testAttr" ) );
        Assertions.assertEquals( "anotherValue", profile.getAttributes().get( "anotherAttr" ) );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testSaveWithEmptyAttributes() throws WikiSecurityException {
        // Create a user without any custom attributes
        final String loginName = "NoAttrUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "noattr@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "No Attribute User" );
        profile.setPassword( Users.ALICE_PASS );
        // Don't add any attributes
        m_db.save( profile );

        // Retrieve and verify
        profile = m_db.findByLoginName( loginName );
        Assertions.assertTrue( profile.getAttributes().isEmpty() );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testSaveAndRetrieveBio() throws WikiSecurityException {
        final String loginName = "BioUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "bio@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Bio User" );
        profile.setPassword( Users.ALICE_PASS );
        profile.setBio( "I love editing wikis." );
        m_db.save( profile );

        // Retrieve and verify bio was persisted
        profile = m_db.findByLoginName( loginName );
        assertEquals( "I love editing wikis.", profile.getBio() );

        // Update bio
        profile.setBio( "Updated bio text." );
        m_db.save( profile );

        profile = m_db.findByLoginName( loginName );
        assertEquals( "Updated bio text.", profile.getBio() );

        // Clear bio
        profile.setBio( null );
        m_db.save( profile );

        profile = m_db.findByLoginName( loginName );
        assertNull( profile.getBio() );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testRecordLastLogin() throws WikiSecurityException {
        // The seeded "user" account has a `created` but no `modified` timestamp.
        UserProfile before = m_db.findByLoginName( "user" );
        Assertions.assertNull( before.getLastLogin(), "fresh account should have no last-login yet" );
        final java.util.Date modifiedBefore = before.getLastModified();

        final java.util.Date when = new java.util.Date( 1_700_000_000_000L );
        m_db.recordLastLogin( "user", when );

        final UserProfile after = m_db.findByLoginName( "user" );
        Assertions.assertNotNull( after.getLastLogin(), "last login should be persisted" );
        Assertions.assertEquals( when.getTime(), after.getLastLogin().getTime() );
        // The targeted update must NOT have masqueraded as a profile edit.
        Assertions.assertEquals( modifiedBefore, after.getLastModified(), "recordLastLogin must not change `modified`" );
    }

    @Test
    public void testRecordLastLoginForUnknownUserIsNoOp() {
        // No matching row — the UPDATE affects zero rows and must not throw.
        Assertions.assertDoesNotThrow(
                () -> m_db.recordLastLogin( "no-such-user-" + System.currentTimeMillis(), new java.util.Date() ) );
    }

    @Test
    public void testGetWikiNamesWithEmptyWikiName() throws WikiSecurityException {
        // The "user" test user has no wiki name, which should be skipped
        // and a warning logged
        final Principal[] principals = m_db.getWikiNames();
        // Should only get janne's wiki name (JanneJalkanen), not "user" who has no wiki name
        Assertions.assertEquals( 1, principals.length );
    }

    @Test
    public void testUpdateExistingUserSamePassword() throws WikiSecurityException {
        // Create a user
        final String loginName = "SamePassUser" + System.currentTimeMillis();
        UserProfile profile = m_db.newProfile();
        profile.setEmail( "samepass@mailinator.com" );
        profile.setLoginName( loginName );
        profile.setFullname( "Same Password User" );
        profile.setPassword( Users.ALICE_PASS );
        m_db.save( profile );

        // Re-save with same password (hashed password shouldn't change)
        profile = m_db.findByLoginName( loginName );
        final String hashedPassword = profile.getPassword();
        profile.setPassword( hashedPassword ); // Set the already hashed password
        m_db.save( profile );

        // Verify password still works
        Assertions.assertTrue( m_db.validatePassword( loginName, Users.ALICE_PASS ) );

        // Clean up
        m_db.deleteByLoginName( loginName );
    }

    @Test
    public void testPasswordMustChangeRoundTrip() throws Exception {
        final UserProfile profile = m_db.newProfile();
        profile.setLoginName( "mustchange-user" );
        profile.setFullname( "Must Change" );
        profile.setEmail( "mustchange@example.com" );
        profile.setPassword( "Xk3-Round-Trip-77!" );
        profile.setPasswordMustChange( true );
        m_db.save( profile );

        UserProfile loaded = m_db.findByLoginName( "mustchange-user" );
        Assertions.assertTrue( loaded.isPasswordMustChange(), "flag must survive INSERT + load" );

        loaded.setPasswordMustChange( false );
        m_db.save( loaded );
        Assertions.assertFalse( m_db.findByLoginName( "mustchange-user" ).isPasswordMustChange(),
                "flag must survive UPDATE + load" );

        // Clean up
        m_db.deleteByLoginName( "mustchange-user" );
    }

    // ========== Caching Tests ==========

    @Test
    void findByLoginName_isCached() throws Exception {
        // Warm the cache with one lookup (this is the only call permitted to touch the DB).
        final UserProfile first = m_countingDb.findByLoginName( "janne" );

        // From here on, no further DB connections should be opened for the same login.
        m_countingDs.reset();
        final UserProfile second = m_countingDb.findByLoginName( "janne" );

        // Same data both times.
        Assertions.assertEquals( "janne", first.getLoginName() );
        Assertions.assertEquals( first.getLoginName(), second.getLoginName() );
        Assertions.assertEquals( first.getUid(), second.getUid() );
        Assertions.assertEquals( first.getEmail(), second.getEmail() );

        // Zero connections for the second lookup: it was served entirely from cache.
        Assertions.assertEquals( 0, m_countingDs.count(), "second findByLoginName should be served from cache" );
    }

    @Test
    void saveEvictsCachedLogin() throws Exception {
        // Warm the cache for 'janne'.
        UserProfile profile = m_countingDb.findByLoginName( "janne" );
        Assertions.assertEquals( "Janne Jalkanen", profile.getFullname() );

        // Change a field and save; this must evict the cached login.
        profile.setFullname( "Janne Renamed" );
        m_countingDb.save( profile );

        // Next lookup must reflect the updated value (cache evicted on save).
        final UserProfile reloaded = m_countingDb.findByLoginName( "janne" );
        Assertions.assertEquals( "Janne Renamed", reloaded.getFullname() );
    }

    @Test
    void findByLoginName_returnedProfileIsNotSharedWithCache() throws Exception {
        // Warm the cache with one lookup of a seeded login.
        final UserProfile first = m_countingDb.findByLoginName( "janne" );
        final String originalEmail = first.getEmail();
        Assertions.assertEquals( "janne@ecyrd.com", originalEmail );

        // Mutate the returned profile in place, as AdminUserResource / AuthResource do
        // before a save(). This must NOT corrupt the cached instance.
        first.setEmail( "mutated@example.com" );

        // A second lookup of the same login must still see the original value,
        // proving the cache never handed out the shared mutable instance.
        final UserProfile second = m_countingDb.findByLoginName( "janne" );
        Assertions.assertEquals( originalEmail, second.getEmail(),
            "cached profile must not reflect a caller's in-place mutation" );
    }

    /**
     * A DataSource that delegates to a real one but counts how many times
     * {@link #getConnection()} is invoked, so tests can assert that a cached
     * lookup performed no fresh database connection.
     */
    private static final class CountingDataSource implements DataSource {
        private final DataSource delegate;
        private final AtomicInteger connections = new AtomicInteger();

        CountingDataSource( final DataSource delegate ) {
            this.delegate = delegate;
        }

        int count() {
            return connections.get();
        }

        void reset() {
            connections.set( 0 );
        }

        @Override
        public Connection getConnection() throws SQLException {
            connections.incrementAndGet();
            return delegate.getConnection();
        }

        @Override
        public Connection getConnection( final String username, final String password ) throws SQLException {
            connections.incrementAndGet();
            return delegate.getConnection( username, password );
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter( final PrintWriter out ) throws SQLException {
            delegate.setLogWriter( out );
        }

        @Override
        public void setLoginTimeout( final int seconds ) throws SQLException {
            delegate.setLoginTimeout( seconds );
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }

        @Override
        public < T > T unwrap( final Class< T > iface ) throws SQLException {
            return delegate.unwrap( iface );
        }

        @Override
        public boolean isWrapperFor( final Class< ? > iface ) throws SQLException {
            return delegate.isWrapperFor( iface );
        }
    }

    /**
     * A user row must never survive a save whose role insert failed.
     *
     * <p>{@code save()} writes the {@code users} row and its {@code roles} row in one
     * transaction, but used to close the connection on failure without rolling back, leaving
     * the outcome to the pool. An account that exists with no role rows is an account with no
     * permissions — a security-relevant partial write — so the invariant is pinned here
     * against a real database rather than trusted to the pool's close() behaviour.
     */
    @Test
    public void testSaveRollsBackWhenTheRoleInsertFails() throws Exception {
        final String login = "rollbackprobe";
        try ( final Connection conn = m_ds.getConnection(); final Statement stmt = conn.createStatement() ) {
            stmt.executeUpdate( "ALTER TABLE roles ADD CONSTRAINT force_role_failure CHECK ( false ) NOT VALID" );
        }
        try {
            final UserProfile profile = m_db.newProfile();
            profile.setEmail( "rollbackprobe@mailinator.com" );
            profile.setFullname( "Rollback Probe" );
            profile.setLoginName( login );
            profile.setPassword( "aTestPassword1!" );

            Assertions.assertThrows( Exception.class, () -> m_db.save( profile ),
                "A save whose role insert is rejected must report failure." );

            try ( final Connection conn = m_ds.getConnection();
                  final PreparedStatement ps = conn.prepareStatement(
                      "SELECT count(*) FROM users WHERE login_name = ?" ) ) {
                ps.setString( 1, login );
                try ( final ResultSet rs = ps.executeQuery() ) {
                    rs.next();
                    Assertions.assertEquals( 0, rs.getInt( 1 ),
                        "The users row must not survive a failed save — an account with no roles "
                      + "is an account with no permissions." );
                }
            }
        } finally {
            try ( final Connection conn = m_ds.getConnection(); final Statement stmt = conn.createStatement() ) {
                stmt.executeUpdate( "ALTER TABLE roles DROP CONSTRAINT IF EXISTS force_role_failure" );
            }
        }
    }

    /**
     * Same invariant as {@link #testSaveRollsBackWhenTheRoleInsertFails}, but for the shape of
     * failure the migration to {@link com.wikantik.jdbc.Jdbc#inTransaction} specifically targets:
     * an <em>unchecked</em> mid-transaction failure (not a {@link SQLException} from a constraint
     * violation). {@code save()}'s old hand-rolled transaction caught only {@code SQLException},
     * so a plain {@code RuntimeException} between the {@code users} insert and the {@code roles}
     * insert would skip its rollback entirely.
     */
    @Test
    public void testSaveRollsBackOnUncheckedFailureAfterFirstWrite() throws Exception {
        final com.wikantik.jdbc.testing.FaultInjectingDataSource faulting =
                new com.wikantik.jdbc.testing.FaultInjectingDataSource( m_ds );

        final Context initCtx = new InitialContext();
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        final String faultingDsName = "jdbc/FaultingUserDatabase";
        try {
            ctx.bind( faultingDsName, faulting );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( faultingDsName, faulting );
        }
        final Properties props = new Properties();
        props.setProperty( AbstractJDBCDatabase.PROP_DATASOURCE, faultingDsName );
        final JDBCUserDatabase faultingDb = new JDBCUserDatabase();
        faultingDb.initialize( null, props );

        final String login = "faultprobe" + System.currentTimeMillis();
        final UserProfile profile = faultingDb.newProfile();
        profile.setEmail( "faultprobe@mailinator.com" );
        profile.setFullname( "Fault Probe" );
        profile.setLoginName( login );
        profile.setPassword( "aTestPassword1!" );

        // Statement #1 is the pre-transaction FIND_BY_LOGIN_NAME lookup (misses, caught).
        // Inside the transaction: #2 = INSERT_PROFILE (the first write), #3 = the FIND_ROLES
        // check that runs right after it — arm the fault there, after the first write commits
        // nothing yet but has already executed.
        faulting.failOn( 3, new RuntimeException( "boom: mid-transaction failure" ) );

        Assertions.assertThrows( Exception.class, () -> faultingDb.save( profile ),
            "A save that fails with an unchecked exception mid-transaction must report failure." );

        // Verify against the real (non-faulting) datasource: no partial users/roles rows.
        try ( final Connection conn = m_ds.getConnection();
              final PreparedStatement usersPs = conn.prepareStatement( "SELECT count(*) FROM users WHERE login_name = ?" ) ) {
            usersPs.setString( 1, login );
            try ( final ResultSet rs = usersPs.executeQuery() ) {
                rs.next();
                Assertions.assertEquals( 0, rs.getInt( 1 ),
                    "The users row must not survive a save that failed with an unchecked exception mid-transaction." );
            }
        }
        try ( final Connection conn = m_ds.getConnection();
              final PreparedStatement rolesPs = conn.prepareStatement( "SELECT count(*) FROM roles WHERE login_name = ?" ) ) {
            rolesPs.setString( 1, login );
            try ( final ResultSet rs = rolesPs.executeQuery() ) {
                rs.next();
                Assertions.assertEquals( 0, rs.getInt( 1 ), "No roles row should exist either." );
            }
        }
    }

    /**
     * Runs {@code action}, capturing any log4j events emitted by {@link AbstractUserDatabase}'s
     * logger during the call. Modeled on the capturing-appender pattern in
     * {@code PageCanonicalIdsDaoTest}.
     */
    private List< org.apache.logging.log4j.core.LogEvent > captureAbstractUserDatabaseLogEvents(
            final org.junit.jupiter.api.function.Executable action ) throws Throwable {
        final List< org.apache.logging.log4j.core.LogEvent > captured = new CopyOnWriteArrayList<>();
        final LoggerContext ctx = ( LoggerContext ) LogManager.getContext( false );
        final Configuration config = ctx.getConfiguration();

        final AbstractAppender capturingAppender = new AbstractAppender(
                "CapturingAppender-" + Thread.currentThread().threadId(), null,
                PatternLayout.createDefaultLayout(), true, null ) {
            @Override
            public void append( final org.apache.logging.log4j.core.LogEvent event ) {
                captured.add( event.toImmutable() );
            }
        };
        capturingAppender.start();
        config.addAppender( capturingAppender );

        final String loggerName = AbstractUserDatabase.class.getName();
        LoggerConfig loggerConfig = config.getLoggerConfig( loggerName );
        if ( !loggerConfig.getName().equals( loggerName ) ) {
            loggerConfig = LoggerConfig.newBuilder().setAdditivity( false ).setLevel( Level.WARN )
                    .setLoggerName( loggerName ).setIncludeLocation( "true" )
                    .setRefs( new AppenderRef[ 0 ] ).setConfig( config ).build();
            config.addLogger( loggerName, loggerConfig );
        }
        loggerConfig.addAppender( capturingAppender, Level.WARN, null );
        ctx.updateLoggers();

        try {
            action.execute();
        } finally {
            loggerConfig.removeAppender( "CapturingAppender-" + Thread.currentThread().threadId() );
            ctx.updateLoggers();
            capturingAppender.stop();
        }
        return captured;
    }

    /**
     * Reproduces the P5 production defect: an empty-string {@code attributes} column
     * currently passes {@code mapProfileRow}'s null guard, reaches
     * {@code Serializer.deserializeFromBase64("")}, and blows up with an EOFException that
     * is logged at ERROR on every single request from an account whose row has this shape
     * (e.g. a Basic-Auth service account that never had attributes written). The row must
     * still map to a usable profile with an empty attribute map and no exception should
     * propagate — but after the fix, no ERROR should be logged either: an empty value is not
     * a parse failure, it is simply "no attributes".
     */
    @Test
    public void testEmptyStringAttributesDoesNotLogParseError() throws Throwable {
        final String login = "jakemon-shipper";
        try ( final Connection conn = m_ds.getConnection();
              final Statement stmt = conn.createStatement() ) {
            stmt.executeUpdate( "INSERT INTO users (uid,email,login_name,password,created,attributes) VALUES (" +
                    "'-1111111111111111111'," + "'jakemon-shipper@mailinator.com'," + "'" + login + "'," +
                    "'{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg=='," +
                    "'" + new Timestamp( System.currentTimeMillis() ) + "'," +
                    "''" + ");" );
        }

        final UserProfile[] found = new UserProfile[ 1 ];
        final List< org.apache.logging.log4j.core.LogEvent > events =
                captureAbstractUserDatabaseLogEvents( () -> found[ 0 ] = m_db.findByLoginName( login ) );

        Assertions.assertNotNull( found[ 0 ], "A row with empty attributes must still map to a profile." );
        Assertions.assertTrue( found[ 0 ].getAttributes().isEmpty(), "No attributes should have been parsed." );

        final List< org.apache.logging.log4j.core.LogEvent > errors = events.stream()
                .filter( e -> e.getLevel() == Level.ERROR )
                .toList();
        Assertions.assertTrue( errors.isEmpty(),
                "An empty-string attributes value is not a parse failure and must not log an ERROR; got: " + errors );
    }

    /**
     * A non-blank but genuinely corrupt {@code attributes} value must still degrade quietly
     * (login proceeds with an empty attribute map) but the ERROR it logs must name the
     * affected login so an operator can tell which account is broken.
     */
    @Test
    public void testMalformedNonBlankAttributesLogsAffectedLoginName() throws Throwable {
        final String login = "corrupt-attrs-user";
        try ( final Connection conn = m_ds.getConnection();
              final Statement stmt = conn.createStatement() ) {
            // "AAAA" is valid Base64 but decodes to 3 zero bytes - too short to be a real
            // ObjectInputStream stream header, so deserialization still fails with an
            // IOException, just like the empty-string case, but the value itself is non-blank.
            stmt.executeUpdate( "INSERT INTO users (uid,email,login_name,password,created,attributes) VALUES (" +
                    "'-2222222222222222222'," + "'corrupt-attrs-user@mailinator.com'," + "'" + login + "'," +
                    "'{SHA-256}AeJQgAgYDAf2WZiqPJ2l6cGdGC/PgWmkjZmkjrBEV6SW/HlclZGlIg=='," +
                    "'" + new Timestamp( System.currentTimeMillis() ) + "'," +
                    "'AAAA'" + ");" );
        }

        final UserProfile[] found = new UserProfile[ 1 ];
        final List< org.apache.logging.log4j.core.LogEvent > events =
                captureAbstractUserDatabaseLogEvents( () -> found[ 0 ] = m_db.findByLoginName( login ) );

        Assertions.assertNotNull( found[ 0 ], "A row with corrupt attributes must still map to a profile." );
        Assertions.assertTrue( found[ 0 ].getAttributes().isEmpty(), "No attributes should have been parsed." );

        final List< org.apache.logging.log4j.core.LogEvent > errors = events.stream()
                .filter( e -> e.getLevel() == Level.ERROR )
                .toList();
        Assertions.assertEquals( 1, errors.size(), "Exactly one ERROR should be logged for the corrupt row." );
        final String message = errors.get( 0 ).getMessage().getFormattedMessage();
        Assertions.assertTrue( message.contains( login ),
                "The ERROR must name the affected login so an operator can tell which account is broken; got: " + message );
    }

    // ---- tombstoned logins (#107) ----

    private UserProfile newProfileFor( final String login ) {
        final UserProfile profile = m_db.newProfile();
        profile.setEmail( login + "@mailinator.com" );
        profile.setLoginName( login );
        profile.setFullname( "Name of " + login );
        profile.setPassword( "aTestPassword1!" );
        return profile;
    }

    @Test
    public void testSaveRefusesANewAccountWhoseLoginWasDeleted() throws Exception {
        m_db.recordDeletedLogin( "ghost" );
        Assertions.assertTrue( m_db.isLoginDeleted( "ghost" ) );
        Assertions.assertEquals( java.util.Set.of( "ghost" ), m_db.deletedLogins() );

        final DeletedLoginException e = Assertions.assertThrows( DeletedLoginException.class,
                () -> m_db.save( newProfileFor( "ghost" ) ) );

        Assertions.assertEquals( "this login name belonged to a deleted account", e.getMessage() );
        Assertions.assertThrows( NoSuchPrincipalException.class, () -> m_db.findByLoginName( "ghost" ) );
    }

    @Test
    public void testSaveRefusesACaseVariantOfADeletedLogin() throws Exception {
        m_db.recordDeletedLogin( "ghost" );

        Assertions.assertThrows( DeletedLoginException.class, () -> m_db.save( newProfileFor( "Ghost" ) ) );
    }

    @Test
    public void testRenameRefusesADeletedLogin() throws Exception {
        m_db.save( newProfileFor( "renamer" ) );
        m_db.recordDeletedLogin( "ghost" );

        final DeletedLoginException e = Assertions.assertThrows( DeletedLoginException.class,
                () -> m_db.rename( "renamer", "ghost" ) );

        Assertions.assertEquals( DeletedLoginException.MESSAGE, e.getMessage() );
        Assertions.assertEquals( "renamer", m_db.findByLoginName( "renamer" ).getLoginName() );
    }

    @Test
    public void testPlainDeleteByLoginNameRecordsNoTombstone() throws Exception {
        // PolicyVerifier's self-test deletes through the database directly; that must stay tombstone-free.
        m_db.save( newProfileFor( "selftest" ) );
        m_db.deleteByLoginName( "selftest" );

        Assertions.assertFalse( m_db.isLoginDeleted( "selftest" ) );
        m_db.save( newProfileFor( "selftest" ) );   // the name is free again
        Assertions.assertEquals( "selftest", m_db.findByLoginName( "selftest" ).getLoginName() );
    }
}
