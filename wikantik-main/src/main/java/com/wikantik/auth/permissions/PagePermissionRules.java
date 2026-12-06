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

import org.apache.commons.lang3.StringUtils;

import static com.wikantik.auth.permissions.PagePermission.COMMENT_ACTION;
import static com.wikantik.auth.permissions.PagePermission.COMMENT_MASK;
import static com.wikantik.auth.permissions.PagePermission.DELETE_ACTION;
import static com.wikantik.auth.permissions.PagePermission.DELETE_MASK;
import static com.wikantik.auth.permissions.PagePermission.EDIT_ACTION;
import static com.wikantik.auth.permissions.PagePermission.EDIT_MASK;
import static com.wikantik.auth.permissions.PagePermission.MODIFY_ACTION;
import static com.wikantik.auth.permissions.PagePermission.MODIFY_MASK;
import static com.wikantik.auth.permissions.PagePermission.RENAME_ACTION;
import static com.wikantik.auth.permissions.PagePermission.RENAME_MASK;
import static com.wikantik.auth.permissions.PagePermission.UPLOAD_ACTION;
import static com.wikantik.auth.permissions.PagePermission.UPLOAD_MASK;
import static com.wikantik.auth.permissions.PagePermission.VIEW_ACTION;
import static com.wikantik.auth.permissions.PagePermission.VIEW_MASK;

/**
 * The stateless rules behind {@link PagePermission}: parsing an action list into a bit mask, widening a mask with
 * the actions it implies, and matching a wildcard target against another target.
 *
 * <p>Why it exists: {@link PagePermission} is a serializable {@code java.security.Permission}; keeping these pure
 * functions here leaves the permission holding only its own state (wiki, page, mask, action string) and the methods
 * that read it. The invariant: every method is a pure function of its arguments, so moving it changed neither the
 * serialized form nor any {@code equals}/{@code hashCode}/{@code implies} result. {@link PagePermission} keeps its
 * package-private static entry points, which delegate here, for the sibling permissions that call them.</p>
 */
final class PagePermissionRules {

    private static final String ACTION_SEPARATOR = ",";

    private static final String WILDCARD = "*";

    private PagePermissionRules() {
    }

    /**
     * Creates an "implied mask" based on the actions originally assigned: for example, delete implies modify,
     * comment, upload and view. Each step feeds the next, so the order of the steps matters.
     *
     * @param mask binary mask for actions
     * @return binary mask for implied actions
     */
    static int impliedMask( int mask ) {
        mask = widen( mask, DELETE_MASK, MODIFY_MASK );
        mask = widen( mask, RENAME_MASK, EDIT_MASK );
        mask = widen( mask, MODIFY_MASK, EDIT_MASK | UPLOAD_MASK );
        mask = widen( mask, EDIT_MASK, COMMENT_MASK );
        mask = widen( mask, COMMENT_MASK, VIEW_MASK );
        return widen( mask, UPLOAD_MASK, VIEW_MASK );
    }

    /** {@code mask} with {@code implied} added when it holds any bit of {@code holder}. */
    private static int widen( final int mask, final int holder, final int implied ) {
        return ( mask & holder ) > 0 ? mask | implied : mask;
    }

    /**
     * Determines whether one target string is a logical subset of the other: equal, or matched by a superset of
     * {@code *}, {@code *suffix} or {@code prefix*}. A null on either side is never a subset.
     *
     * @param superSet the prospective superset
     * @param subSet the prospective subset
     * @return {@code true} when {@code subSet} is a subset of {@code superSet}
     */
    static boolean isSubset( final String superSet, final String subSet ) {
        if ( superSet == null || subSet == null ) {
            return false;
        }
        if ( superSet.equals( subSet ) || WILDCARD.equals( superSet ) ) {
            return true;
        }
        if ( superSet.startsWith( WILDCARD ) ) {
            return subSet.endsWith( superSet.substring( 1 ) );
        }
        if ( superSet.endsWith( WILDCARD ) ) {
            return subSet.startsWith( superSet.substring( 0, superSet.length() - 1 ) );
        }
        return false;
    }

    /**
     * Creates a binary mask from a comma-separated action list; action names match case-insensitively.
     *
     * @param actions the actions, separated by commas
     * @return the binary actions mask
     * @throws IllegalArgumentException if {@code actions} is null or empty, or names an unknown action
     */
    static int createMask( final String actions ) {
        if ( actions == null || actions.isEmpty() ) {
            throw new IllegalArgumentException( "Actions cannot be blank or null" );
        }
        int mask = 0;
        for( final String action : StringUtils.split( actions, ACTION_SEPARATOR ) ) {
            mask |= maskOf( action );
        }
        return mask;
    }

    /** The mask bit for one action name, matched case-insensitively. */
    private static int maskOf( final String action ) {
        if ( VIEW_ACTION.equalsIgnoreCase( action ) ) {
            return VIEW_MASK;
        } else if ( EDIT_ACTION.equalsIgnoreCase( action ) ) {
            return EDIT_MASK;
        } else if ( COMMENT_ACTION.equalsIgnoreCase( action ) ) {
            return COMMENT_MASK;
        } else if ( MODIFY_ACTION.equalsIgnoreCase( action ) ) {
            return MODIFY_MASK;
        } else if ( UPLOAD_ACTION.equalsIgnoreCase( action ) ) {
            return UPLOAD_MASK;
        } else if ( DELETE_ACTION.equalsIgnoreCase( action ) ) {
            return DELETE_MASK;
        } else if ( RENAME_ACTION.equalsIgnoreCase( action ) ) {
            return RENAME_MASK;
        }
        throw new IllegalArgumentException( "Unrecognized action: " + action );
    }
}
