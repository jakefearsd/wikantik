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

import org.apache.commons.lang3.ArrayUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Context;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.auth.AuthorKeys;
import com.wikantik.auth.Authorizer;
import com.wikantik.auth.GroupPrincipal;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiSecurityEvent;
import com.wikantik.ui.InputValidator;
import com.wikantik.util.ClassUtil;

import java.security.Principal;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;


/**
 * <p>
 * Facade class for storing, retrieving and managing wiki groups on behalf of AuthorizationManager, JSPs and other presentation-layer
 * classes. GroupManager works in collaboration with a back-end {@link GroupDatabase}, which persists groups to permanent storage.
 * </p>
 * <p>
 * <em>Note: prior to JSPWiki 2.4.19, GroupManager was an interface; it is now a concrete, final class. The aspects of GroupManager
 * which previously extracted group information from storage (e.g., wiki pages) have been refactored into the GroupDatabase interface.</em>
 * </p>
 * @since 2.4.19
 */
public class DefaultGroupManager implements GroupManager, Authorizer, WikiEventListener {

    private static final Logger LOG = LogManager.getLogger( DefaultGroupManager.class );

    protected Engine engine;

    protected WikiEventListener groupListener;

    private GroupDatabase groupDatabase;

    /** Map with GroupPrincipals as keys, and Groups as values. Read without the lock; written under it. */
    private final Map< Principal, Group > groups = new ConcurrentHashMap<>();

    /** {@inheritDoc} */
    @Override
    public Principal findRole( final String name ) {
        try {
            final Group group = getGroup( name );
            return group.getPrincipal();
        } catch( final NoSuchPrincipalException e ) {
            // An absent principal is the normal lookup-miss path, not an error.
            LOG.debug( "No group named '{}'; no such role: {}", name, e.getMessage() );
            return null;
        }
    }

    /** {@inheritDoc} */
    @Override
    public Group getGroup( final String name ) throws NoSuchPrincipalException {
        final Group group = groups.get( new GroupPrincipal( name ) );
        if( group != null ) {
            return group;
        }
        throw new NoSuchPrincipalException( "Group " + name + " not found." );
    }

    /** {@inheritDoc} */
    @Override
    public GroupDatabase getGroupDatabase() throws WikiSecurityException {
        if( groupDatabase != null ) {
            return groupDatabase;
        }

        String dbClassName = "<unknown>";
        String dbInstantiationError = null;
        Throwable cause = null;
        try {
            final Properties props = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties();
            dbClassName = props.getProperty( PROP_GROUPDATABASE );
            if( dbClassName == null ) {
                dbClassName = JDBCGroupDatabase.class.getName();
            }
            LOG.info( "Attempting to load group database class {}", dbClassName );
            groupDatabase = ClassUtil.buildInstance( "com.wikantik.auth.authorize", dbClassName );
            groupDatabase.initialize( engine, CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties() );
            LOG.info( "Group database initialized." );
        } catch( final ReflectiveOperationException e ) {
            LOG.error( "UserDatabase {} cannot be instantiated", dbClassName, e );
            dbInstantiationError = "Access GroupDatabase class " + dbClassName + " denied";
            cause = e;
        } catch( final NoRequiredPropertyException e ) {
            LOG.error( "Missing property: {}.", e.getMessage() );
            dbInstantiationError = "Missing property: " + e.getMessage();
            cause = e;
        }

        if( dbInstantiationError != null ) {
            throw new WikiSecurityException( dbInstantiationError + " Cause: " + cause.getMessage(), cause );
        }

        return groupDatabase;
    }

    /** {@inheritDoc} */
    @Override
    public Principal[] getRoles() {
        return groups.keySet().toArray( new Principal[0] );
    }

