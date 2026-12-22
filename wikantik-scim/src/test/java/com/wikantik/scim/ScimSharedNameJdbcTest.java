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
package com.wikantik.scim;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestJNDIContext;
import com.wikantik.WikiEngine;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.user.JDBCUserDatabase;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SCIM provisioning of two people who share a name, against a real {@link JDBCUserDatabase} on
 * PostgreSQL (where {@code users.wiki_name} is UNIQUE). Only the servlet plumbing (engine, request,
 * response) is mocked; every read and write goes to the database.
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class ScimSharedNameJdbcTest {

    private static final String PREFIX = "scimsn-";

    private DataSource ds;
    private JDBCUserDatabase db;
    private ScimUserResource resource;

    @BeforeAll
    void startDatabase() throws Exception {
        ds = PostgresTestDb.createDataSource();
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            LogManager.getLogger( ScimSharedNameJdbcTest.class ).debug( "java:comp/env already bound: {}", e.getMessage() );
        }
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        try {
            ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        deleteTestUsers();
        db = new JDBCUserDatabase();
        db.initialize( null, new Properties() );
        final WikiEngine engine = mock( WikiEngine.class );
        final UserManager um = mock( UserManager.class );
        when( engine.getManager( UserManager.class ) ).thenReturn( um );
        when( um.getUserDatabase() ).thenReturn( db );
        resource = new ScimUserResource();
        final Field f = ScimUserResource.class.getDeclaredField( "engine" );
        f.setAccessible( true );
        f.set( resource, engine );
    }

    @AfterEach
    void tearDown() throws Exception {
        deleteTestUsers();
    }

    private void deleteTestUsers() throws Exception {
        try ( Connection c = ds.getConnection();
              PreparedStatement ps = c.prepareStatement( "DELETE FROM users WHERE login_name LIKE ?" ) ) {
            ps.setString( 1, PREFIX + "%" );
            ps.executeUpdate();
        }
    }

    private record Reply( HttpServletResponse resp, JsonObject body ) {}

    private Reply call( final String method, final String pathInfo, final String json ) throws Exception {
        final HttpServletRequest req = mock( HttpServletRequest.class );
        final HttpServletResponse resp = mock( HttpServletResponse.class );
        final StringWriter sw = new StringWriter();
        when( resp.getWriter() ).thenReturn( new PrintWriter( sw ) );
        when( req.getMethod() ).thenReturn( method );
        when( req.getPathInfo() ).thenReturn( pathInfo );
        when( req.getRequestURL() ).thenReturn( new StringBuffer( "http://localhost/scim/v2/Users" ) );
        when( req.getReader() ).thenReturn( new BufferedReader( new StringReader( json ) ) );
        resource.service( req, resp );
        return new Reply( resp, JsonParser.parseString( sw.toString() ).getAsJsonObject() );
    }

    private String create( final String login, final String json ) throws Exception {
        final Reply r = call( "POST", null, json );
        verify( r.resp() ).setStatus( 201 );
        return r.body().get( "id" ).getAsString();
    }

    @Test
    void sameFullNameIsRefusedButADifferentNameWithTheSameWikiNameKeepsItsNumberedWikiNameAcrossResync() throws Exception {
        create( PREFIX + "js1", "{\"userName\":\"" + PREFIX + "js1\",\"name\":{\"formatted\":\"John Smith\"}}" );

        // The same display name (any case, surrounding whitespace or run of whitespace) is a uniqueness conflict.
        final Reply clash = call( "POST", null,
                "{\"userName\":\"" + PREFIX + "js0\",\"name\":{\"formatted\":\"  john SMITH \"}}" );
        verify( clash.resp() ).setStatus( 409 );
        assertTrue( clash.body().toString().contains( "uniqueness" ), clash.body().toString() );

        // A different display name (no space) that derives the same wiki name is created; the wiki name is numbered.
        final Reply second = call( "POST", null,
                "{\"userName\":\"" + PREFIX + "js2\",\"name\":{\"formatted\":\"JohnSmith\"}}" );
        verify( second.resp() ).setStatus( 201 );
        assertEquals( "JohnSmith", second.body().getAsJsonObject( "name" ).get( "formatted" ).getAsString() );
        assertEquals( "JohnSmith2", second.body().get( "displayName" ).getAsString(),
                "the 201 reports the stored, numbered wiki name" );
        final String id = second.body().get( "id" ).getAsString();

        // The IdP re-sends the same name on its next sync: unchanged, so neither re-validated nor re-numbered.
        final Reply put = call( "PUT", "/" + id, "{\"userName\":\"" + PREFIX + "js2\",\"name\":{\"formatted\":\"JohnSmith\"},"
                + "\"emails\":[{\"value\":\"js2@example.test\",\"primary\":true}]}" );
        assertEquals( "JohnSmith2", put.body().get( "displayName" ).getAsString(), put.body().toString() );
        assertEquals( "JohnSmith2", db.findByLoginName( PREFIX + "js2" ).getWikiName() );
        assertEquals( PREFIX + "js1", db.findByWikiName( "JohnSmith" ).getLoginName() );

        final Reply patch = call( "PATCH", "/" + id,
                "{\"Operations\":[{\"op\":\"replace\",\"path\":\"name\",\"value\":{\"formatted\":\"JohnSmith\"}}]}" );
        assertEquals( "JohnSmith2", patch.body().get( "displayName" ).getAsString(), patch.body().toString() );
    }

    @Test
    void sharedDisplayNameIsNumberedAndKeptOnResend() throws Exception {
        create( PREFIX + "dn1", "{\"userName\":\"" + PREFIX + "dn1\",\"displayName\":\"Pat Lee\"}" );
        final Reply second = call( "POST", null, "{\"userName\":\"" + PREFIX + "dn2\",\"displayName\":\"Pat Lee\"}" );
        verify( second.resp() ).setStatus( 201 );
        assertEquals( "Pat Lee2", second.body().get( "displayName" ).getAsString() );
        final String id = second.body().get( "id" ).getAsString();

        final Reply put = call( "PUT", "/" + id, "{\"userName\":\"" + PREFIX + "dn2\",\"displayName\":\"Pat Lee\"}" );
        assertEquals( "Pat Lee2", put.body().get( "displayName" ).getAsString(), put.body().toString() );
    }

    @Test
    void putThatDeactivatesAlsoStoresTheProfileChanges() throws Exception {
        final String login = PREFIX + "pd1";
        final String id = create( login, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"Old Name\"},"
                + "\"emails\":[{\"value\":\"old@example.test\",\"primary\":true}]}" );

        final Reply put = call( "PUT", "/" + id, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"New Name\"},"
                + "\"emails\":[{\"value\":\"new@example.test\",\"primary\":true}],\"active\":false}" );

        verify( put.resp(), org.mockito.Mockito.never() ).setStatus( 500 );
        assertEquals( false, put.body().get( "active" ).getAsBoolean(), put.body().toString() );
        final var stored = db.findByLoginName( login );
        assertTrue( stored.isLocked(), "the account is deactivated" );
        assertEquals( "New Name", stored.getFullname(), "the profile change rode along with the deactivation" );
        assertEquals( "new@example.test", stored.getEmail() );
    }

    @Test
    void putThatReactivatesAlsoStoresTheProfileChanges() throws Exception {
        final String login = PREFIX + "pr1";
        final String id = create( login, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"Before Name\"},\"active\":false}" );
        assertTrue( db.findByLoginName( login ).isLocked() );

        call( "PUT", "/" + id, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"After Name\"},"
                + "\"emails\":[{\"value\":\"back@example.test\",\"primary\":true}],\"active\":true}" );

        final var stored = db.findByLoginName( login );
        assertEquals( false, stored.isLocked() );
        assertEquals( "After Name", stored.getFullname() );
        assertEquals( "back@example.test", stored.getEmail() );
    }

    @Test
    void putWithARefusedNameLeavesTheAccountWhollyUnchanged() throws Exception {
        create( PREFIX + "pn1", "{\"userName\":\"" + PREFIX + "pn1\",\"name\":{\"formatted\":\"Taken Name\"}}" );
        final String login = PREFIX + "pn2";
        final String id = create( login, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"Free Name\"},"
                + "\"emails\":[{\"value\":\"free@example.test\",\"primary\":true}]}" );

        final Reply put = call( "PUT", "/" + id, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"Taken Name\"},"
                + "\"emails\":[{\"value\":\"other@example.test\",\"primary\":true}],\"active\":false}" );

        verify( put.resp() ).setStatus( 409 );
        final var stored = db.findByLoginName( login );
        assertEquals( false, stored.isLocked(), "a refused PUT must not deactivate" );
        assertEquals( "Free Name", stored.getFullname() );
        assertEquals( "free@example.test", stored.getEmail() );
    }

    @Test
    void patchThatDeactivatesAlsoStoresTheAttributeChanges() throws Exception {
        final String login = PREFIX + "pp1";
        final String id = create( login, "{\"userName\":\"" + login + "\",\"name\":{\"formatted\":\"Patch Before\"}}" );

        call( "PATCH", "/" + id, "{\"Operations\":[{\"op\":\"replace\",\"value\":{\"active\":false,"
                + "\"emails\":[{\"value\":\"patched@example.test\",\"primary\":true}]}}]}" );

        final var stored = db.findByLoginName( login );
        assertTrue( stored.isLocked() );
        assertEquals( "patched@example.test", stored.getEmail() );
    }

    @Test
    void createWithActiveFalseAnswersWithTheDeactivatedAccount() throws Exception {
        final Reply r = call( "POST", null, "{\"userName\":\"" + PREFIX + "ca1\",\"active\":false}" );
        verify( r.resp() ).setStatus( 201 );
        assertEquals( false, r.body().get( "active" ).getAsBoolean(), "the 201 reports the account as stored: locked" );
        assertTrue( db.findByLoginName( PREFIX + "ca1" ).isLocked() );
    }
}
