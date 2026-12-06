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

import com.wikantik.auth.permissions.AdminPermission;

import java.util.Set;

/**
 * Validation rules for admin policy grants, split out of {@link AdminPolicyResource} so the servlet
 * keeps only request handling. Stateless: every method is a pure function of its arguments and
 * returns an error message, or {@code null} when the grant is valid.
 */
final class GrantValidator {

    /** Valid page permission actions. */
    private static final Set< String > PAGE_ACTIONS = Set.of(
            "view", "comment", "edit", "modify", "upload", "rename", "delete" );

    /** Valid wiki permission actions. */
    private static final Set< String > WIKI_ACTIONS = Set.of(
            "createPages", "createGroups", "editPreferences", "editProfile", "login", "export" );

    /** Valid group permission actions. */
    private static final Set< String > GROUP_ACTIONS = Set.of( "view", "edit" );

    /** The only verb an admin-area grant carries today: may reach this area of /admin/* at all. */
    private static final Set< String > ADMIN_ACTIONS = Set.of( AdminPermission.ACCESS_ACTION );

    /** Valid principal types. */
    private static final Set< String > PRINCIPAL_TYPES = Set.of( "role", "user", "group" );

    /** Valid permission types. */
    private static final Set< String > PERMISSION_TYPES = Set.of( "page", "wiki", "group", "admin" );

    /** Built-in broad roles that must never be granted AllPermission (would make the whole population admin). */
    private static final Set< String > BROAD_ROLES = Set.of( "All", "Anonymous", "Asserted", "Authenticated" );

    private GrantValidator() {
    }

    /**
     * Validates all grant fields. Returns an error message if validation fails, or null if valid.
     */
    static String validateGrantFields( final String principalType, final String principalName,
                                         final String permissionType, final String target,
                                         final String actions ) {
        final String requiredError = validateRequiredGrantFields( principalType, principalName, permissionType, target, actions );
        if ( requiredError != null ) return requiredError;

        // Validate principal type
        if ( !PRINCIPAL_TYPES.contains( principalType ) ) {
            return "Invalid principalType: " + principalType + ". Must be one of: " + PRINCIPAL_TYPES;
        }

        // 'all' is the canonical AllPermission type (omnipotent). It is accepted in addition to the
        // scoped types, but under strict restrictions.
        if ( "all".equals( permissionType ) ) {
            return validateAllPermissionGrant( principalType, principalName, target, actions );
        }

        // 'admin' scopes access to ONE /admin/* functional area. It is far narrower than
        // AllPermission, but it is still administrative, so it inherits AllPermission's broad-role
        // guard (R3): granting it to All / Anonymous / Asserted / Authenticated would hand the
        // whole population an admin surface — and with target '*', every surface.
        if ( "admin".equals( permissionType )
                && "role".equals( principalType )
                && BROAD_ROLES.stream().anyMatch( r -> r.equalsIgnoreCase( principalName ) ) ) {
            return "An 'admin' area grant cannot be given to the built-in role '" + principalName + "'.";
        }

        // Validate permission type
        if ( !PERMISSION_TYPES.contains( permissionType ) ) {
            return "Invalid permissionType: " + permissionType + ". Must be one of: " + PERMISSION_TYPES + " or 'all'";
        }

        // R2: AllPermission may only be expressed with the 'all' type. A wildcard '*' action on a
        // scoped permission silently resolves to AllPermission at runtime (a footgun), so reject it
        // and point the caller at the explicit 'all' type.
        if ( "*".equals( actions.trim() ) ) {
            return "Wildcard '*' actions are not allowed on a '" + permissionType
                    + "' permission; use the 'all' permission type to grant AllPermission.";
        }

        // Validate actions
        return validateActions( permissionType, actions );
    }

    /** Checks the five grant fields are all present and non-blank. Returns an error message, or null. */
    private static String validateRequiredGrantFields( final String principalType, final String principalName,
                                                final String permissionType, final String target,
                                                final String actions ) {
        if ( principalType == null || principalType.isBlank() ) {
            return "principalType is required";
        }
        if ( principalName == null || principalName.isBlank() ) {
            return "principalName is required";
        }
        if ( permissionType == null || permissionType.isBlank() ) {
            return "permissionType is required";
        }
        if ( target == null || target.isBlank() ) {
            return "target is required";
        }
        if ( actions == null || actions.isBlank() ) {
            return "actions is required";
        }
        return null;
    }

    /** Validates the 'all' (AllPermission) permission type's strict target/actions/broad-role rules. */
    private static String validateAllPermissionGrant( final String principalType, final String principalName,
                                               final String target, final String actions ) {
        // R1: AllPermission must pin target='*' and actions='*'. A scoped target would be a
        // silently-partial "AllPermission" (its target is the wiki scope), and a specific
        // action is meaningless for an omnipotent grant.
        if ( !"*".equals( target ) ) {
            return "The 'all' permission type (AllPermission) requires target '*'.";
        }
        if ( !"*".equals( actions ) ) {
            return "The 'all' permission type (AllPermission) requires actions '*'.";
        }
        // R3: AllPermission must never be granted to the built-in broad roles — that would make
        // the whole population (or every anonymous visitor) an administrator.
        if ( "role".equals( principalType )
                && BROAD_ROLES.stream().anyMatch( r -> r.equalsIgnoreCase( principalName ) ) ) {
            return "AllPermission cannot be granted to the built-in role '" + principalName + "'.";
        }
        return null;
    }

    /**
     * Validates that each comma-separated action is valid for the given permission type.
     * Returns an error message if invalid, or null if valid.
     */
    static String validateActions( final String permissionType, final String actions ) {
        // Special case: "*" means AllPermission
        if ( "*".equals( actions.trim() ) ) {
            return null;
        }

        final Set< String > validActions = switch ( permissionType ) {
            case "page" -> PAGE_ACTIONS;
            case "wiki" -> WIKI_ACTIONS;
            case "group" -> GROUP_ACTIONS;
            case "admin" -> ADMIN_ACTIONS;
            default -> Set.of();
        };

        final String[] actionList = actions.split( "," );
        for ( final String action : actionList ) {
            final String trimmed = action.trim();
            if ( trimmed.isEmpty() || !validActions.contains( trimmed ) ) {
                return "Invalid action '" + trimmed + "' for permission type '" + permissionType
                        + "'. Valid actions: " + validActions;
            }
        }
        return null;
    }

}
