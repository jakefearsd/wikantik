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

import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.event.WikiSecurityEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;

/**
 * Rewrites group membership after a {@code PROFILE_NAME_CHANGED} event, for {@link DefaultGroupManager}.
 *
 * <p>Why it exists: following a renamed member through every group is a self-contained reaction to one event type,
 * apart from the manager's cache. The invariant: groups list members by login name, so any member entry naming the
 * old login, full or wiki name is replaced by the new login name, and each changed group is saved through the
 * manager's own {@link GroupManager#setGroup} (so its events and rollback apply). A group database failure is logged,
 * never thrown back into the event dispatch. Logs go to the manager's logger.</p>
 */
final class GroupMemberRename {

    private static final Logger LOG = LogManager.getLogger( DefaultGroupManager.class );

    private GroupMemberRename() {
    }

    /**
     * Applies the rename carried by {@code se} (target: the old and new {@link UserProfile}) to every group in
     * {@code groupDatabase}, saving changed groups through {@code manager}.
     */
    static void apply( final GroupManager manager, final GroupDatabase groupDatabase, final WikiSecurityEvent se ) {
        final Session session = se.getSrc();
        final UserProfile[] profiles = ( UserProfile[] )se.getTarget();
        final Principal[] oldPrincipals = { new WikiPrincipal( profiles[ 0 ].getLoginName() ),
                new WikiPrincipal( profiles[ 0 ].getFullname() ), new WikiPrincipal( profiles[ 0 ].getWikiName() ) };
        // Groups list members by login name, so a renamed member is re-added under its login name.
        final Principal newPrincipal = new WikiPrincipal( profiles[ 1 ].getLoginName(), WikiPrincipal.LOGIN_NAME );

        // Examine each group
        int groupsChanged = 0;
        try {
            for( final Group group : groupDatabase.groups() ) {
                if( replaceMember( group, oldPrincipals, newPrincipal ) ) {
                    manager.setGroup( session, group );
                    groupsChanged++;
                }
            }
        } catch( final WikiException e ) {
            // LOG.error justified: group lists are now out of step with the renamed profile and need an operator
            LOG.error( "Could not change user name in Group lists because of GroupDatabase error:{}", e.getMessage() );
        }
        LOG.info( "Profile name change for '{}' caused {} groups to change also.", newPrincipal, groupsChanged );
    }

    /** Replaces each of {@code oldPrincipals} that is a member of {@code group} by {@code newPrincipal}; true if any was. */
    private static boolean replaceMember( final Group group, final Principal[] oldPrincipals, final Principal newPrincipal ) {
        boolean groupChanged = false;
        for( final Principal oldPrincipal : oldPrincipals ) {
            if( group.isMember( oldPrincipal ) ) {
                group.remove( oldPrincipal );
                group.add( newPrincipal );
                groupChanged = true;
            }
        }
        return groupChanged;
    }
}
