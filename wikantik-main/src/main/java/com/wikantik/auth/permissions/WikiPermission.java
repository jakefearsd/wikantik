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
package com.wikantik.auth.permissions;

import java.io.Serializable;
import java.security.Permission;
import java.security.PermissionCollection;
import java.util.Arrays;
import java.util.Locale;

/**
 * <p> Permission to perform a global wiki operation, such as self-registering
 * or creating new pages. Permission actions include: <code>createGroups</code>,
 * <code>createPages</code>, <code>editPreferences</code>,
 * <code>editProfile</code>, <code>login</code> and <code>export</code>. </p> <p>The target is
 * a given wiki. The syntax for the target is the wiki name. "All wikis" can be
 * specified using a wildcard (*). Page collections may also be specified using
 * a wildcard. For pages, the wildcard may be a prefix, suffix, or all by
 * itself. <p> Certain permissions imply others. Currently,
 * <code>createGroups</code> implies <code>createPages</code>. </p>
 * @since 2.3
 */
public final class WikiPermission extends Permission implements Serializable
{
    private static final long          serialVersionUID        = 1L;

    /** Name of the action for createGroups permission. */
    public static final String         CREATE_GROUPS_ACTION    = "createGroups";

    /** Name of the action for createPages permission. */   
    public static final String         CREATE_PAGES_ACTION     = "createPages";

    /** Name of the action for login permission. */
    public static final String         LOGIN_ACTION            = "login";

    /** Name of the action for editPreferences permission. */
    public static final String         EDIT_PREFERENCES_ACTION = "editPreferences";

    /** Name of the action for editProfile permission. */
    public static final String         EDIT_PROFILE_ACTION     = "editProfile";

    /** Action for bulk-exporting content the caller can view (Obsidian vault zip). */
    public static final String         EXPORT_ACTION           = "export";

    /** Value for a generic wildcard. */
    public static final String         WILDCARD                = "*";

    static final int         CREATE_GROUPS_MASK      = 0x1;

    static final int         CREATE_PAGES_MASK       = 0x2;

    static final int         EDIT_PREFERENCES_MASK   = 0x4;

    static final int         EDIT_PROFILE_MASK       = 0x8;

    static final int         LOGIN_MASK              = 0x10;

    static final int         EXPORT_MASK             = 0x20;

    /** A static instance of the createGroups permission. */
    public static final WikiPermission CREATE_GROUPS           = new WikiPermission( WILDCARD, CREATE_GROUPS_ACTION );

    /** A static instance of the createPages permission. */
    public static final WikiPermission CREATE_PAGES            = new WikiPermission( WILDCARD, CREATE_PAGES_ACTION );

    /** A static instance of the login permission. */
    public static final WikiPermission LOGIN                   = new WikiPermission( WILDCARD, LOGIN_ACTION );

    /** A static instance of the editPreferences permission. */
    public static final WikiPermission EDIT_PREFERENCES        = new WikiPermission( WILDCARD, EDIT_PREFERENCES_ACTION );

    /** A static instance of the editProfile permission. */
    public static final WikiPermission EDIT_PROFILE            = new WikiPermission( WILDCARD, EDIT_PROFILE_ACTION );

    /** A static instance of the export permission. */
    public static final WikiPermission EXPORT                  = new WikiPermission( WILDCARD, EXPORT_ACTION );

    private final String               actionString;

    private final String               wiki;

    private final int                  mask;

    /**
     * Creates a new WikiPermission for a specified set of actions.
     * @param actions the actions for this permission
     * @param wiki The name of the wiki the permission belongs to.
     */
    public WikiPermission(final String wiki, final String actions )
    {
        super( wiki );
        final String[] pageActions = actions.toLowerCase( Locale.ROOT ).split( "," );
        Arrays.sort( pageActions, String.CASE_INSENSITIVE_ORDER );
        mask = createMask( actions );
        final StringBuilder buffer = new StringBuilder();
        for( int i = 0; i < pageActions.length; i++ )
        {
            buffer.append( pageActions[i] );
            if ( i < ( pageActions.length - 1 ) )
            {
                buffer.append(',');
            }
        }
        actionString = buffer.toString();
        this.wiki = ( wiki == null ) ? WILDCARD : wiki;
    }