    /** {@inheritDoc} */
    @Override
    public void initialize( final Engine engine, final Properties props ) throws WikiSecurityException {
        this.engine = engine;

        try {
            groupDatabase = getGroupDatabase();
        } catch( final WikiException e ) {
            throw new WikiSecurityException( e.getMessage(), e );
        }

        // Load all groups from the database into the cache
        final Group[] groups = groupDatabase.groups();
        synchronized( groups ) {
            for( final Group group : groups ) {
                // Add new group to cache; fire GROUP_ADD event
                this.groups.put( group.getPrincipal(), group );
                fireEvent( WikiSecurityEvent.GROUP_ADD, group );
            }
        }

        // Make the GroupManager listen for WikiEvents (WikiSecurityEvents for changed user profiles)
        final UserManager users = com.wikantik.auth.subsystem.AuthSubsystemBridge.fromLegacyEngine( engine ).users();
        users.addWikiEventListener( this );
        GroupMemberLoginCheck.report( groups, users );

        // Success!
        LOG.info( "Authorizer GroupManager initialized successfully; loaded {} group(s).", groups.length );
    }

    /**
     * Re-reads every group from the group database and brings the cache in line with it, for a lease-mode standby
     * whose active container writes the groups. Fires {@code GROUP_REMOVE} for each group gone or changed, then
     * {@code GROUP_ADD} for each group new or changed (as {@link #setGroup} does); an unchanged group fires nothing.
     * A group present before and after is never missing from the cache in between.
     *
     * @throws WikiSecurityException if the group database cannot be read; the cache is then left as it was
     */
    public void reload() throws WikiSecurityException {
        final Map< Principal, Group > fresh = Arrays.stream( getGroupDatabase().groups() )
                .collect( Collectors.toMap( Group::getPrincipal, g -> g, ( first, second ) -> second ) );
        final List< Group > removed;
        final List< Group > added;
        synchronized( groups ) {
            removed = changedOrGone( groups, fresh );
            added = changedOrGone( fresh, groups );
            groups.keySet().retainAll( fresh.keySet() );
            groups.putAll( fresh );
        }
        removed.forEach( g -> fireReloadEvent( WikiSecurityEvent.GROUP_REMOVE, g ) );
        added.forEach( g -> fireReloadEvent( WikiSecurityEvent.GROUP_ADD, g ) );
        LOG.debug( "Group cache reloaded: {} group(s) removed or changed, {} added or changed.", removed.size(),
                added.size() );
    }

    /** As {@link #fireEvent}, marked with {@link #RELOAD_ATTRIBUTE} so the audit listener does not record it again. */
    private void fireReloadEvent( final int type, final Group group ) {
        if( WikiEventManager.isListening( this ) ) {
            new com.wikantik.core.subsystem.DefaultWikiEventBus().fireEvent( this,
                    new WikiSecurityEvent( this, type, null, group, Map.of( RELOAD_ATTRIBUTE, "true" ) ) );
        }
    }

    /** The groups in {@code from} that {@code to} lacks or holds in another form. */
    private static List< Group > changedOrGone( final Map< Principal, Group > from, final Map< Principal, Group > to ) {
        return from.values().stream().filter( g -> !g.equals( to.get( g.getPrincipal() ) ) ).toList();
    }

    /** {@inheritDoc} */
    @Override
    public boolean isUserInRole( final Session session, final Principal role ) {
        // Always return false if session/role is null, or if role isn't a GroupPrincipal
        if ( session == null || !( role instanceof GroupPrincipal groupPrincipal ) || !session.isAuthenticated() ) {
            return false;
        }

        // Get the group we're examining
        final Group group = groups.get( groupPrincipal );
        // Members are identified by login name. The session's full-name and wiki-name principals
        // are editable profile data and never establish membership.
        final Principal login = session.getLoginPrincipal();
        return group != null && login != null && group.isMember( login );
    }

