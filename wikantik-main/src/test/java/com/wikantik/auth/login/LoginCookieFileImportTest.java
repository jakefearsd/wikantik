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
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@RequiresPostgres
class LoginCookieFileImportTest {

    private static final Instant NOW = Instant.parse( "2026-12-03T12:00:00Z" );
    @TempDir File dir;
    private javax.sql.DataSource ds;
    private LoginTokenStore store;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "login_token", "deleted_logins" );
        store = new LoginTokenStore( ds );
    }

    private File cookie( final String token, final String owner, final Instant mtime ) throws Exception {
        final File f = new File( dir, token );
        Files.writeString( f.toPath(), owner, StandardCharsets.UTF_8 );
        assertTrue( f.setLastModified( mtime.toEpochMilli() ) );
        return f;
    }

    private int rows() throws Exception {
        try( Connection c = ds.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery( "SELECT count(*) FROM login_token" ) ) {
            rs.next();
            return rs.getInt( 1 );
        }
    }

    @Test
    void importsUnexpiredFilesAsPasswordRecords() throws Exception {
        final Instant mtime = NOW.minus( Duration.ofDays( 1 ) ).truncatedTo( ChronoUnit.MILLIS );
        final File f = cookie( "uid-a", "alice", mtime );
        assertEquals( 1, LoginCookieFileImport.run( store, dir, 14, NOW ) );
        assertEquals( Optional.of( "alice" ), store.ownerOf( "uid-a", NOW ) );
        // expires = mtime + 14d: valid just before, refused at that instant
        final Instant expires = mtime.plus( Duration.ofDays( 14 ) );
        assertEquals( Optional.of( "alice" ), store.ownerOf( "uid-a", expires.minusSeconds( 1 ) ) );
        assertTrue( store.ownerOf( "uid-a", expires ).isEmpty() );
        try( Connection c = ds.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery( "SELECT origin FROM login_token" ) ) {
            assertTrue( rs.next() );
            assertEquals( Origin.PASSWORD.name().toLowerCase(), rs.getString( 1 ) );
        }
        assertFalse( f.exists() );
    }

    @Test
    void expiredFilesAreNotImportedButAreRemoved() throws Exception {
        final File f = cookie( "uid-a", "alice", NOW.minus( Duration.ofDays( 15 ) ) );
        assertEquals( 0, LoginCookieFileImport.run( store, dir, 14, NOW ) );
        assertEquals( 0, rows() );
        assertFalse( f.exists() );
    }

    @Test
    void importIsIdempotent() throws Exception {
        cookie( "uid-a", "alice", NOW.minus( Duration.ofDays( 1 ) ) );
        assertEquals( 1, LoginCookieFileImport.run( store, dir, 14, NOW ) );
        assertTrue( dir.mkdir() );   // the import removed the emptied directory
        cookie( "uid-a", "alice", NOW.minus( Duration.ofDays( 1 ) ) );
        assertEquals( 0, LoginCookieFileImport.run( store, dir, 14, NOW ) );
        assertEquals( 1, rows() );
    }

    @Test
    void unreadableFileIsLeftAndWarned() throws Exception {
        assertTrue( new File( dir, "a-directory" ).mkdir() );
        final File empty = new File( dir, "empty" );
        assertTrue( empty.createNewFile() );
        cookie( "uid-a", "alice", NOW.minus( Duration.ofDays( 1 ) ) );
        assertEquals( 1, LoginCookieFileImport.run( store, dir, 14, NOW ) );
        assertEquals( 1, rows() );
        assertTrue( new File( dir, "a-directory" ).exists() );
        assertTrue( empty.exists() );
        assertTrue( dir.exists() );
    }

    @Test
    void missingDirectoryImportsNothing() {
        assertEquals( 0, LoginCookieFileImport.run( store, new File( dir, "nope" ), 14, NOW ) );
    }

    @Test
    void emptyDirectoryIsRemovedAfterImport() throws Exception {
        cookie( "uid-a", "alice", NOW.minus( Duration.ofDays( 1 ) ) );
        LoginCookieFileImport.run( store, dir, 14, NOW );
        assertFalse( dir.exists() );
    }
}
