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
import com.google.gson.JsonObject;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiEngine;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Characterizes the paths of {@link AdminUserResource} that {@link AdminUserResourceTest} cannot reach on the plain
 * test engine: lock/unlock through the audited lifecycle service, store failures on each verb, and the failure
 * statuses of list/create.
 */
class AdminUserResourceLifecycleTest {

    private static TestEngine engine;
    private final Gson gson = new Gson();
    private AdminUserResource servlet;
    private AuditService audit;

    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        audit = Mockito.mock( AuditService.class );
        final WikiEngine spyEngine = Mockito.spy( engine );
        Mockito.doReturn( audit ).when( spyEngine ).getAuditService();
        servlet = Mockito.spy( RestTestSupport.initServlet( AdminUserResource::new, spyEngine ) );
    }

    private String create( final String login ) throws Exception {
        final JsonObject b = new JsonObject();
        b.addProperty( "loginName", login );
        b.addProperty( "fullName", "Lifecycle " + login );
        b.addProperty( "password", "StrongPassword123!" );
        return call( "POST", null, b );
    }

    private String call( final String method, final String pathParam, final JsonObject body ) throws Exception {
        final String path = pathParam != null ? "/admin/users/" + pathParam : "/admin/users";
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( path );
        Mockito.doReturn( pathParam != null ? "/" + pathParam : null ).when( request ).getPathInfo();
        if ( body != null ) {
            Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        }
        final java.security.Principal actor = Mockito.mock( java.security.Principal.class );
        Mockito.doReturn( "lifecycleActor" ).when( actor ).getName();
        Mockito.doReturn( actor ).when( request ).getUserPrincipal();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        switch ( method ) {
            case "GET" -> servlet.doGet( request, response );
            case "POST" -> servlet.doPost( request, response );
            default -> throw new IllegalArgumentException( method );
        }
        return sw.toString();
    }

    private JsonObject json( final String s ) {
        return gson.fromJson( s, JsonObject.class );
    }

    private List< AuditEntry > recorded() {
        final ArgumentCaptor< AuditEntry > c = ArgumentCaptor.forClass( AuditEntry.class );
        Mockito.verify( audit, Mockito.atLeastOnce() ).record( c.capture() );
        return c.getAllValues();
    }

    @Test
    void indefiniteLockAndUnlockGoThroughTheAuditedLifecycleService() throws Exception {
        create( "lcIndef" );

        final JsonObject locked = json( call( "POST", "lcIndef/lock", new JsonObject() ) );
        assertTrue( locked.get( "locked" ).getAsBoolean(), locked.toString() );
        assertNotNull( servlet.getUserDatabase().findByLoginName( "lcIndef" ).getLockExpiry() );
        assertFalse( recorded().isEmpty(), "the lock must be audited" );

        Mockito.clearInvocations( audit );
        final JsonObject unlocked = json( call( "POST", "lcIndef/unlock", new JsonObject() ) );
        assertFalse( unlocked.get( "locked" ).getAsBoolean(), unlocked.toString() );
        assertNull( servlet.getUserDatabase().findByLoginName( "lcIndef" ).getLockExpiry() );
        assertFalse( recorded().isEmpty(), "the unlock must be audited" );
    }

    @Test
    void timedLockGoesThroughTheAuditedLifecycleService() throws Exception {
        create( "lcTimed" );
        final JsonObject body = new JsonObject();
        body.addProperty( "expiry", "2031-01-15" );

        final JsonObject r = json( call( "POST", "lcTimed/lock", body ) );

        assertTrue( r.get( "locked" ).getAsBoolean(), r.toString() );
        assertNotNull( r.get( "lockExpiry" ).getAsString() );
        assertFalse( recorded().isEmpty() );
    }

    @Test
    void lockAndUnlockOfAnUnknownUserAre404WithAuditAvailable() throws Exception {
        final JsonObject lock = json( call( "POST", "lcGhost/lock", new JsonObject() ) );
        assertEquals( 404, lock.get( "status" ).getAsInt(), lock.toString() );
        final JsonObject unlock = json( call( "POST", "lcGhost/unlock", new JsonObject() ) );
        assertEquals( 404, unlock.get( "status" ).getAsInt(), unlock.toString() );
        final JsonObject timed = new JsonObject();
        timed.addProperty( "expiry", "2031-01-15" );
        final JsonObject t = json( call( "POST", "lcGhost/lock", timed ) );
        assertEquals( 404, t.get( "status" ).getAsInt(), t.toString() );
    }

    @Test
    void unexpectedStoreFailureWhileLockingOrUnlockingIsReportedAsServerError() throws Exception {
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        final UserProfile profile = Mockito.mock( UserProfile.class );
        Mockito.doReturn( profile ).when( db ).findByLoginName( "lcBoom" );
        Mockito.doThrow( new IllegalStateException( "disk full" ) ).when( db ).save( Mockito.any() );
        Mockito.doReturn( db ).when( servlet ).getUserDatabase();

        assertEquals( 500, json( call( "POST", "lcBoom/lock", new JsonObject() ) ).get( "status" ).getAsInt() );
        assertEquals( 500, json( call( "POST", "lcBoom/unlock", new JsonObject() ) ).get( "status" ).getAsInt() );
        final JsonObject timed = new JsonObject();
        timed.addProperty( "expiry", "2031-01-15" );
        assertEquals( 500, json( call( "POST", "lcBoom/lock", timed ) ).get( "status" ).getAsInt() );

        // the same failure surfaced through the package API names the cause
        assertEquals( "disk full", servlet.tryLockUser( "lcBoom", "a" ).orElseThrow() );
        assertEquals( "disk full", servlet.tryUnlockUser( "lcBoom", "a" ).orElseThrow() );
    }

    @Test
    void lockingWithoutAnAuditServiceFallsBackToAnInlineSave() throws Exception {
        final WikiEngine noAudit = Mockito.spy( engine );
        Mockito.doReturn( null ).when( noAudit ).getAuditService();
        servlet = Mockito.spy( RestTestSupport.initServlet( AdminUserResource::new, noAudit ) );
        create( "lcInline" );

        assertTrue( servlet.tryLockUser( "lcInline", "a" ).isEmpty() );
        assertEquals( AdminUserResource.INDEFINITE_LOCK_EXPIRY,
                servlet.getUserDatabase().findByLoginName( "lcInline" ).getLockExpiry() );
        assertTrue( servlet.tryUnlockUser( "lcInline", "a" ).isEmpty() );
        assertNull( servlet.getUserDatabase().findByLoginName( "lcInline" ).getLockExpiry() );
        assertEquals( 0, Mockito.mockingDetails( audit ).getInvocations().size() );

        final JsonObject timed = new JsonObject();
        timed.addProperty( "expiry", "2031-01-15" );
        assertTrue( json( call( "POST", "lcInline/lock", timed ) ).get( "locked" ).getAsBoolean() );
        assertNotNull( servlet.getUserDatabase().findByLoginName( "lcInline" ).getLockExpiry() );
    }

    @Test
    void storeFailureOnListIs500() throws Exception {
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        Mockito.doThrow( new WikiSecurityException( "store down" ) ).when( db ).findAllProfiles();
        Mockito.doReturn( db ).when( servlet ).getUserDatabase();

        final JsonObject r = json( call( "GET", null, null ) );

        assertEquals( 500, r.get( "status" ).getAsInt(), r.toString() );
        assertEquals( "Failed to list users", r.get( "message" ).getAsString() );
    }

    @Test
    void listSkipsAProfileThatCannotBeMappedEvenWhenItsLoginCannotBeRead() throws Exception {
        final UserProfile broken = Mockito.mock( UserProfile.class );
        Mockito.doThrow( new IllegalStateException( "no login" ) ).when( broken ).getLoginName();
        final UserProfile ok = servlet.getUserDatabase().newProfile();
        ok.setLoginName( "lcListOk" );
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        Mockito.doReturn( List.of( broken, ok ) ).when( db ).findAllProfiles();
        Mockito.doReturn( db ).when( servlet ).getUserDatabase();

        final JsonObject r = json( call( "GET", null, null ) );

        assertEquals( 1, r.getAsJsonArray( "users" ).size(), r.toString() );
        assertEquals( "lcListOk",
                r.getAsJsonArray( "users" ).get( 0 ).getAsJsonObject().get( "loginName" ).getAsString() );
    }

    @Test
    void createStorageFailuresAreServerErrors() throws Exception {
        final UserDatabase db = Mockito.mock( UserDatabase.class );
        Mockito.doReturn( servlet.getUserDatabase().newProfile() ).when( db ).newProfile();
        Mockito.doThrow( new WikiSecurityException( "no way" ) ).when( db ).save( Mockito.any() );
        Mockito.doReturn( db ).when( servlet ).getUserDatabase();

        // A plain WikiSecurityException is a storage failure (a taken login/name is answered before or as a
        // ProfileConflictException): 500, not 409.
        final JsonObject storage = json( create( "lcCreateA" ) );
        assertEquals( 500, storage.get( "status" ).getAsInt(), storage.toString() );
        assertEquals( "Failed to create user", storage.get( "message" ).getAsString() );

        Mockito.doReturn( servlet.getUserDatabase().newProfile() ).when( db ).newProfile();
        Mockito.doThrow( new IllegalStateException( "boom" ) ).when( db ).save( Mockito.any() );
        final JsonObject server = json( create( "lcCreateB" ) );
        assertEquals( 500, server.get( "status" ).getAsInt(), server.toString() );
        assertEquals( "Failed to create user", server.get( "message" ).getAsString() );
    }

    @Test
    void createRejectsAnOverlongBio() throws Exception {
        final JsonObject b = new JsonObject();
        b.addProperty( "loginName", "lcBio" );
        b.addProperty( "fullName", "Lifecycle Bio" );
        b.addProperty( "password", "StrongPassword123!" );
        b.addProperty( "bio", "x".repeat( 1001 ) );

        final JsonObject r = json( call( "POST", null, b ) );

        assertEquals( 400, r.get( "status" ).getAsInt() );
        assertEquals( "Bio must be 1000 characters or fewer", r.get( "message" ).getAsString() );
    }

    @Test
    void bulkAddToGroupReportsAnUnexpectedGroupLookupFailureAs500() throws Exception {
        final com.wikantik.WikiSubsystems subs = Mockito.mock( com.wikantik.WikiSubsystems.class,
                Mockito.RETURNS_DEEP_STUBS );
        Mockito.when( subs.auth().groups().getGroup( "lcGroup" ) ).thenThrow( new IllegalStateException( "gm down" ) );
        Mockito.doReturn( subs ).when( servlet ).getSubsystems();

        final JsonObject b = new JsonObject();
        b.addProperty( "action", "add-to-group" );
        b.addProperty( "group", "lcGroup" );
        final com.google.gson.JsonArray ids = new com.google.gson.JsonArray();
        ids.add( "someone" );
        b.add( "ids", ids );

        final JsonObject r = json( call( "POST", "bulk-action", b ) );

        assertEquals( 500, r.get( "status" ).getAsInt(), r.toString() );
        assertEquals( "Failed to resolve group", r.get( "message" ).getAsString() );
    }
}