    /** {@inheritDoc} */
    @Override
    public Group parseGroup( String name, String memberLine, final boolean create ) throws WikiSecurityException {
        // If null name parameter, it's because someone's creating a new group
        if( name == null ) {
            if( create ) {
                name = "MyGroup";
            } else {
                throw new WikiSecurityException( "Group name cannot be blank." );
            }
        } else if( ArrayUtils.contains( Group.RESTRICTED_GROUPNAMES, name ) ) {
            // Certain names are forbidden
            throw new WikiSecurityException( "Illegal group name: " + name );
        }
        name = name.trim();

        // Normalize the member line
        if( InputValidator.isBlank( memberLine ) ) {
            memberLine = "";
        }
        memberLine = memberLine.trim();

        // Create or retrieve the group (may have been previously cached)
        final Group group = new Group( name, engine.getApplicationName() );
        try {
            final Group existingGroup = getGroup( name );

            // If existing, clone it
            group.setCreator( existingGroup.getCreator() );
            group.setCreated( existingGroup.getCreated() );
            group.setModifier( existingGroup.getModifier() );
            group.setLastModified( existingGroup.getLastModified() );
            for( final Principal existingMember : existingGroup.members() ) {
                group.add( existingMember );
            }
        } catch( final NoSuchPrincipalException e ) {
            // It's a new group.... throw error if we don't create new ones
            if( !create ) {
                throw new NoSuchPrincipalException( "Group '" + name + "' does not exist.", e );
            }
            assertNameNotUsedByAccount( name );
        }

        // If passed members not empty, overwrite
        final String[] members = extractMembers( memberLine );
        if( members.length > 0 ) {
            group.clear();
            for( final String member : members ) {
                group.add( new WikiPrincipal( member ) );
            }
        }

        return group;
    }

    /** The principal recorded as the group's creator/modifier: the saving user's login (see {@link AuthorKeys}). */
    private static Principal groupModifier( final Session session ) {
        final String key = AuthorKeys.authorKeyFor( session );
        return key == null ? session.getUserPrincipal() : new WikiPrincipal( key );
    }

    /** A new group may not take a name an account already uses as its login, full or wiki name. */
    private void assertNameNotUsedByAccount( final String name ) throws WikiSecurityException {
        final var users = com.wikantik.auth.subsystem.AuthSubsystemBridge.fromLegacyEngine( engine ).users();
        if( users != null && ProfileNameRules.usedByAnotherAccount( users.getUserDatabase(), null, name ) ) {
            throw new WikiSecurityException( "The group name '" + name + "' is already used by a user account. Choose another." );
        }
    }

    /** {@inheritDoc} */
    @Override
    public void removeGroup( final String index ) throws WikiSecurityException {
        if( index == null ) {
            throw new IllegalArgumentException( "Group cannot be null." );
        }

        final Group group = groups.get( new GroupPrincipal( index ) );
        if( group == null ) {
            throw new NoSuchPrincipalException( "Group " + index + " not found" );
        }

        // Delete the group
        // Not transactional: the in-memory entry is removed before the database delete, so a database failure leaves them out of step.
        synchronized( groups ) {
            groups.remove( group.getPrincipal() );
        }
        groupDatabase.delete( group );
        fireEvent( WikiSecurityEvent.GROUP_REMOVE, group );
    }

    /** {@inheritDoc} */
    @Override
    public void setGroup( final Session session, final Group group ) throws WikiException {
        // No permission check here; callers must authorize the session before calling.
        setGroupInternal( session, group );
    }

    /** {@inheritDoc} */
    @Override
    public void setGroupInternal( final Session session, final Group group ) throws WikiSecurityException {
        // If group already exists, delete it; fire GROUP_REMOVE event
        final Group oldGroup = groups.get( group.getPrincipal() );
        if( oldGroup != null ) {
            fireEvent( WikiSecurityEvent.GROUP_REMOVE, oldGroup );
            synchronized( groups ) {
                groups.remove( oldGroup.getPrincipal() );
            }
        }

        // Copy existing modifier info & timestamps
        if( oldGroup != null ) {
            group.setCreator( oldGroup.getCreator() );
            group.setCreated( oldGroup.getCreated() );
            group.setModifier( oldGroup.getModifier() );
            group.setLastModified( oldGroup.getLastModified() );
        }

        // Add new group to cache; announce GROUP_ADD event
        synchronized( groups ) {
            groups.put( group.getPrincipal(), group );
        }
        fireEvent( WikiSecurityEvent.GROUP_ADD, group );

        // Save the group to back-end database; if it fails, roll back to previous state. Note that the back-end
        // MUST timestammp the create/modify fields in the Group.
        try {
            groupDatabase.save( group, groupModifier( session ) );
        }

        // We got an exception! Roll back...
        catch( final WikiSecurityException e ) {
            if( oldGroup != null ) {
                // Restore previous version, re-throw...
                fireEvent( WikiSecurityEvent.GROUP_REMOVE, group );
                fireEvent( WikiSecurityEvent.GROUP_ADD, oldGroup );
                synchronized( groups ) {
                    groups.put( oldGroup.getPrincipal(), oldGroup );
                }
                throw new WikiSecurityException( e.getMessage() + " (rolled back to previous version).", e );
            }
            // Re-throw security exception
            throw new WikiSecurityException( e.getMessage(), e );
        }
    }

