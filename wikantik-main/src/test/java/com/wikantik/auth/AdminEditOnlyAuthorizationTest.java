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
package com.wikantik.auth;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSessionTest;
import com.wikantik.api.core.Session;
import com.wikantik.auth.permissions.PagePermission;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiSecurityEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The admin-edit-only rule ({@code wikantik.systemPages.adminEditOnly}, default {@code Main}) inside the page-permission
 * decision, on a real engine: a listed page may be written only by an Admin, while viewing and commenting are untouched.
 */
class AdminEditOnlyAuthorizationTest {

    private static final String PROP = "wikantik.systemPages.adminEditOnly";
    private static final String[] WRITES = { "edit", "upload", "modify", "rename", "delete" };

    @SuppressWarnings( "unused" ) // strong ref keeps the weakly-held listener alive
    private WikiEventListener listener;

    private static Session login( final TestEngine engine, final String user, final String password ) throws Exception {
        SessionMonitor.getInstance( engine ).remove( HttpMockFactory.SHARED_SESSION_ID );
        final Session session = WikiSessionTest.authenticatedSession( engine, user, password );
        SessionMonitor.getInstance( engine ).remove( HttpMockFactory.SHARED_SESSION_ID );
        return session;
    }

    private static PagePermission perm( final String page, final String action ) {
        return new PagePermission( "test:" + page, action );
    }

    @Test
    void anAuthenticatedUserCannotEditAnAdminEditOnlyPage() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final AuthorizationManager auth = engine.getManager( AuthorizationManager.class );
            final Session user = login( engine, Users.BOB, Users.BOB_PASS );
            assertTrue( auth.checkPermission( user, perm( "SomeOtherPage", "edit" ) ), "fixture: the user may edit" );
            for( final String action : WRITES ) {
                assertFalse( auth.checkPermission( user, perm( "Main", action ) ), action );
            }
        } finally {
            engine.stop();
        }
    }

    @Test
    void aPermissionWithoutAWikiQualifierIsStillRefused() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final AuthorizationManager auth = engine.getManager( AuthorizationManager.class );
            final Session user = login( engine, Users.BOB, Users.BOB_PASS );
            for( final String action : WRITES ) {
                assertFalse( auth.checkPermission( user, new PagePermission( "Main", action ) ), "bare " + action );
                assertFalse( auth.checkPermission( user,
                        com.wikantik.auth.permissions.PermissionFactory.getPagePermission( "Main", action ) ), "factory " + action );
            }
        } finally {
            engine.stop();
        }
    }

    @Test
    void anAdminCanEditAnAdminEditOnlyPage() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final AuthorizationManager auth = engine.getManager( AuthorizationManager.class );
            final Session admin = login( engine, Users.ADMIN, Users.ADMIN_PASS );
            for( final String action : WRITES ) {
                assertTrue( auth.checkPermission( admin, perm( "Main", action ) ), action );
            }
        } finally {
            engine.stop();
        }
    }

    @Test
    void viewAndCommentOnAnAdminEditOnlyPageAreUnchanged() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final AuthorizationManager auth = engine.getManager( AuthorizationManager.class );
            final Session anonymous = WikiSessionTest.anonymousSession( engine );
            final Session user = login( engine, Users.BOB, Users.BOB_PASS );
            assertTrue( auth.checkPermission( anonymous, perm( "Main", "view" ) ) );
            assertTrue( auth.checkPermission( user, perm( "Main", "view" ) ) );
            assertTrue( auth.checkPermission( user, perm( "Main", "comment" ) ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void otherPagesAreUnaffected() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final AuthorizationManager auth = engine.getManager( AuthorizationManager.class );
            final Session user = login( engine, Users.BOB, Users.BOB_PASS );
            assertTrue( auth.checkPermission( user, perm( "SomeOtherPage", "edit" ) ) );
            assertTrue( auth.checkPermission( user, perm( "SomeOtherPage", "modify" ) ) );
            assertTrue( auth.checkPermission( user, perm( "SomeOtherPage", "rename" ) ) );
        } finally {
            engine.stop();
        }
    }

    @Test
    void theListComesFromTheProperty() throws Exception {
        final TestEngine two = TestEngine.build( with( PROP, "Main, About " ) );
        try {
            final AuthorizationManager auth = two.getManager( AuthorizationManager.class );
            final Session user = login( two, Users.BOB, Users.BOB_PASS );
            assertFalse( auth.checkPermission( user, perm( "Main", "edit" ) ) );
            assertFalse( auth.checkPermission( user, perm( "About", "edit" ) ) );
        } finally {
            two.stop();
        }
        final TestEngine none = TestEngine.build( with( PROP, "" ) );
        try {
            final AuthorizationManager auth = none.getManager( AuthorizationManager.class );
            final Session user = login( none, Users.BOB, Users.BOB_PASS );
            assertTrue( auth.checkPermission( user, perm( "Main", "edit" ) ), "an explicit empty value turns the rule off" );
        } finally {
            none.stop();
        }
    }

    @Test
    void aDeniedWriteIsAuditedWithItsReason() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final AuthorizationManager auth = engine.getManager( AuthorizationManager.class );
            final Session user = login( engine, Users.BOB, Users.BOB_PASS );
            final List< WikiSecurityEvent > events = new ArrayList<>();
            listener = e -> {
                if( e instanceof WikiSecurityEvent se ) {
                    events.add( se );
                }
            };
            auth.addWikiEventListener( listener );
            assertFalse( auth.checkPermission( user, perm( "Main", "edit" ) ) );
            final WikiSecurityEvent denied = events.stream()
                    .filter( e -> e.getType() == WikiSecurityEvent.ACCESS_DENIED ).findFirst().orElseThrow();
            assertEquals( "admin-edit-only", denied.getAttributes().get( "reason" ) );
        } finally {
            engine.stop();
        }
    }
}
