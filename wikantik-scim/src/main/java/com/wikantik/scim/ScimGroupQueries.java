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
package com.wikantik.scim;

import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.authorize.Group;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.user.UserDatabase;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

/**
 * Group lookups and URL derivation for {@link ScimGroupResource}: filter resolution, the full group
 * listing, login-to-uid mapping and the Users/Groups base URLs.
 *
 * <p>Invariant: read-only. Absent, blank or empty-parse filter lists every group;
 * {@code displayName eq} yields at most one; any other attribute throws
 * {@link ScimFilterParser.UnsupportedFilterException} (caller maps it to 400 invalidFilter).</p>
 */
final class ScimGroupQueries {

    private static final Logger LOG = LogManager.getLogger( ScimGroupResource.class );

    private ScimGroupQueries() {}

    static List<Group> matchGroups( final String filter, final GroupManager gm ) {
        if ( filter == null || filter.isBlank() ) {
            return listAllGroups( gm );
        }
        final var eq = ScimFilterParser.parse( filter );
        if ( eq.isEmpty() ) {
            return listAllGroups( gm );
        }
        final ScimFilterParser.Eq eq0 = eq.get();
        if ( !"displayName".equals( eq0.attribute() ) ) {
            throw new ScimFilterParser.UnsupportedFilterException(
                    "Filtering on '" + eq0.attribute() + "' is not supported for Groups" );
        }
        final List<Group> byName = new ArrayList<>();
        try {
            byName.add( gm.getGroup( eq0.value() ) );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.debug( "No group named '{}'; filter matches nothing: {}", eq0.value(), e.getMessage() );
            // no match -- empty result
        }
        return byName;
    }

    /** Resolves a loginName to its uid; returns {@code null} if not found (mapper skips nulls). */
    static String loginToUid( final String login, final UserDatabase db ) {
        try {
            return db.findByLoginName( login ).getUid();
        } catch ( final NoSuchPrincipalException e ) {
            // The mapper skips nulls by contract.
            LOG.debug( "No user with login '{}'; no uid: {}", login, e.getMessage() );
            return null;
        }
    }

    /** Lists all groups via {@code getRoles()} — exactly as {@code AdminGroupResource.handleListGroups} does. */
    static List<Group> listAllGroups( final GroupManager gm ) {
        final Principal[] principals = gm.getRoles();
        final List<Group> groups = new ArrayList<>( principals.length );
        for ( final Principal p : principals ) {
            try {
                groups.add( gm.getGroup( p.getName() ) );
            } catch ( final NoSuchPrincipalException e ) {
                LOG.warn( "ScimGroupResource: could not load group '{}': {}", p.getName(), e.getMessage() );
            }
        }
        return groups;
    }

    /** Derives the Users base URL, e.g. {@code https://host/scim/v2/Users}. */
    static String usersBaseUrl( final HttpServletRequest req ) {
        final String url = req.getRequestURL().toString();
        final int idx = url.indexOf( "/Groups" );
        if ( idx >= 0 ) {
            return url.substring( 0, idx ) + "/Users";
        }
        return url.replaceAll( "/Groups.*$", "/Users" );
    }

    /** Derives the Groups base URL, e.g. {@code https://host/scim/v2/Groups}. */
    static String groupsBaseUrl( final HttpServletRequest req ) {
        final String url = req.getRequestURL().toString();
        final int idx = url.indexOf( "/Groups" );
        return idx >= 0 ? url.substring( 0, idx + "/Groups".length() ) : url;
    }
}
