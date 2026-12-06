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
import com.wikantik.auth.AuthorKeys;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.ui.InputValidator;

import java.security.Principal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;

/**
 * Value operations on {@link Group} records for {@link DefaultGroupManager}: reading a member line, copying an
 * existing group's audit fields and members, choosing the recorded modifier, and diffing two group maps.
 *
 * <p>Why it exists: none of these touches the manager's cache, database or events; keeping them here leaves the
 * manager with the cache and persistence logic. The invariant: every method is a function of its arguments (plus the
 * groups it is handed to fill), and audit fields are always copied in the order creator, created, modifier,
 * last-modified, exactly as the manager copied them.</p>
 */
final class GroupRecords {

    private GroupRecords() {
    }

    /** The member line trimmed, with a blank or null line read as empty. */
    static String normalizedMemberLine( final String memberLine ) {
        return InputValidator.isBlank( memberLine ) ? "" : memberLine.trim();
    }

    /** The distinct, trimmed, non-empty lines of {@code memberLine}; empty for null. */
    static String[] splitMembers( final String memberLine ) {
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

    /** Replaces {@code group}'s members by {@code members} as {@link WikiPrincipal}s; an empty array changes nothing. */
    static void replaceMembers( final Group group, final String[] members ) {
        if( members.length > 0 ) {
            group.clear();
            for( final String member : members ) {
                group.add( new WikiPrincipal( member ) );
            }
        }
    }

    /** Copies {@code from}'s creator, created, modifier and last-modified fields onto {@code to}. */
    static void copyAuditFields( final Group from, final Group to ) {
        to.setCreator( from.getCreator() );
        to.setCreated( from.getCreated() );
        to.setModifier( from.getModifier() );
        to.setLastModified( from.getLastModified() );
    }

    /** Copies {@code from}'s audit fields, then each of its members, onto {@code to}. */
    static void cloneInto( final Group from, final Group to ) {
        copyAuditFields( from, to );
        for( final Principal existingMember : from.members() ) {
            to.add( existingMember );
        }
    }

    /** The principal recorded as the group's creator/modifier: the saving user's login (see {@link AuthorKeys}). */
    static Principal modifierFor( final Session session ) {
        final String key = AuthorKeys.authorKeyFor( session );
        return key == null ? session.getUserPrincipal() : new WikiPrincipal( key );
    }

    /** The groups in {@code from} that {@code to} lacks or holds in another form. */
    static List< Group > changedOrGone( final Map< Principal, Group > from, final Map< Principal, Group > to ) {
        return from.values().stream().filter( g -> !g.equals( to.get( g.getPrincipal() ) ) ).toList();
    }
}
