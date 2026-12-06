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
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.sso.SSOAutoProvisionService;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

/**
 * Resolves a {@code GET /Users} filter into the matching profiles, so {@link ScimUserResource}
 * keeps only request/response handling.
 *
 * <p>Invariant: absent, blank or empty-parse filter lists every user; {@code userName eq} yields at
 * most one; {@code externalId eq} matches the SSO subject; any other attribute throws
 * {@link ScimFilterParser.UnsupportedFilterException} (the caller maps it to 400 invalidFilter).</p>
 */
final class ScimUserQueries {

    private static final Logger LOG = LogManager.getLogger( ScimUserResource.class );

    private ScimUserQueries() {}

    static List<UserProfile> match( final String filter, final UserDatabase db ) throws WikiSecurityException {
        if ( filter == null || filter.isBlank() ) return listAll( db );
        final var eq = ScimFilterParser.parse( filter );
        if ( eq.isEmpty() ) return listAll( db );
        final ScimFilterParser.Eq eq0 = eq.get();
        return switch ( eq0.attribute() ) {
            case "userName" -> byUserName( db, eq0.value() );
            case "externalId" -> findByExternalId( db, eq0.value() );
            default -> throw new ScimFilterParser.UnsupportedFilterException(
                    "Filtering on '" + eq0.attribute() + "' is not supported" );
        };
    }

    private static List<UserProfile> byUserName( final UserDatabase db, final String userName )
            throws WikiSecurityException {
        try {
            return List.of( db.findByLoginName( userName ) );
        } catch ( final NoSuchPrincipalException e ) {
            LOG.debug( "SCIM userName filter matched no account for '{}': {}", userName, e.getMessage() );
            return List.of();
        }
    }

    static List<UserProfile> listAll( final UserDatabase db ) throws WikiSecurityException {
        final Principal[] wikiNames = db.getWikiNames();
        final List<UserProfile> profiles = new ArrayList<>( wikiNames.length );
        for ( final Principal p : wikiNames ) {
            try {
                profiles.add( db.findByWikiName( p.getName() ) );
            } catch ( final NoSuchPrincipalException e ) {
                LOG.warn( "ScimUserResource: could not load profile for wikiName={}: {}",
                        p.getName(), e.getMessage() );
            }
        }
        return profiles;
    }

    private static List<UserProfile> findByExternalId( final UserDatabase db, final String externalId )
            throws WikiSecurityException {
        final List<UserProfile> matched = new ArrayList<>();
        for ( final UserProfile p : listAll( db ) ) {
            final Object linked = p.getAttributes() == null ? null
                    : p.getAttributes().get( SSOAutoProvisionService.ATTR_SSO_SUBJECT );
            if ( externalId.equals( linked ) ) {
                matched.add( p );
            }
        }
        return matched;
    }
}