    /** {@inheritDoc} */
    @Override
    public void validateGroup( final Context context, final Group group ) {
        final InputValidator validator = new InputValidator( MESSAGES_KEY, context );

        // Name cannot be null or one of the restricted names
        try {
            checkGroupName( context, group.getName() );
        } catch( final WikiSecurityException e ) {
            LOG.debug( "validateGroup: group name '{}' failed checkGroupName — {}", group.getName(), e.getMessage() );
        }

        // Member names must be "safe" strings
        final Principal[] members = group.members();
        for( final Principal member : members ) {
            validator.validateNotNull( member.getName(), "Full name", InputValidator.ID );
        }
    }

    /** {@inheritDoc} */
    @Override
    public void checkGroupName( final Context context, final String name ) throws WikiSecurityException {
        // Note: this does not reject names that collide with a user name.

        // Name cannot be null
        final InputValidator validator = new InputValidator( MESSAGES_KEY, context );
        validator.validateNotNull( name, "Group name" );

        // Name cannot be one of the restricted names either
        if( ArrayUtils.contains( Group.RESTRICTED_GROUPNAMES, name ) ) {
            throw new WikiSecurityException( "The group name '" + name + "' is illegal. Choose another." );
        }
    }

    /**
     * Extracts carriage-return separated members into a Set of String objects.
     *
     * @param memberLine the list of members
     * @return the list of members
     */
    protected String[] extractMembers( final String memberLine ) {
        final Set< String > members = new HashSet<>();
        if( memberLine != null ) {
            final StringTokenizer tok = new StringTokenizer( memberLine, "\n" );
            while( tok.hasMoreTokens() ) {
                final String uid = tok.nextToken().trim();
                if( !uid.isEmpty() ) {
                    members.add( uid );
                }
            }
        }
        return members.toArray( new String[0] );
    }

    // events processing .......................................................

    /** {@inheritDoc} */
    @Override
    public synchronized void addWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.addWikiEventListener( this, listener );
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void removeWikiEventListener( final WikiEventListener listener ) {
        WikiEventManager.removeWikiEventListener( this, listener );
    }

    /** {@inheritDoc} */
    @Override
    public void actionPerformed( final WikiEvent event ) {
        if( !( event instanceof WikiSecurityEvent se ) ) {
            return;
        }

        if( se.getType() == WikiSecurityEvent.PROFILE_NAME_CHANGED ) {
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
                    boolean groupChanged = false;
                    for( final Principal oldPrincipal : oldPrincipals ) {
                        if( group.isMember( oldPrincipal ) ) {
                            group.remove( oldPrincipal );
                            group.add( newPrincipal );
                            groupChanged = true;
                        }
                    }
                    if( groupChanged ) {
                        setGroup( session, group );
                        groupsChanged++;
                    }
                }
            } catch( final WikiException e ) {
                // Oooo! This is really bad...
                LOG.error( "Could not change user name in Group lists because of GroupDatabase error:{}", e.getMessage() );
            }
            LOG.info( "Profile name change for '{}' caused {} groups to change also.", newPrincipal, groupsChanged );
        }
    }

}
