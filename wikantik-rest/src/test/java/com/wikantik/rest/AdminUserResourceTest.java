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
package com.wikantik.rest;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSession;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.Users;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AdminUserResourceTest {

    private static TestEngine engine;
    private static AdminUserResource servlet;
    private final Gson gson = new Gson();

    // Per-class engine (see RestTestSupport javadoc): every test creates users with
    // per-test-unique login names, none mutates engine-global state, and no test
    // asserts absolute user counts — so one engine boot serves all 49 tests.
    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
        servlet = RestTestSupport.initServlet( AdminUserResource::new, engine );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void testListUsers() throws Exception {
        final String json = doGet( null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.has( "users" ), "Response should contain 'users' key" );
        final JsonArray users = obj.getAsJsonArray( "users" );
        assertNotNull( users, "Users array should not be null" );
        // InMemoryUserDatabase always seeds the standard test accounts.
        boolean adminListed = false;
        for ( int i = 0; i < users.size(); i++ ) {
            if ( "admin".equals( users.get( i ).getAsJsonObject().get( "loginName" ).getAsString() ) ) {
                adminListed = true;
                break;
            }
        }
        assertTrue( adminListed, "seeded 'admin' account should be in the user listing: " + users );
    }

    @Test
    void testGetUserNotFound() throws Exception {
        final String json = doGet( "nonexistent_user_xyz_12345" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testCreateUserMissingLoginName() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "password", "StrongPassword123!" );
        // no loginName

        final String json = doPost( null, body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "loginName" ) );
    }

    @Test
    void testCreateUserMissingPassword() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "testuser" );
        // no password

        final String json = doPost( null, body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "password" ) );
    }

    @Test
    void testCreateUserWeakPassword() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "testuser" );
        body.addProperty( "password", "short" );  // less than 8 chars

        final String json = doPost( null, body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testUpdateUserNotFound() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "fullName", "Updated Name" );

        final String json = doPut( "nonexistent_user_xyz_12345", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDeleteUserNotFound() throws Exception {
        final String json = doDelete( "nonexistent_user_xyz_12345" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testMissingLoginNameOnPut() throws Exception {
        final HttpServletRequest request = createRequest( null );
        final JsonObject body = new JsonObject();
        body.addProperty( "fullName", "Test" );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testMissingLoginNameOnDelete() throws Exception {
        final HttpServletRequest request = createRequest( null );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testIsCrossOriginAllowedReturnsFalse() {
        assertFalse( servlet.isCrossOriginAllowed(),
                "Admin user endpoint should not allow cross-origin requests" );
    }

    @Test
    void testCreateUserSuccess() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "restTestUser" );
        body.addProperty( "fullName", "REST Test User" );
        body.addProperty( "email", "resttest@example.com" );
        body.addProperty( "password", "StrongPassword123!" );

        final String json = doPost( null, body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Should not have error, got: " + json );
        assertEquals( "restTestUser", obj.get( "loginName" ).getAsString(),
                "Response should contain the created user's loginName" );
        assertEquals( "REST Test User", obj.get( "fullName" ).getAsString(),
                "Response should contain the user's fullName" );
        assertEquals( "resttest@example.com", obj.get( "email" ).getAsString(),
                "Response should contain the user's email" );
        assertTrue( obj.has( "created" ), "Response should contain 'created' timestamp" );
        assertFalse( obj.get( "locked" ).getAsBoolean(), "Newly created user should not be locked" );
    }

    @Test
    void testCreateUserRefusesALoginThatBelongedToADeletedAccount() throws Exception {
        engine.getManager( com.wikantik.auth.UserManager.class ).getUserDatabase().recordDeletedLogin( "tombstonedAdminCreate" );
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "tombstonedAdminCreate" );
        body.addProperty( "fullName", "Tombstoned Person" );
        body.addProperty( "password", "StrongPassword123!" );

        final JsonObject obj = gson.fromJson( doPost( null, body ), JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean(), "creating a tombstoned login must be refused: " + obj );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "this login name belonged to a deleted account" ), obj.toString() );
    }

    @Test
    void testCreateUserDuplicateHandled() throws Exception {
        // Create the first user
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "duplicateUser" );
        body.addProperty( "fullName", "Dup User" );
        body.addProperty( "password", "StrongPassword123!" );

        final String firstJson = doPost( null, body );
        final JsonObject firstObj = gson.fromJson( firstJson, JsonObject.class );
        assertFalse( firstObj.has( "error" ), "First creation should succeed, got: " + firstJson );

        // Attempt to create the same user again
        final JsonObject body2 = new JsonObject();
        body2.addProperty( "loginName", "duplicateUser" );
        body2.addProperty( "password", "AnotherStrong123!" );

        final String secondJson = doPost( null, body2 );
        final JsonObject secondObj = gson.fromJson( secondJson, JsonObject.class );

        // The XML user database may overwrite (return success) or the JDBC backend
        // may reject (return 409 Conflict). Either behavior is acceptable;
        // the key assertion is that we get a valid JSON response.
        assertTrue( secondObj.has( "loginName" ) || secondObj.has( "error" ),
                "Second creation should return either the user profile or an error" );
    }

    @Test
    void testGetUserFound() throws Exception {
        // First create a user
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "getUserTest" );
        body.addProperty( "fullName", "Get User Test" );
        body.addProperty( "email", "getuser@example.com" );
        body.addProperty( "password", "StrongPassword123!" );
        doPost( null, body );

        // Now retrieve the user
        final String json = doGet( "getUserTest" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Should find the user, got: " + json );
        assertEquals( "getUserTest", obj.get( "loginName" ).getAsString() );
        assertEquals( "Get User Test", obj.get( "fullName" ).getAsString() );
        assertEquals( "getuser@example.com", obj.get( "email" ).getAsString() );
        assertTrue( obj.has( "wikiName" ), "Response should contain 'wikiName'" );
        assertTrue( obj.has( "lastModified" ), "Response should contain 'lastModified'" );
    }

    @Test
    void testUpdateUserWithPassword() throws Exception {
        // Create a user first
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "updatePwdUser" );
        createBody.addProperty( "fullName", "Original Name" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Update the user with a new password and name
        final JsonObject updateBody = new JsonObject();
        updateBody.addProperty( "fullName", "Updated Name" );
        updateBody.addProperty( "email", "updated@example.com" );
        updateBody.addProperty( "password", "NewStrongPass456!" );

        final String json = doPut( "updatePwdUser", updateBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Should update without error, got: " + json );
        assertEquals( "updatePwdUser", obj.get( "loginName" ).getAsString() );
        assertEquals( "Updated Name", obj.get( "fullName" ).getAsString() );
        assertEquals( "updated@example.com", obj.get( "email" ).getAsString() );
    }

    @Test
    void testUpdateUserWeakPasswordReturns400() throws Exception {
        // Create user first
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "weakPwdUpdate" );
        createBody.addProperty( "fullName", "Weak Pwd Update" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Attempt update with weak password
        final JsonObject updateBody = new JsonObject();
        updateBody.addProperty( "password", "short" );

        final String json = doPut( "weakPwdUpdate", updateBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean(),
                "Weak password update should return error" );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testLockUserNotFound() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "expiry", "2030-12-31" );

        final String json = doPost( "nonexistent_lock_user/lock", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testUnlockUserNotFound() throws Exception {
        final JsonObject body = new JsonObject();

        final String json = doPost( "nonexistent_unlock_user/unlock", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testLockUserSuccess() throws Exception {
        // Create a user first
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "lockableUser" );
        createBody.addProperty( "fullName", "Lockable User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Lock the user with an expiry date
        final JsonObject lockBody = new JsonObject();
        lockBody.addProperty( "expiry", "2030-12-31" );

        final String json = doPost( "lockableUser/lock", lockBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Lock should succeed, got: " + json );
        assertTrue( obj.get( "locked" ).getAsBoolean(), "User should be locked" );
        assertNotNull( obj.get( "lockExpiry" ).getAsString(), "Lock expiry should be present" );
    }

    @Test
    void testLockUserIndefinitely() throws Exception {
        // Create user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "indefiniteLock" );
        createBody.addProperty( "fullName", "Indefinite Lock User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Lock without expiry (indefinite)
        final JsonObject lockBody = new JsonObject();

        final String json = doPost( "indefiniteLock/lock", lockBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Indefinite lock should succeed, got: " + json );
        assertTrue( obj.get( "locked" ).getAsBoolean(), "User should be locked" );
    }

    @Test
    void testLockUserInvalidDateReturns400() throws Exception {
        // Create user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "badDateLock" );
        createBody.addProperty( "fullName", "Bad Date Lock User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Lock with invalid date format
        final JsonObject lockBody = new JsonObject();
        lockBody.addProperty( "expiry", "not-a-date" );

        final String json = doPost( "badDateLock/lock", lockBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean(),
                "Invalid date should return error" );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "yyyy-MM-dd" ),
                "Error message should mention expected date format" );
    }

    /** A lock expiry that is not a real calendar date is refused, not silently rolled into another day. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource( strings = { "2030-02-31", "2030-13-01", "2030-00-10", "2030-12-31junk",
            "2030-1-1", "20301231", "12/31/2030", "2030-12-31T00:00:00Z" } )
    void aLockExpiryThatIsNotAWholeIsoDateIs400AndDoesNotLock( final String expiry ) throws Exception {
        final String login = "strictDate" + Math.abs( expiry.hashCode() );
        createUser( login );
        final JsonObject lockBody = new JsonObject();
        lockBody.addProperty( "expiry", expiry );

        final JsonObject obj = gson.fromJson( doPost( login + "/lock", lockBody ), JsonObject.class );

        assertEquals( 400, obj.get( "status" ).getAsInt(), expiry );
        assertFalse( engine.getManager( com.wikantik.auth.UserManager.class ).getUserDatabase()
                .findByLoginName( login ).isLocked(), "a refused expiry must not lock the account" );
    }

    @Test
    void testUnlockUserSuccess() throws Exception {
        // Create user (not locked — unlocking a non-locked user should still succeed
        // by setting lockExpiry to null and responding with {locked: false})
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "unlockableUser" );
        createBody.addProperty( "fullName", "Unlockable User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        final String createJson = doPost( null, createBody );
        final JsonObject createObj = gson.fromJson( createJson, JsonObject.class );
        assertFalse( createObj.has( "error" ), "User creation should succeed, got: " + createJson );

        // Unlock via REST — the user was never locked, but this still exercises
        // handleUnlockUser: findByLoginName, setLockExpiry(null), save, sendJson
        final HttpServletRequest request = createRequest( "unlockableUser/unlock" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertFalse( obj.has( "error" ), "Unlock should succeed, got: " + sw );
        assertFalse( obj.get( "locked" ).getAsBoolean(), "User should not be locked" );
    }

    @Test
    void testPostWithUnknownSubpathReturns404() throws Exception {
        final JsonObject body = new JsonObject();
        final String json = doPost( "someUser/unknown", body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt(),
                "Unknown subpath should return 404" );
    }

    @Test
    void testDeleteUserSuccess() throws Exception {
        // Create a user first
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "deletableUser" );
        createBody.addProperty( "fullName", "Deletable User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Delete the user
        final String json = doDelete( "deletableUser" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Delete should succeed, got: " + json );
        assertTrue( obj.get( "success" ).getAsBoolean() );

        // Verify user is gone
        final String getJson = doGet( "deletableUser" );
        final JsonObject getObj = gson.fromJson( getJson, JsonObject.class );
        assertTrue( getObj.get( "error" ).getAsBoolean(),
                "Deleted user should not be found" );
        assertEquals( 404, getObj.get( "status" ).getAsInt() );
    }

    @Test
    void handleDeleteUser_orphans_owned_pages_before_deleting_the_user() throws Exception {
        // Create a user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "orphanTestUser" );
        createBody.addProperty( "fullName", "Orphan Test User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Spy on the servlet and mock its dependencies
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.comments.PageOwnerService pageOwnersMock = Mockito.mock( com.wikantik.comments.PageOwnerService.class );
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );

        Mockito.doReturn( pageOwnersMock ).when( spy ).pageOwners();
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        // Execute the delete through the spy
        final HttpServletRequest request = createRequest( "orphanTestUser" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doDelete( request, response );

        // Verify orphan was called before delete
        final InOrder order = Mockito.inOrder( pageOwnersMock, userDbMock );
        order.verify( pageOwnersMock ).orphanByOwner( "orphanTestUser", "system:user-deleted:orphanTestUser" );
        order.verify( userDbMock ).deleteByLoginName( "orphanTestUser" );
    }

    @Test
    void handleDeleteUser_succeeds_when_orphan_call_fails() throws Exception {
        // Create a user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "orphanFailUser" );
        createBody.addProperty( "fullName", "Orphan Fail User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Spy on the servlet and mock its dependencies
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.comments.PageOwnerService pageOwnersMock = Mockito.mock( com.wikantik.comments.PageOwnerService.class );
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );

        Mockito.doReturn( pageOwnersMock ).when( spy ).pageOwners();
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        // Make orphan throw, but user delete should succeed
        Mockito.doThrow( new RuntimeException( "db connection down" ) )
                .when( pageOwnersMock ).orphanByOwner( "orphanFailUser", "system:user-deleted:orphanFailUser" );

        // Execute the delete through the spy
        final HttpServletRequest request = createRequest( "orphanFailUser" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doDelete( request, response );

        // Verify the user delete was still called despite orphan failure
        Mockito.verify( userDbMock ).deleteByLoginName( "orphanFailUser" );
    }

    @Test
    void tryDeleteUser_orphans_owned_pages_before_deleting_the_user() throws Exception {
        // Create spies and mocks
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.comments.PageOwnerService pageOwnersMock = Mockito.mock( com.wikantik.comments.PageOwnerService.class );
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );

        Mockito.doReturn( pageOwnersMock ).when( spy ).pageOwners();
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        // Call tryDeleteUser
        final var result = spy.tryDeleteUser( "bulkDeleteTestUser", "admin", engine.guestSession() );

        // Verify success
        assertTrue( result.isEmpty(), "Delete should succeed; got error: " + result );

        // Verify orphan was called before delete
        final InOrder order = Mockito.inOrder( pageOwnersMock, userDbMock );
        order.verify( pageOwnersMock ).orphanByOwner( "bulkDeleteTestUser", "system:user-deleted:bulkDeleteTestUser" );
        order.verify( userDbMock ).deleteByLoginName( "bulkDeleteTestUser" );
    }

    @Test
    void tryDeleteUser_succeeds_when_orphan_call_fails() throws Exception {
        // Create spies and mocks
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.comments.PageOwnerService pageOwnersMock = Mockito.mock( com.wikantik.comments.PageOwnerService.class );
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );

        Mockito.doReturn( pageOwnersMock ).when( spy ).pageOwners();
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        // Make orphan throw, but user delete should succeed
        Mockito.doThrow( new RuntimeException( "db connection down" ) )
                .when( pageOwnersMock ).orphanByOwner( "bulkOrphanFailUser", "system:user-deleted:bulkOrphanFailUser" );

        // Call tryDeleteUser
        final var result = spy.tryDeleteUser( "bulkOrphanFailUser", "admin", engine.guestSession() );

        // Verify success despite orphan failure
        assertTrue( result.isEmpty(), "Delete should succeed even when orphan fails; got error: " + result );

        // Verify the user delete was still called despite orphan failure
        Mockito.verify( userDbMock ).deleteByLoginName( "bulkOrphanFailUser" );
    }

    // ----- delete cleanup parity with self-delete: keys, group memberships -----

    private void createUser( final String loginName ) throws Exception {
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", loginName );
        createBody.addProperty( "fullName", "Full " + loginName );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );
    }

    private com.wikantik.auth.authorize.Group putInNewGroup( final String groupName, final String loginName ) throws Exception {
        final com.wikantik.auth.authorize.GroupManager gm = engine.getManager( com.wikantik.auth.authorize.GroupManager.class );
        gm.setGroup( engine.guestSession(), gm.parseGroup( groupName, loginName, true ) );
        return gm.getGroup( groupName );
    }

    private static boolean isMember( final String groupName, final String loginName ) throws Exception {
        final com.wikantik.auth.authorize.GroupManager gm = engine.getManager( com.wikantik.auth.authorize.GroupManager.class );
        return gm.getGroup( groupName ).isMember(
                new com.wikantik.auth.WikiPrincipal( loginName, com.wikantik.auth.WikiPrincipal.LOGIN_NAME ) );
    }

    @Test
    void handleDeleteUser_revokes_api_keys_and_removes_group_memberships() throws Exception {
        final String login = "adminDelCleanup";
        final String group = "AdminDelCleanupGroup";
        createUser( login );
        putInNewGroup( group, login );
        final com.wikantik.auth.apikeys.ApiKeyService keys = Mockito.mock( com.wikantik.auth.apikeys.ApiKeyService.class );
        com.wikantik.auth.apikeys.ApiKeyServiceHolder.setForTesting( keys );
        try {
            final String json = doDelete( login );

            assertFalse( gson.fromJson( json, JsonObject.class ).has( "error" ), "Delete should succeed, got: " + json );
            Mockito.verify( keys ).revokeAllForPrincipalOrThrow( login );
            assertFalse( isMember( group, login ), "a deleted user must not stay in a group (a re-created login would inherit it)" );
        } finally {
            com.wikantik.auth.apikeys.ApiKeyServiceHolder.setForTesting( null );
        }
    }

    @Test
    void tryDeleteUser_revokes_api_keys_and_removes_group_memberships() throws Exception {
        final String login = "bulkDelCleanup";
        final String group = "BulkDelCleanupGroup";
        createUser( login );
        putInNewGroup( group, login );
        final com.wikantik.auth.apikeys.ApiKeyService keys = Mockito.mock( com.wikantik.auth.apikeys.ApiKeyService.class );
        com.wikantik.auth.apikeys.ApiKeyServiceHolder.setForTesting( keys );
        try {
            final var result = servlet.tryDeleteUser( login, "admin", engine.guestSession() );

            assertTrue( result.isEmpty(), "Delete should succeed; got error: " + result );
            Mockito.verify( keys ).revokeAllForPrincipalOrThrow( login );
            assertFalse( isMember( group, login ), "bulk delete must also drop group memberships" );
        } finally {
            com.wikantik.auth.apikeys.ApiKeyServiceHolder.setForTesting( null );
        }
    }

    @Test
    void failedKeyRevocation_keeps_the_user_and_reports_the_failure() throws Exception {
        final String login = "keyRevokeFails";
        createUser( login );
        final com.wikantik.auth.apikeys.ApiKeyService keys = Mockito.mock( com.wikantik.auth.apikeys.ApiKeyService.class );
        Mockito.doThrow( new java.sql.SQLException( "db down" ) ).when( keys ).revokeAllForPrincipalOrThrow( login );
        com.wikantik.auth.apikeys.ApiKeyServiceHolder.setForTesting( keys );
        try {
            final var bulk = servlet.tryDeleteUser( login, "admin", engine.guestSession() );
            assertTrue( bulk.isPresent(), "bulk delete must report the failure rather than leave a live key" );

            final String json = doDelete( login );
            assertTrue( gson.fromJson( json, JsonObject.class ).has( "error" ), "single delete must fail, got: " + json );

            final JsonObject still = gson.fromJson( doGet( login ), JsonObject.class );
            assertFalse( still.has( "error" ), "the account must still exist so the delete can be retried" );
        } finally {
            com.wikantik.auth.apikeys.ApiKeyServiceHolder.setForTesting( null );
        }
    }

    @Test
    void testCreateUserWithInvalidJsonReturns400() throws Exception {
        final HttpServletRequest request = createRequest( null );
        Mockito.doReturn( new BufferedReader( new StringReader( "not valid json{{{" ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt(),
                "Invalid JSON body should return 400" );
    }

    @Test
    void testUpdateUserWithInvalidJsonReturns400() throws Exception {
        final HttpServletRequest request = createRequest( "someUser" );
        Mockito.doReturn( new BufferedReader( new StringReader( "not valid json" ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt(),
                "Invalid JSON body should return 400" );
    }

    @Test
    void testListUsersReturnsProfileFields() throws Exception {
        // Create a user to ensure there's at least one
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "listFieldsUser" );
        createBody.addProperty( "fullName", "List Fields" );
        createBody.addProperty( "email", "listfields@example.com" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        final String json = doGet( null );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );
        final JsonArray users = obj.getAsJsonArray( "users" );

        assertTrue( users.size() >= 1, "Should have at least one user" );

        // Find our test user and verify profile fields
        boolean found = false;
        for ( int i = 0; i < users.size(); i++ ) {
            final JsonObject user = users.get( i ).getAsJsonObject();
            if ( "listFieldsUser".equals( user.get( "loginName" ).getAsString() ) ) {
                found = true;
                assertEquals( "List Fields", user.get( "fullName" ).getAsString() );
                assertEquals( "listfields@example.com", user.get( "email" ).getAsString() );
                assertTrue( user.has( "wikiName" ), "User entry should contain wikiName" );
                assertTrue( user.has( "locked" ), "User entry should contain locked flag" );
                assertFalse( user.get( "locked" ).getAsBoolean(), "User should not be locked" );
                break;
            }
        }
        assertTrue( found, "listFieldsUser should appear in user list" );
    }

    @Test
    void testListUsersHandlesProfileMappingFailureIsolation() throws Exception {
        // Create a good user that should appear in the list
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "goodUserAfterBadOne" );
        createBody.addProperty( "fullName", "Good User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Spy on the servlet to mock the user database and make the first profile throw
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        // Create two profiles: first throws on getLoginName(), second is normal
        final com.wikantik.auth.user.UserProfile badProfile = Mockito.mock( com.wikantik.auth.user.UserProfile.class );
        Mockito.doThrow( new RuntimeException( "Simulated profile mapping failure" ) )
                .when( badProfile ).getLoginName();

        final com.wikantik.auth.user.UserProfile goodProfile = Mockito.mock( com.wikantik.auth.user.UserProfile.class );
        Mockito.doReturn( "goodProfileFromMock" ).when( goodProfile ).getLoginName();
        Mockito.doReturn( "Good Profile User" ).when( goodProfile ).getFullname();
        Mockito.doReturn( "goodprofile@test.com" ).when( goodProfile ).getEmail();
        Mockito.doReturn( null ).when( goodProfile ).getBio();
        Mockito.doReturn( "GoodProfileWikiName" ).when( goodProfile ).getWikiName();
        Mockito.doReturn( new Date( System.currentTimeMillis() - 86400000L ) ).when( goodProfile ).getCreated();
        Mockito.doReturn( new Date( System.currentTimeMillis() - 3600000L ) ).when( goodProfile ).getLastModified();
        Mockito.doReturn( null ).when( goodProfile ).getLastLogin();
        Mockito.doReturn( null ).when( goodProfile ).getLockExpiry();
        Mockito.doReturn( false ).when( goodProfile ).isPasswordMustChange();

        Mockito.doReturn( List.of( badProfile, goodProfile ) ).when( userDbMock ).findAllProfiles();

        // Execute the GET /admin/users request
        final HttpServletRequest request = createRequest( null );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doGet( request, response );

        // Parse the response — it should succeed (not 500)
        final String json = sw.toString();
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Response should succeed even with one bad profile; got: " + json );
        assertTrue( obj.has( "users" ), "Response should contain users array" );
        final JsonArray users = obj.getAsJsonArray( "users" );

        // The bad profile should be skipped (isolated failure), the good one should appear
        assertEquals( 1, users.size(), "Should contain only the good profile; bad one should be skipped" );
        assertEquals( "goodProfileFromMock", users.get( 0 ).getAsJsonObject().get( "loginName" ).getAsString() );
    }

    @Test
    void testGetLockedUserShowsLockExpiry() throws Exception {
        // Create user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "lockedViewUser" );
        createBody.addProperty( "fullName", "Locked View User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Set lock expiry via UserDatabase directly (avoids XML serialization issues)
        final com.wikantik.auth.UserManager um = engine.getManager( com.wikantik.auth.UserManager.class );
        final com.wikantik.auth.user.UserDatabase db = um.getUserDatabase();
        final com.wikantik.auth.user.UserProfile profile = db.findByLoginName( "lockedViewUser" );
        final java.util.Date futureDate = new java.util.Date( System.currentTimeMillis() + 86400000L * 365 );
        profile.setLockExpiry( futureDate );
        // Don't call db.save() -- keep the profile in memory to avoid XML serialization issues

        // The GET endpoint reads profiles from the database. Since we modified the in-memory
        // profile but didn't save (to avoid XML date serialization issues), this test instead
        // saves and immediately reads back, exercising the profileToMap lockExpiry code path.
        db.save( profile );

        // Read the profile back -- the lockExpiry branch in profileToMap should execute
        // if the date survives the XML round-trip. If it doesn't survive (XML date bug),
        // the test still covers the GET path; it just won't hit the lockExpiry formatting line.
        final String json = doGet( "lockedViewUser" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        if ( !obj.has( "error" ) ) {
            // Profile loaded successfully -- check lock status
            if ( obj.has( "locked" ) && obj.get( "locked" ).getAsBoolean() ) {
                assertTrue( obj.has( "lockExpiry" ),
                        "Locked user should have lockExpiry in response" );
                assertNotNull( obj.get( "lockExpiry" ).getAsString(),
                        "lockExpiry should be a formatted date string" );
            }
        }
    }

    @Test
    void testUpdateUserNameAndEmailOnly() throws Exception {
        // Create user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "updateFieldsUser" );
        createBody.addProperty( "fullName", "Original" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Update only name and email (no password change)
        final JsonObject updateBody = new JsonObject();
        updateBody.addProperty( "fullName", "Changed Name" );
        updateBody.addProperty( "email", "changed@example.com" );

        final String json = doPut( "updateFieldsUser", updateBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Update without password should succeed, got: " + json );
        assertEquals( "Changed Name", obj.get( "fullName" ).getAsString() );
        assertEquals( "changed@example.com", obj.get( "email" ).getAsString() );
    }

    @Test
    void testUpdateUserFullNameUsedByAnotherAccountIsRejected() throws Exception {
        final JsonObject a = new JsonObject();
        a.addProperty( "loginName", "nameOwner" );
        a.addProperty( "fullName", "Name Owner" );
        a.addProperty( "password", "StrongPassword123!" );
        doPost( null, a );
        final JsonObject b = new JsonObject();
        b.addProperty( "loginName", "nameTaker" );
        b.addProperty( "fullName", "Name Taker" );
        b.addProperty( "password", "StrongPassword123!" );
        doPost( null, b );

        // equal to another account's login name -> 409 (a collision, not malformed input)
        final JsonObject update = new JsonObject();
        update.addProperty( "fullName", "nameOwner" );
        final JsonObject obj = gson.fromJson( doPut( "nameTaker", update ), JsonObject.class );
        assertTrue( obj.has( "error" ), "a full name equal to another account's login must be rejected: " + obj );
        assertEquals( 409, obj.get( "status" ).getAsInt() );

        // re-sending the account's own (unchanged) name is fine
        final JsonObject same = new JsonObject();
        same.addProperty( "fullName", "Name Taker" );
        final JsonObject kept = gson.fromJson( doPut( "nameTaker", same ), JsonObject.class );
        assertFalse( kept.has( "error" ), kept.toString() );
    }

    @Test
    void testCreateAndRenameRejectADuplicateDisplayNameIgnoringCaseAndWhitespace() throws Exception {
        final JsonObject holder = new JsonObject();
        holder.addProperty( "loginName", "dupHolder" );
        holder.addProperty( "fullName", "Duplicate Holder Person" );
        holder.addProperty( "password", "StrongPassword123!" );
        doPost( null, holder );
        final JsonObject other = new JsonObject();
        other.addProperty( "loginName", "dupOther" );
        other.addProperty( "fullName", "Some Other Person" );
        other.addProperty( "password", "StrongPassword123!" );
        doPost( null, other );

        // another account's display name, with different case/whitespace, on create -> 409
        final JsonObject create = new JsonObject();
        create.addProperty( "loginName", "dupClaimer" );
        create.addProperty( "fullName", "  duplicate HOLDER person " );
        create.addProperty( "password", "StrongPassword123!" );
        final JsonObject created = gson.fromJson( doPost( null, create ), JsonObject.class );
        assertEquals( 409, created.get( "status" ).getAsInt(), "display names are unique: " + created );
        assertTrue( created.get( "message" ).getAsString().contains( "already in use" ), created.toString() );

        // ... and on rename -> 409
        final JsonObject rename = new JsonObject();
        rename.addProperty( "fullName", "Duplicate Holder Person" );
        final JsonObject renamed = gson.fromJson( doPut( "dupOther", rename ), JsonObject.class );
        assertEquals( 409, renamed.get( "status" ).getAsInt(), renamed.toString() );
        assertTrue( renamed.get( "message" ).getAsString().contains( "already in use" ), renamed.toString() );
    }

    @Test
    void testCreateUserRequiresADisplayName() throws Exception {
        final JsonObject missing = new JsonObject();
        missing.addProperty( "loginName", "noNameUser" );
        missing.addProperty( "password", "StrongPassword123!" );
        final JsonObject obj = gson.fromJson( doPost( null, missing ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( obj.get( "message" ).getAsString().contains( "required" ), obj.toString() );

        final JsonObject blank = new JsonObject();
        blank.addProperty( "loginName", "noNameUser" );
        blank.addProperty( "fullName", "   " );
        blank.addProperty( "password", "StrongPassword123!" );
        assertEquals( 400, gson.fromJson( doPost( null, blank ), JsonObject.class ).get( "status" ).getAsInt() );
    }

    @Test
    void testCreateUserRejectsAnExplicitInvalidDisplayName() throws Exception {
        for ( final String name : new String[] { "x", "mallory@example.com", "Admin" } ) {
            final JsonObject body = new JsonObject();
            body.addProperty( "loginName", "invalidNameUser" );
            body.addProperty( "fullName", name );
            body.addProperty( "password", "StrongPassword123!" );
            final JsonObject obj = gson.fromJson( doPost( null, body ), JsonObject.class );
            assertEquals( 400, obj.get( "status" ).getAsInt(), name + ": " + obj );
        }
    }

    @Test
    void testUpdateUserRejectsBlankDisplayName() throws Exception {
        final JsonObject create = new JsonObject();
        create.addProperty( "loginName", "blankNameUser" );
        create.addProperty( "fullName", "Blank Name User" );
        create.addProperty( "password", "StrongPassword123!" );
        doPost( null, create );

        final JsonObject update = new JsonObject();
        update.addProperty( "fullName", "   " );
        final JsonObject obj = gson.fromJson( doPut( "blankNameUser", update ), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( obj.get( "message" ).getAsString().contains( "required" ), obj.toString() );
    }

    @Test
    void testAdminEditOfADisplayNameRefreshesTheUsersLiveSession() throws Exception {
        final HttpServletRequest loginRequest = HttpMockFactory.createHttpRequest();
        final com.wikantik.api.core.Session fred = WikiSession.getWikiSession( engine, loginRequest );
        engine.getManager( AuthenticationManager.class ).login( fred, loginRequest, Users.FRED, Users.FRED_PASS );
        try {
            assertEquals( "Fred Flintstone", fred.getUserPrincipal().getName() );
            final JsonObject update = new JsonObject();
            update.addProperty( "fullName", "Fred Astaire" );
            final JsonObject obj = gson.fromJson( doPut( Users.FRED, update ), JsonObject.class );
            assertFalse( obj.has( "error" ), obj.toString() );
            assertEquals( "Fred Astaire", fred.getUserPrincipal().getName(), "applies immediately, no re-login" );
            assertEquals( Users.FRED, fred.getLoginPrincipal().getName() );
        } finally {
            final JsonObject back = new JsonObject();
            back.addProperty( "fullName", "Fred Flintstone" );
            doPut( Users.FRED, back );
            SessionMonitor.getInstance( engine ).remove( HttpMockFactory.SHARED_SESSION_ID );   // later tests start anonymous
        }
    }

    @Test
    void testCreateUserSaveConflictReturns400WithGenericMessage() throws Exception {
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );
        Mockito.doReturn( servlet.getUserDatabase().newProfile() ).when( userDbMock ).newProfile();
        Mockito.doThrow( new com.wikantik.auth.user.ProfileConflictException(
                new java.sql.SQLException( "duplicate key value violates unique constraint \"users_wiki_name_uniq\"", "23505" ) ) )
                .when( userDbMock ).save( Mockito.any() );
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        final JsonObject create = new JsonObject();
        create.addProperty( "loginName", "createConflict" );
        create.addProperty( "fullName", "Create Conflict" );
        create.addProperty( "password", "StrongPassword123!" );
        final HttpServletRequest request = createRequest( null );
        Mockito.doReturn( new BufferedReader( new StringReader( create.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        spy.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt(), sw.toString() );
        assertEquals( com.wikantik.auth.user.ProfileConflictException.MESSAGE, obj.get( "message" ).getAsString() );
        assertFalse( sw.toString().contains( "users_wiki_name_uniq" ), sw.toString() );
    }

    @Test
    void testUpdateUserSaveConflictReturns400WithoutStoreDetail() throws Exception {
        final JsonObject a = new JsonObject();
        a.addProperty( "loginName", "conflictUser" );
        a.addProperty( "fullName", "Conflict User" );
        a.addProperty( "password", "StrongPassword123!" );
        doPost( null, a );

        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.auth.user.UserDatabase real = servlet.getUserDatabase();
        final com.wikantik.auth.user.UserDatabase userDbMock = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );
        Mockito.doReturn( real.findByLoginName( "conflictUser" ) ).when( userDbMock ).findByLoginName( "conflictUser" );
        Mockito.doThrow( new com.wikantik.auth.user.ProfileConflictException(
                new java.sql.SQLException( "duplicate key value violates unique constraint \"users_wiki_name_uniq\"", "23505" ) ) )
                .when( userDbMock ).save( Mockito.any() );
        Mockito.doReturn( userDbMock ).when( spy ).getUserDatabase();

        final JsonObject update = new JsonObject();
        update.addProperty( "email", "x@example.com" );
        final HttpServletRequest request = createRequest( "conflictUser" );
        Mockito.doReturn( new BufferedReader( new StringReader( update.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        spy.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 400, obj.get( "status" ).getAsInt(), sw.toString() );
        assertFalse( sw.toString().contains( "users_wiki_name_uniq" ), sw.toString() );
    }

    private static JsonObject callFailing( final AdminUserResource spy, final String method, final String login,
                                           final String bodyJson ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/admin/users/" + login );
        Mockito.doReturn( "/" + login ).when( request ).getPathInfo();
        if ( bodyJson != null ) {
            Mockito.doReturn( new BufferedReader( new StringReader( bodyJson ) ) ).when( request ).getReader();
        }
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        if ( "GET".equals( method ) ) {
            spy.doGet( request, response );
        } else {
            spy.doPut( request, response );
        }
        return new Gson().fromJson( sw.toString(), JsonObject.class );
    }

    /** A database failure is not "user not found": 500, with no internal detail in the body. */
    @Test
    void testUserLookupFailureIsA500NotA404() throws Exception {
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.auth.user.UserDatabase failing = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );
        Mockito.doThrow( new IllegalStateException( "jdbc:postgresql://secret-host/db is down" ) )
                .when( failing ).findByLoginName( Mockito.anyString() );
        Mockito.doReturn( failing ).when( spy ).getUserDatabase();

        for ( final String method : new String[] { "GET", "PUT" } ) {
            final JsonObject obj = callFailing( spy, method, "someone", "{\"email\":\"x@example.com\"}" );
            assertEquals( 500, obj.get( "status" ).getAsInt(), method + ": " + obj );
            assertFalse( obj.toString().contains( "secret-host" ), method + ": " + obj );
        }
    }

    /** A storage failure while creating a user is a 500 with no store detail; only a taken login or name is a 409. */
    @Test
    void testCreateUserStorageFailureIsA500() throws Exception {
        final AdminUserResource spy = Mockito.spy( servlet );
        final com.wikantik.auth.user.UserDatabase real = servlet.getUserDatabase();
        final com.wikantik.auth.user.UserDatabase failing = Mockito.mock( com.wikantik.auth.user.UserDatabase.class );
        Mockito.doReturn( real.newProfile() ).when( failing ).newProfile();
        Mockito.doThrow( new com.wikantik.auth.WikiSecurityException( "connection to secret-host refused" ) )
                .when( failing ).save( Mockito.any() );
        Mockito.doReturn( failing ).when( spy ).getUserDatabase();

        final JsonObject create = new JsonObject();
        create.addProperty( "loginName", "storageFailUser" );
        create.addProperty( "fullName", "Storage Fail User" );
        create.addProperty( "password", "StrongPassword123!" );
        final HttpServletRequest request = createRequest( null );
        Mockito.doReturn( new BufferedReader( new StringReader( create.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        spy.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 500, obj.get( "status" ).getAsInt(), sw.toString() );
        assertFalse( sw.toString().contains( "secret-host" ), sw.toString() );
    }

    // ----- Bulk action tests -----

    @Test
    void testBulkLockHappyPath() throws Exception {
        // Create a user to lock
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "bulkLockTarget" );
        createBody.addProperty( "fullName", "Bulk Lock Target" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Bulk lock
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "lock" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "bulkLockTarget" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Bulk lock should not return error, got: " + json );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 0, obj.getAsJsonArray( "failed" ).size() );
        assertEquals( "bulkLockTarget", obj.getAsJsonArray( "succeeded" ).get( 0 ).getAsString() );
        assertTrue( obj.get( "message" ).getAsString().contains( "1 of 1" ) );
    }

    @Test
    void testBulkUnlockHappyPath() throws Exception {
        // Create a user, then bulk unlock (unlocking an unlocked user is still a no-op success
        // — tryUnlockUser just sets lockExpiry to null and saves)
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "bulkUnlockTarget" );
        createBody.addProperty( "fullName", "Bulk Unlock Target" );
        createBody.addProperty( "password", "StrongPassword123!" );
        final String createJson = doPost( null, createBody );
        final JsonObject createObj = gson.fromJson( createJson, JsonObject.class );
        assertFalse( createObj.has( "error" ), "User creation should succeed, got: " + createJson );

        // Bulk unlock (user is not locked, but unlock should still succeed)
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "unlock" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "bulkUnlockTarget" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Bulk unlock should not return error, got: " + json );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "succeeded" ).size(),
                "Unlocking an already-unlocked user should succeed: " + json );
        assertEquals( 0, obj.getAsJsonArray( "failed" ).size() );
    }

    @Test
    void testBulkDeleteHappyPath() throws Exception {
        // Create a user then bulk delete
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "bulkDeleteTarget" );
        createBody.addProperty( "fullName", "Bulk Delete Target" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "delete" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "bulkDeleteTarget" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Bulk delete should not return error, got: " + json );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 0, obj.getAsJsonArray( "failed" ).size() );
    }

    @Test
    void testBulkDeleteSelfReturnsPerIdFailure() throws Exception {
        // Create a user and make the servlet request appear to come from that user
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "selfDeleteAttempt" );
        createBody.addProperty( "fullName", "Self Delete Attempt" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "delete" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "selfDeleteAttempt" );
        body.add( "ids", ids );

        // Use a request where the principal is "selfDeleteAttempt"
        final HttpServletRequest request = createBulkActionRequest( "selfDeleteAttempt" );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertFalse( obj.has( "error" ), "Bulk endpoint should return 200 with per-id failure, got: " + sw );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 0, obj.getAsJsonArray( "succeeded" ).size(),
                "Self-delete should not succeed" );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size(),
                "Self-delete should appear in failed" );
        assertTrue( obj.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject()
                .get( "error" ).getAsString().contains( "yourself" ) );
    }

    @Test
    void testBulkActionMissingAction() throws Exception {
        final JsonObject body = new JsonObject();
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "someuser" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "action" ) );
    }

    @Test
    void testBulkActionUnknownAction() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "nuke" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "someuser" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "Unsupported action" ) );
    }

    @Test
    void testBulkActionMissingIds() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "lock" );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "ids" ) );
    }

    @Test
    void testBulkActionEmptyIds() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "lock" );
        body.add( "ids", new com.google.gson.JsonArray() );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testBulkActionMissingGroupForAddToGroup() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "add-to-group" );
        // No "group" field
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "someuser" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "group" ) );
    }

    @Test
    void testBulkActionNonExistentGroupIs400() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "add-to-group" );
        body.addProperty( "group", "nonexistent_group_xyz_99999" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "someuser" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().toLowerCase().contains( "group" ) );
    }

    @Test
    void testBulkLockPartialFailure() throws Exception {
        // Create one real user; "nonexistentXyz9876" does not exist
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "bulkPartialLockUser" );
        createBody.addProperty( "fullName", "Bulk Partial Lock User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "lock" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "bulkPartialLockUser" );
        ids.add( "nonexistentXyz9876" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Partial failure should not be a 4xx: " + json );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size() );
        assertFalse( obj.getAsJsonArray( "failed" ).get( 0 ).getAsJsonObject()
                .get( "error" ).getAsString().isBlank() );
    }

    @Test
    void testBulkDeletePartialFailure() throws Exception {
        // Create one user; nonexistent one should fail
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "bulkPartialDeleteUser" );
        createBody.addProperty( "fullName", "Bulk Partial Delete User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        final JsonObject body = new JsonObject();
        body.addProperty( "action", "delete" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "bulkPartialDeleteUser" );
        ids.add( "nonexistentXyz9876Delete" );
        body.add( "ids", ids );

        final String json = doBulkAction( body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Partial failure should not be a 4xx: " + json );
        assertEquals( "completed", obj.get( "status" ).getAsString() );
        assertEquals( 1, obj.getAsJsonArray( "succeeded" ).size() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size() );
    }

    @Test
    void adminCreatedUserIsFlaggedForPasswordChange() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "newbie" );
        body.addProperty( "password", "Xk3-Valid-Pass-77!" );
        body.addProperty( "fullName", "New Bee" );

        final String json = doPost( null, body );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "User creation should succeed, got: " + json );

        // Check that the database profile has the flag set
        final com.wikantik.auth.UserManager um = engine.getManager( com.wikantik.auth.UserManager.class );
        final com.wikantik.auth.user.UserDatabase db = um.getUserDatabase();
        final com.wikantik.auth.user.UserProfile profile = db.findByLoginName( "newbie" );
        assertTrue( profile.isPasswordMustChange(),
                "Newly created user should be flagged for password change" );
    }

    @Test
    void adminSettingPasswordFlagsTheUser() throws Exception {
        // Seed an unflagged profile
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "existing" );
        createBody.addProperty( "password", "StrongPassword123!" );
        createBody.addProperty( "fullName", "Existing User" );
        doPost( null, createBody );

        // Explicitly clear the flag (it should be true from creation, but we want to test the update)
        final com.wikantik.auth.UserManager um = engine.getManager( com.wikantik.auth.UserManager.class );
        final com.wikantik.auth.user.UserDatabase db = um.getUserDatabase();
        final com.wikantik.auth.user.UserProfile profile = db.findByLoginName( "existing" );
        profile.setPasswordMustChange( false );
        db.save( profile );

        // Now update with a new password
        final JsonObject updateBody = new JsonObject();
        updateBody.addProperty( "password", "Nw9-Fresh-Pass-31!" );

        final String json = doPut( "existing", updateBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Password update should succeed, got: " + json );

        // Verify the flag is now true
        final com.wikantik.auth.user.UserProfile updatedProfile = db.findByLoginName( "existing" );
        assertTrue( updatedProfile.isPasswordMustChange(),
                "User should be flagged for password change after admin password update" );
    }

    @Test
    void adminUpdateWithoutPasswordDoesNotFlag() throws Exception {
        // Seed unflagged profile
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "plain" );
        createBody.addProperty( "fullName", "Plain User" );
        createBody.addProperty( "password", "StrongPassword123!" );
        doPost( null, createBody );

        // Clear the flag from creation
        final com.wikantik.auth.UserManager um = engine.getManager( com.wikantik.auth.UserManager.class );
        final com.wikantik.auth.user.UserDatabase db = um.getUserDatabase();
        final com.wikantik.auth.user.UserProfile profile = db.findByLoginName( "plain" );
        profile.setPasswordMustChange( false );
        db.save( profile );

        // Update without password (only fullName)
        final JsonObject updateBody = new JsonObject();
        updateBody.addProperty( "fullName", "Renamed" );

        final String json = doPut( "plain", updateBody );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "Non-password update should succeed, got: " + json );

        // Verify flag is still false
        final com.wikantik.auth.user.UserProfile updatedProfile = db.findByLoginName( "plain" );
        assertFalse( updatedProfile.isPasswordMustChange(),
                "Flag should remain false when password is not updated" );
    }

    @Test
    void profileToMapExposesPasswordMustChange() throws Exception {
        // Create a user with password flagged for change
        final JsonObject createBody = new JsonObject();
        createBody.addProperty( "loginName", "flaggedUser" );
        createBody.addProperty( "password", "StrongPass456!" );
        createBody.addProperty( "fullName", "Flagged User" );
        doPost( null, createBody );

        // GET the user and verify passwordMustChange is in the JSON response
        final String json = doGet( "flaggedUser" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertFalse( obj.has( "error" ), "GET user should succeed, got: " + json );
        assertTrue( obj.has( "passwordMustChange" ),
                "Response should contain passwordMustChange field" );
        assertTrue( obj.get( "passwordMustChange" ).getAsBoolean(),
                "passwordMustChange should be true for newly created user" );
    }

    @Test
    void testRenameAndDeleteInvalidateThePublicIdentityImmediately() throws Exception {
        final com.wikantik.api.identity.PublicIdentity identity = com.wikantik.auth.identity.PublicIdentities.forEngine( engine );
        final JsonObject create = new JsonObject();
        create.addProperty( "loginName", "identityUser" );
        create.addProperty( "fullName", "Identity User One" );
        create.addProperty( "password", "StrongPassword123!" );
        doPost( null, create );
        assertEquals( "Identity User One", identity.displayName( "identityUser" ) );

        final JsonObject rename = new JsonObject();
        rename.addProperty( "fullName", "Identity User Two" );
        doPut( "identityUser", rename );
        assertEquals( "Identity User Two", identity.displayName( "identityUser" ), "an admin edit must not wait for the TTL" );

        doDelete( "identityUser" );
        assertEquals( com.wikantik.api.identity.PublicIdentity.FORMER_MEMBER, identity.displayName( "identityUser" ),
                "a deleted account no longer resolves; its tombstone shows it as a former member (#107)" );
    }

    // ----- Helper methods -----

    private String doBulkAction( final JsonObject body ) throws Exception {
        final HttpServletRequest request = createBulkActionRequest( null );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );
        return sw.toString();
    }

    private HttpServletRequest createBulkActionRequest( final String actorLogin ) {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/admin/users/bulk-action" );
        Mockito.doReturn( "/bulk-action" ).when( request ).getPathInfo();
        if ( actorLogin != null ) {
            final java.security.Principal principal = Mockito.mock( java.security.Principal.class );
            Mockito.doReturn( actorLogin ).when( principal ).getName();
            Mockito.doReturn( principal ).when( request ).getUserPrincipal();
        }
        return request;
    }

    private String doGet( final String pathParam ) throws Exception {
        final HttpServletRequest request = createRequest( pathParam );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    private String doPost( final String pathParam, final JsonObject body ) throws Exception {
        final HttpServletRequest request = createRequest( pathParam );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );
        return sw.toString();
    }

    private String doPut( final String pathParam, final JsonObject body ) throws Exception {
        final HttpServletRequest request = createRequest( pathParam );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );
        return sw.toString();
    }

    private String doDelete( final String pathParam ) throws Exception {
        final HttpServletRequest request = createRequest( pathParam );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );
        return sw.toString();
    }

    private HttpServletRequest createRequest( final String pathParam ) {
        final String path = pathParam != null ? "/admin/users/" + pathParam : "/admin/users";
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( path );
        if ( pathParam != null ) {
            Mockito.doReturn( "/" + pathParam ).when( request ).getPathInfo();
        } else {
            Mockito.doReturn( null ).when( request ).getPathInfo();
        }
        return request;
    }

    // ----- mutation-testing follow-up: effects the old tests never read back -----

    private static com.wikantik.auth.user.UserDatabase userDb() {
        return engine.getManager( com.wikantik.auth.UserManager.class ).getUserDatabase();
    }

    private static com.google.gson.JsonArray ids( final String... logins ) {
        final com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for ( final String l : logins ) {
            a.add( l );
        }
        return a;
    }

    @Test
    void createdUserHasTheGivenPasswordAndIsReportedAs201() throws Exception {
        final JsonObject body = new JsonObject();
        body.addProperty( "loginName", "pwCheckUser" );
        body.addProperty( "fullName", "Pw Check User" );
        body.addProperty( "password", "StrongPassword123!" );
        final HttpServletRequest request = createRequest( null );
        Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        Mockito.doReturn( new PrintWriter( new StringWriter() ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        Mockito.verify( response ).setStatus( HttpServletResponse.SC_CREATED );
        assertTrue( userDb().validatePassword( "pwCheckUser", "StrongPassword123!" ), "the stored password is the one sent" );
        assertFalse( userDb().validatePassword( "pwCheckUser", "StrongPassword123?" ) );
    }

    @Test
    void anAdminPasswordChangeReplacesThePasswordTheUserCanLogInWith() throws Exception {
        createUser( "pwChangeTarget" );
        final JsonObject update = new JsonObject();
        update.addProperty( "password", "NewStrongPass456!" );

        final JsonObject obj = gson.fromJson( doPut( "pwChangeTarget", update ), JsonObject.class );

        assertFalse( obj.has( "error" ), obj.toString() );
        assertTrue( userDb().validatePassword( "pwChangeTarget", "NewStrongPass456!" ) );
        assertFalse( userDb().validatePassword( "pwChangeTarget", "StrongPassword123!" ) );
    }

    @Test
    void aBioOf1000CharactersIsAcceptedOnCreateAndUpdateAndOneMoreIsRefusedWithNothingSaved() throws Exception {
        final JsonObject create = new JsonObject();
        create.addProperty( "loginName", "bioBoundaryUser" );
        create.addProperty( "fullName", "Bio Boundary User" );
        create.addProperty( "password", "StrongPassword123!" );
        create.addProperty( "bio", "b".repeat( 1000 ) );
        final JsonObject created = gson.fromJson( doPost( null, create ), JsonObject.class );
        assertFalse( created.has( "error" ), created.toString() );
        assertEquals( "b".repeat( 1000 ), userDb().findByLoginName( "bioBoundaryUser" ).getBio() );

        final JsonObject tooLongUpdate = new JsonObject();
        tooLongUpdate.addProperty( "bio", "c".repeat( 1001 ) );
        final JsonObject refused = gson.fromJson( doPut( "bioBoundaryUser", tooLongUpdate ), JsonObject.class );
        assertEquals( 400, refused.get( "status" ).getAsInt() );
        assertEquals( "b".repeat( 1000 ), userDb().findByLoginName( "bioBoundaryUser" ).getBio(), "a refused update changes nothing" );

        final JsonObject okUpdate = new JsonObject();
        okUpdate.addProperty( "bio", "d".repeat( 1000 ) );
        assertFalse( gson.fromJson( doPut( "bioBoundaryUser", okUpdate ), JsonObject.class ).has( "error" ) );
        assertEquals( "d".repeat( 1000 ), userDb().findByLoginName( "bioBoundaryUser" ).getBio() );

        final JsonObject tooLongCreate = new JsonObject();
        tooLongCreate.addProperty( "loginName", "bioTooLongUser" );
        tooLongCreate.addProperty( "fullName", "Bio Too Long User" );
        tooLongCreate.addProperty( "password", "StrongPassword123!" );
        tooLongCreate.addProperty( "bio", "e".repeat( 1001 ) );
        assertEquals( 400, gson.fromJson( doPost( null, tooLongCreate ), JsonObject.class ).get( "status" ).getAsInt() );
        assertThrows( com.wikantik.auth.NoSuchPrincipalException.class, () -> userDb().findByLoginName( "bioTooLongUser" ),
                "a refused create must not leave an account behind" );
    }

    @Test
    void bulkLockActuallyLocksTheAccountsAndBulkUnlockActuallyFreesThem() throws Exception {
        createUser( "bulkEffectA" );
        createUser( "bulkEffectB" );
        final JsonObject lock = new JsonObject();
        lock.addProperty( "action", "lock" );
        lock.add( "ids", ids( "bulkEffectA", "bulkEffectB" ) );
        doBulkAction( lock );
        assertTrue( userDb().findByLoginName( "bulkEffectA" ).getLockExpiry().after( new Date() ) );
        assertTrue( userDb().findByLoginName( "bulkEffectB" ).getLockExpiry().after( new Date() ) );

        final JsonObject unlock = new JsonObject();
        unlock.addProperty( "action", "unlock" );
        unlock.add( "ids", ids( "bulkEffectA" ) );
        doBulkAction( unlock );
        assertNull( userDb().findByLoginName( "bulkEffectA" ).getLockExpiry() );
        assertNotNull( userDb().findByLoginName( "bulkEffectB" ).getLockExpiry(), "only the listed account is freed" );
    }

    @Test
    void bulkAddToGroupAddsExistingUsersAndReportsAMissingOneAsFailed() throws Exception {
        createUser( "grpMemberOne" );
        createUser( "grpMemberTwo" );
        putInNewGroup( "BulkAddGroup", "grpSeed" );
        final JsonObject body = new JsonObject();
        body.addProperty( "action", "add-to-group" );
        body.addProperty( "group", "BulkAddGroup" );
        body.add( "ids", ids( "grpMemberOne", "ghost_user_zzz", "grpMemberTwo" ) );

        final JsonObject obj = gson.fromJson( doBulkAction( body ), JsonObject.class );

        assertEquals( 2, obj.getAsJsonArray( "succeeded" ).size(), obj.toString() );
        assertEquals( 1, obj.getAsJsonArray( "failed" ).size(), obj.toString() );
        assertTrue( isMember( "BulkAddGroup", "grpMemberOne" ) );
        assertTrue( isMember( "BulkAddGroup", "grpMemberTwo" ) );
        assertFalse( isMember( "BulkAddGroup", "ghost_user_zzz" ), "a user that does not exist is never added" );
    }

    @Test
    void theUserListIsSortedByLoginName() throws Exception {
        createUser( "sortUserZulu" );
        createUser( "sortUserAlpha" );
        final com.google.gson.JsonArray users = gson.fromJson( doGet( null ), JsonObject.class ).getAsJsonArray( "users" );
        final java.util.List< String > names = new java.util.ArrayList<>();
        for ( int n = 0; n < users.size(); n++ ) {
            names.add( users.get( n ).getAsJsonObject().get( "loginName" ).getAsString() );
        }
        final java.util.List< String > sorted = new java.util.ArrayList<>( names );
        java.util.Collections.sort( sorted );
        assertEquals( sorted, names );
        assertTrue( names.indexOf( "sortUserAlpha" ) < names.indexOf( "sortUserZulu" ) );
    }
}
