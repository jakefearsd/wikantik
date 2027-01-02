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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSession;
import com.wikantik.auth.AdministrationLimit;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.Users;
import com.wikantik.auth.user.UserDatabase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an administrator signed in as a reader may do with their own account: nothing that would lose the wiki its
 * administrator, or that would lead from the reader's session to the rights it lacks.
 */
class WithheldAdministratorAccountTest {

    private TestEngine engine;
    private AuthResource servlet;
    private WikiSession session;

    @BeforeEach
    void setUp() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );
        servlet = new AuthResource( engine );
        signIn( Users.ADMIN, Users.ADMIN_PASS );
    }

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    private void signIn( final String login, final String password ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        session = ( WikiSession )WikiSession.getWikiSession( engine, request );
        assertTrue( engine.getManager( AuthenticationManager.class ).login( session, request, login, password ) );
        session.limitAdministration( AdministrationLimit.withheld() );
    }

    private JsonObject send( final String method, final String action, final JsonObject body ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/auth/" + action );
        Mockito.doReturn( "/" + action ).when( request ).getPathInfo();
        if( body != null ) {
            Mockito.doReturn( new BufferedReader( new StringReader( body.toString() ) ) ).when( request ).getReader();
        }
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter out = new StringWriter();
        Mockito.doReturn( new PrintWriter( out ) ).when( response ).getWriter();
        switch( method ) {
            case "PUT" -> servlet.doPut( request, response );
            case "DELETE" -> servlet.doDelete( request, response );
            default -> servlet.doGet( request, response );
        }
        return JsonParser.parseString( out.toString() ).getAsJsonObject();
    }

    private UserDatabase users() {
        return engine.getManager( UserManager.class ).getUserDatabase();
    }

    private static JsonObject json( final String name, final String value ) {
        final JsonObject body = new JsonObject();
        body.addProperty( name, value );
        return body;
    }

    @Test
    void theAccountCannotBeDeleted() throws Exception {
        assertEquals( 409, send( "DELETE", "profile", json( "confirmLoginName", Users.ADMIN ) ).get( "status" ).getAsInt() );
        assertEquals( Users.ADMIN, users().findByLoginName( Users.ADMIN ).getLoginName() );
    }

    /** A new address and "forgot password" would give a password, and a password gives administration. */
    @Test
    void theEmailAddressCannotBeChanged() throws Exception {
        final String before = users().findByLoginName( Users.ADMIN ).getEmail();
        final JsonObject body = json( "email", "somebody.else@example.com" );
        body.addProperty( "bio", "Not saved either." );
        assertEquals( 403, send( "PUT", "profile", body ).get( "status" ).getAsInt() );
        assertEquals( before, users().findByLoginName( Users.ADMIN ).getEmail() );

        final JsonObject same = json( "email", before );
        same.addProperty( "editorMode", "live" );
        assertFalse( send( "PUT", "profile", same ).has( "error" ), "the profile page always sends the address along" );

        session.limitAdministration( AdministrationLimit.none() );
        final JsonObject back = json( "email", "admin.new@example.com" );
        assertEquals( "admin.new@example.com", send( "PUT", "profile", back ).get( "email" ).getAsString() );
        send( "PUT", "profile", json( "email", before ) );
    }

    @Test
    void anybodyElseMayChangeTheirAddress() throws Exception {
        signIn( Users.BOB, Users.BOB_PASS );
        final String before = users().findByLoginName( Users.BOB ).getEmail();
        assertEquals( "bob.new@example.com", send( "PUT", "profile", json( "email", "bob.new@example.com" ) ).get( "email" ).getAsString() );
        send( "PUT", "profile", json( "email", before == null ? "" : before ) );
    }

    @Test
    void thePageLearnsWhereStaffSignIn() throws Exception {
        assertFalse( send( "GET", "user", null ).getAsJsonObject( "sso" ).has( "staffLoginUrl" ) );
        engine.stop();
        final java.util.Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.baseURL", "https://wiki.example" );
        props.setProperty( "wikantik.sso.staff.enabled", "true" );
        engine = new TestEngine( props );
        servlet = new AuthResource( engine );
        assertFalse( send( "GET", "user", null ).getAsJsonObject( "sso" ).has( "staffLoginUrl" ), "it is not set up yet" );
        engine.stop();
        props.setProperty( "wikantik.sso.staff.discoveryUri", "https://auth.example/realms/internal/.well-known/openid-configuration" );
        props.setProperty( "wikantik.sso.staff.clientSecret", "x" );
        engine = new TestEngine( props );
        servlet = new AuthResource( engine );
        assertTrue( send( "GET", "user", null ).getAsJsonObject( "sso" ).get( "staffLoginUrl" ).getAsString().endsWith( "/sso/staff/login" ) );
    }

    @Test
    void thePageLearnsThatAdministrationIsWithheld() throws Exception {
        assertTrue( send( "GET", "user", null ).get( "administrationWithheld" ).getAsBoolean() );
        session.limitAdministration( AdministrationLimit.none() );
        assertFalse( send( "GET", "user", null ).get( "administrationWithheld" ).getAsBoolean() );
        signIn( Users.BOB, Users.BOB_PASS );
        assertFalse( send( "GET", "user", null ).get( "administrationWithheld" ).getAsBoolean(), "there is nothing to withhold" );
    }

    /** What "forgot password" sends to an account's address, and whether the account got a new password. */
    private String forgotten( final String login ) throws Exception {
        PasswordResetFlow.useAttemptsForTest( new com.wikantik.auth.SlidingWindowCounter( java.time.Duration.ofHours( 1 ) ) );
        final var profile = users().findByLoginName( login );
        final String address = login.toLowerCase( java.util.Locale.ROOT ) + ".reset@example.com";
        profile.setEmail( address );
        users().save( profile );
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/auth/reset-password" );
        Mockito.doReturn( "/reset-password" ).when( request ).getPathInfo();
        Mockito.doReturn( new BufferedReader( new StringReader( json( "email", address ).toString() ) ) ).when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter out = new StringWriter();
        Mockito.doReturn( new PrintWriter( out ) ).when( response ).getWriter();
        final var text = org.mockito.ArgumentCaptor.forClass( String.class );
        try( var mail = Mockito.mockStatic( com.wikantik.util.MailUtil.class ) ) {
            servlet.doPost( request, response );
            mail.verify( () -> com.wikantik.util.MailUtil.sendMessage( Mockito.any(), Mockito.eq( address ), Mockito.any(), text.capture() ) );
        }
        assertTrue( out.toString().contains( "If an account exists with that email" ), "the answer tells nobody who administers" );
        return text.getValue();
    }

    /** Whoever reads an administrator's mail, or holds their Google account, would get a password and with it everything. */
    @Test
    void forgotPasswordGivesAnAdministratorNoPassword() throws Exception {
        assertTrue( forgotten( Users.ADMIN ).contains( "New password:" ), "as ever without a sign-in for staff" );
        engine.stop();
        final java.util.Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.baseURL", "https://wiki.example" );
        props.setProperty( "wikantik.sso.staff.enabled", "true" );
        engine = new TestEngine( props );
        servlet = new AuthResource( engine );
        final String before = users().findByLoginName( Users.ADMIN ).getPassword();

        final String letter = forgotten( Users.ADMIN );
        assertFalse( letter.contains( "New password:" ), letter );
        assertTrue( letter.contains( "https://wiki.example/sso/staff/login" ), letter );
        assertEquals( before, users().findByLoginName( Users.ADMIN ).getPassword() );
        assertFalse( users().findByLoginName( Users.ADMIN ).isPasswordMustChange() );
        assertTrue( forgotten( Users.BOB ).contains( "New password:" ), "a reader gets one" );
    }
}
