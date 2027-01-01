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

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Session;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.Users;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who an admin request acts as, for the audit log. A person signed in through the wiki has no container
 * principal on an admin request ({@code getUserPrincipal()} is null), so the login is the wiki session's.
 */
class RestAuditSupportTest {

    private static TestEngine engine;

    @BeforeAll
    static void start() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    @Test
    void aPersonSignedInThroughTheWikiIsNamedAlthoughTheContainerKnowsNoUser() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/policy" );
        Mockito.doReturn( null ).when( request ).getUserPrincipal();
        final Session session = WikiSession.getWikiSession( engine, request );
        assertTrue( engine.getManager( AuthenticationManager.class )
                .login( session, request, Users.ADMIN, Users.ADMIN_PASS ), "sign-in" );

        assertEquals( Users.ADMIN, RestAuditSupport.currentLogin( engine, request ) );
    }

    @Test
    void anAnonymousRequestHasNoLogin() {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/policy" );
        Mockito.doReturn( null ).when( request ).getUserPrincipal();

        assertNull( RestAuditSupport.currentLogin( engine, request ) );
    }

    @Test
    void aPrincipalTheRequestCarriesWins() {
        // An API-key request is wrapped so that getUserPrincipal() names the key's owner; that name is the actor.
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/admin/policy" );
        final Principal keyOwner = () -> "keyowner";
        Mockito.doReturn( keyOwner ).when( request ).getUserPrincipal();

        assertEquals( "keyowner", RestAuditSupport.currentLogin( engine, request ) );
    }
}
