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

import com.wikantik.api.comments.AgentAuthors;
import com.wikantik.api.comments.Comment;
import com.wikantik.api.comments.CommentThread;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.comments.mentions.MentionExtractor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Wire shapes for {@link CommentThreadResource}: turns stored threads and comments into the JSON maps
 * the API returns. Invariant: every author field is a display name resolved through
 * {@link PublicIdentity} (never a login), and a principal is shown as an agent only when it actually
 * commented via an agent on that thread. Stateless; field order is the response order.
 */
final class CommentThreadJson {

    private CommentThreadJson() {
    }

    /**
     * {@code uid -> current display name} for every mention token in the returned comment bodies,
     * so a client can show the member's present name rather than the snapshot typed into the
     * comment. A uid that no longer resolves is left out (the client falls back to the snapshot).
     */
    static Map< String, String > mentionNames( final List< CommentThread > threads,
                                                       final PublicIdentity identity ) {
        final Map< String, String > names = new LinkedHashMap<>();
        final Set< String > seen = new LinkedHashSet<>();
        for ( final CommentThread t : threads ) {
            for ( final Comment c : t.comments() ) {
                for ( final String uid : MentionExtractor.extract( c.body() ).userIds() ) {
                    if ( !seen.add( uid ) ) continue;
                    identity.loginForUserId( uid )
                            .ifPresent( login -> names.put( uid, identity.displayName( login ) ) );
                }
            }
        }
        return names;
    }

    /**
     * True when {@code stored} names an agent that actually commented on the thread: it carries the
     * {@link AgentAuthors#PREFIX} <em>and</em> one of the thread's {@code viaAgent} comments is by it. A
     * member whose login merely starts with the prefix is therefore never mistaken for an agent.
     */
    static boolean isAgentPrincipal( final CommentThread t, final String stored ) {
        return stored != null && stored.startsWith( AgentAuthors.PREFIX )
                && t.comments().stream().anyMatch( c -> c.viaAgent() && stored.equals( c.author() ) );
    }

    /** Display name for a stored principal; {@code null} when the field is unset (e.g. {@code resolvedBy} on an open thread). */
    static String shownName( final PublicIdentity identity, final String storedPrincipal ) {
        return storedPrincipal == null ? null : identity.displayName( storedPrincipal );
    }

    /** The member's uid, or {@code null} for a stored principal that is not a member (legacy name, agent label). */
    static String uidOf( final PublicIdentity identity, final String storedPrincipal ) {
        if ( storedPrincipal == null || storedPrincipal.isBlank() ) return null;
        return identity.userIdForLogin( storedPrincipal ).orElse( null );
    }

    static Map< String, Object > threadToMap( final CommentThread t, final PublicIdentity identity ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        m.put( "id", t.id().toString() );
        m.put( "status", t.status() );
        final Map< String, Object > anchor = new LinkedHashMap<>();
        anchor.put( "exact", t.anchor().exact() );
        anchor.put( "prefix", t.anchor().prefix() );
        anchor.put( "suffix", t.anchor().suffix() );
        m.put( "anchor", anchor );
        final boolean createdByAgent = isAgentPrincipal( t, t.createdBy() );
        m.put( "createdBy", createdByAgent ? AgentAuthors.displayName( t.createdBy() )
                : shownName( identity, t.createdBy() ) );
        m.put( "createdById", createdByAgent ? null : uidOf( identity, t.createdBy() ) );
        m.put( "createdAt", t.createdAt() == null ? null : t.createdAt().toString() );
        final boolean resolvedByAgent = isAgentPrincipal( t, t.resolvedBy() );
        m.put( "resolvedBy", resolvedByAgent ? AgentAuthors.displayName( t.resolvedBy() )
                : shownName( identity, t.resolvedBy() ) );
        m.put( "resolvedById", resolvedByAgent ? null : uidOf( identity, t.resolvedBy() ) );
        m.put( "resolvedAt", t.resolvedAt() == null ? null : t.resolvedAt().toString() );
        final List< Map< String, Object > > comments = new ArrayList<>();
        for ( final Comment c : t.comments() ) comments.add( commentToMap( c, identity ) );
        m.put( "comments", comments );
        m.put( "agentAvailable", t.agentAvailable() );
        m.put( "actionable", t.actionable() );
        return m;
    }

    static Map< String, Object > commentToMap( final Comment c, final PublicIdentity identity ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        m.put( "id", c.id().toString() );
        m.put( "threadId", c.threadId().toString() );
        m.put( "author", c.viaAgent() ? AgentAuthors.displayName( c.author() ) : shownName( identity, c.author() ) );
        m.put( "authorId", c.viaAgent() ? null : uidOf( identity, c.author() ) );
        m.put( "viaAgent", c.viaAgent() );
        m.put( "body", c.body() );
        m.put( "createdAt", c.createdAt() == null ? null : c.createdAt().toString() );
        m.put( "editedAt", c.editedAt() == null ? null : c.editedAt().toString() );
        return m;
    }
}