    /**
     * Two WikiPermission objects are considered equal if their wikis and
     * actions (after normalization) are equal.
     * @param obj the object to test
     * @return the result
     * @see java.lang.Object#equals(java.lang.Object)
     */
    @Override
    public boolean equals(final Object obj )
    {
        if ( !( obj instanceof WikiPermission ) )
        {
            return false;
        }
        final WikiPermission other = (WikiPermission) obj;
        return  other.mask == mask && other.wiki != null && other.wiki.equals( wiki );
    }

    /**
     * Returns the actions for this permission: "createGroups", "createPages",
     * "editPreferences", "editProfile", "login", or "export". The actions
     * will always be sorted in alphabetic order, and will always appear in
     * lower case.
     * @return the actions
     * @see java.security.Permission#getActions()
     */
    @Override
    public String getActions()
    {
        return actionString;
    }

    /**
     * Returns the name of the wiki this permission applies to; the wildcard string
     * when it applies to all wikis (also when constructed with a {@code null} wiki).
     * @return the wiki
     */
    public String getWiki()
    {
        return wiki;
    }

    /**
     * Returns the hash code for this WikiPermission.
     * @return {@inheritDoc}
     */
    @Override
    public int hashCode()
    {
        return mask + ( ( 13 * actionString.hashCode() ) * 23 * wiki.hashCode() );
    }

    /**
     * WikiPermission can only imply other WikiPermissions; no other permission
     * types are implied. One WikiPermission implies another if all of the other
     * WikiPermission's actions are equal to, or a subset of, those for this
     * permission.
     * @param permission the permission which may (or may not) be implied by
     * this instance
     * @return <code>true</code> if the permission is implied,
     * <code>false</code> otherwise
     * @see java.security.Permission#implies(java.security.Permission)
     */
    @Override
    public boolean implies(final Permission permission )
    {
        // Permission must be a WikiPermission
        if ( !( permission instanceof WikiPermission ) )
        {
            return false;
        }
        final WikiPermission other = (WikiPermission) permission;

        // See if the wiki is implied
        final boolean impliedWiki = PagePermission.isSubset( wiki, other.wiki );

        // Build up an "implied mask" for actions
        final int impliedMask = impliedMask( mask );

        // If actions aren't a proper subset, return false
        return impliedWiki && ( impliedMask & other.mask ) == other.mask;
    }

    /**
     * Returns a new {@link AllPermissionCollection}.
     * @return {@inheritDoc}
     */
    @Override
    public PermissionCollection newPermissionCollection()
    {
        return new AllPermissionCollection();
    }

    /**
     * Prints a human-readable representation of this permission.
     * @return {@inheritDoc}
     */
    @Override
    public String toString()
    {
        return "(\"" + this.getClass().getName() + "\",\"" + wiki + "\",\"" + getActions() + "\")";
    }

    /**
     * Creates an "implied mask" based on the actions originally assigned: for
     * example, <code>createGroups</code> implies <code>createPages</code>.
     * @param mask the initial mask
     * @return the implied mask
     */
    static int impliedMask( int mask )
    {
        if ( ( mask & CREATE_GROUPS_MASK ) != 0 )
        {
            mask |= CREATE_PAGES_MASK;
        }
        return mask;
    }

    /**
     * Private method that creates a binary mask based on the actions specified.
     * This is used by {@link #implies(Permission)}.
     * @param actions the permission actions, separated by commas
     * @return binary mask representing the permissions
     */
    static int createMask(final String actions )
    {
        if ( actions == null || actions.isEmpty() )
        {
            throw new IllegalArgumentException( "Actions cannot be blank or null" );
        }
        int mask = 0;
        final String[] actionList = actions.split( "," );
        for (final String action : actionList) {
            if (CREATE_GROUPS_ACTION.equalsIgnoreCase(action)) {
                mask |= CREATE_GROUPS_MASK;
            } else if (CREATE_PAGES_ACTION.equalsIgnoreCase(action)) {
                mask |= CREATE_PAGES_MASK;
            } else if (LOGIN_ACTION.equalsIgnoreCase(action)) {
                mask |= LOGIN_MASK;
            } else if (EDIT_PREFERENCES_ACTION.equalsIgnoreCase(action)) {
                mask |= EDIT_PREFERENCES_MASK;
            } else if (EDIT_PROFILE_ACTION.equalsIgnoreCase(action)) {
                mask |= EDIT_PROFILE_MASK;
            } else if (EXPORT_ACTION.equalsIgnoreCase(action)) {
                mask |= EXPORT_MASK;
            } else {
                throw new IllegalArgumentException("Unrecognized action: " + action);
            }
        }
        return mask;
    }
}
