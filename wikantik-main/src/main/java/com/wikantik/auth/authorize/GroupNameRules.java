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
package com.wikantik.auth.authorize;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.ui.InputValidator;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;

import static com.wikantik.auth.authorize.GroupManager.MESSAGES_KEY;

/**
 * The rules a group name and a group's members must meet, for {@link DefaultGroupManager}.
 *
 * <p>Why it exists: name validation (restricted names, a name an account already uses, blank names) is one policy
 * applied from three entry points ({@code parseGroup}, {@code checkGroupName}, {@code validateGroup}); keeping it
 * together keeps those entry points consistent. The invariant: the restricted-name check runs on the name as given,
 * before {@code parseGroup} trims it. {@link #validate} checks the name through the calling manager's own
 * {@link GroupManager#checkGroupName}, so an override of that method still applies. Logs go to the manager's
 * logger.</p>
 */
final class GroupNameRules {

    private static final Logger LOG = LogManager.getLogger( DefaultGroupManager.class );

    private GroupNameRules() {
    }

    /**
     * The group name {@code parseGroup} uses: {@code MyGroup} for a null name in create mode, else the trimmed name.
     *
     * @throws WikiSecurityException for a null name outside create mode, or a restricted name
     */
    static String checkedName( final String name, final boolean create ) throws WikiSecurityException {
        // If null name parameter, it's because someone's creating a new group
        if( name == null ) {
            if( create ) {
                return "MyGroup";
            }
            throw new WikiSecurityException( "Group name cannot be blank." );
        } else if( ArrayUtils.contains( Group.RESTRICTED_GROUPNAMES, name ) ) {
            // Certain names are forbidden
            throw new WikiSecurityException( "Illegal group name: " + name );
        }
        return name.trim();
    }

    /** A new group may not take a name an account already uses as its login, full or wiki name. */
    static void assertNameNotUsedByAccount( final Engine engine, final String name ) throws WikiSecurityException {
        final var users = AuthSubsystemBridge.fromLegacyEngine( engine ).users();
        if( users != null && ProfileNameRules.usedByAnotherAccount( users.getUserDatabase(), null, name ) ) {
            throw new WikiSecurityException( "The group name '" + name + "' is already used by a user account. Choose another." );
        }
    }

    /** The body of {@link GroupManager#checkGroupName}: the name must be present and not restricted. */
    static void checkName( final Context context, final String name ) throws WikiSecurityException {
        // Note: this does not reject names that collide with a user name.

        // Name cannot be null
        final InputValidator validator = new InputValidator( MESSAGES_KEY, context );
        validator.validateNotNull( name, "Group name" );

        // Name cannot be one of the restricted names either
        if( ArrayUtils.contains( Group.RESTRICTED_GROUPNAMES, name ) ) {
            throw new WikiSecurityException( "The group name '" + name + "' is illegal. Choose another." );
        }
    }

    /** The body of {@link GroupManager#validateGroup}: checks the name through {@code manager}, then each member name. */
    static void validate( final GroupManager manager, final Context context, final Group group ) {
        final InputValidator validator = new InputValidator( MESSAGES_KEY, context );

        // Name cannot be null or one of the restricted names
        try {
            manager.checkGroupName( context, group.getName() );
        } catch( final WikiSecurityException e ) {
            LOG.debug( "validateGroup: group name '{}' failed checkGroupName — {}", group.getName(), e.getMessage() );
        }

        // Member names must be "safe" strings
        final Principal[] members = group.members();
        for( final Principal member : members ) {
            validator.validateNotNull( member.getName(), "Full name", InputValidator.ID );
        }
    }
}
