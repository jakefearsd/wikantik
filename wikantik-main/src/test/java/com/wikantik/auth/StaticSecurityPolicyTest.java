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

import com.wikantik.api.core.Session;
import com.wikantik.auth.authorize.Role;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.permissions.PagePermission;
import org.freshcookies.security.policy.LocalPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Permission;
import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The policy file, for a session from which administration is withheld. */
class StaticSecurityPolicyTest {

    @TempDir
    Path dir;

    /** The file can give everything to a role of any name; that must leave nothing behind for a reader's session. */
    @Test
    void fullRightsFromTheFileAreWithheldWhoeverHoldsThem() throws Exception {
        final File file = Files.writeString( dir.resolve( "wikantik.policy" ), """
                grant principal com.wikantik.auth.authorize.Role "Keepers" {
                    permission com.wikantik.auth.permissions.AllPermission "*";
                };
                grant principal com.wikantik.auth.authorize.Role "Authenticated" {
                    permission com.wikantik.auth.permissions.PagePermission "*:*", "edit";
                };
                """ ).toFile();
        final LocalPolicy written = new LocalPolicy( file, "UTF-8" );
        written.refresh();
        final StaticSecurityPolicy policy = new StaticSecurityPolicy();
        policy.setLocalPolicy( written );
        final Session session = mock( Session.class );
        when( session.getRoles() ).thenReturn( new Principal[] { new Role( "Keepers" ), Role.AUTHENTICATED } );
        final Permission all = new AllPermission( "wiki" );
        final Permission edit = new PagePermission( "wiki:SomePage", "edit" );
        final Permission delete = new PagePermission( "wiki:SomePage", "delete" );
        final ClassLoader loader = getClass().getClassLoader();
        assertTrue( policy.allows( session.getRoles(), all, loader ) );
        assertTrue( policy.administer( session.getRoles(), all, loader ) );
        assertFalse( policy.administer( new Principal[] { Role.AUTHENTICATED }, all, loader ) );

        assertFalse( policy.allowsReader( session, delete, loader ), "only full rights could allow this" );
        assertFalse( policy.allowsReader( session, all, loader ) );
        assertTrue( policy.allowsReader( session, edit, loader ) );
    }
}
