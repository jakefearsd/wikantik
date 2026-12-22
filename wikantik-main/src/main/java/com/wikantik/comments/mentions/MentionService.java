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
package com.wikantik.comments.mentions;

import com.wikantik.api.comments.AgentAuthors;
import com.wikantik.api.comments.Mention;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/** Writes/reads {@code comment_mentions}. Write methods accept a Connection so
 *  they can run inside the caller's transaction (CommentStore opens one for
 *  thread creation; we participate in it).
 *
 *  <p>Rows are keyed by <em>login</em>. A comment names a member either by a
 *  {@code @[Display Name](user:<uid>)} token — the uid is resolved to the member's login
 *  through {@code loginForUserId}, so a member whose login is an email address is mentionable
 *  — or by a legacy {@code @login}, accepted when the login exists. */
public class MentionService {

    private static final Logger LOG = LogManager.getLogger( MentionService.class );

    private final Jdbc jdbc;
    private final Predicate< String > userExists;
    private final Function< String, Optional< String > > loginForUserId;

    /** Legacy {@code @login} mentions only: every {@code user:<uid>} token is ignored. */
    public MentionService( final DataSource ds, final Predicate< String > userExists ) {
        this( ds, userExists, uid -> Optional.empty() );
    }

    /**
     * @param userExists     does a member with this exact login exist (legacy {@code @login} text)
     * @param loginForUserId {@code users.uid} to that member's login, empty when the uid is unknown;
     *                       production wiring passes {@code PublicIdentity::loginForUserId}
     */
    public MentionService( final DataSource ds, final Predicate< String > userExists,
                           final Function< String, Optional< String > > loginForUserId ) {
        this.jdbc = new Jdbc( ds );
        this.userExists = userExists;
        this.loginForUserId = loginForUserId;
    }

    /** First comment of a thread. Writes direct mentions (including self-mentions);
     *  if {@code owner} is present, distinct from the author, and not already
     *  in the direct set, also writes an owner-mention row. */
    public void recordCreate( final Connection c, final UUID commentId,
                              final String mentioningLogin, final String body,
                              final Optional< String > owner ) throws SQLException {
        final Set< String > direct = directMentionsFor( body );
        for ( final String m : direct ) insertIfAbsent( c, commentId, m, mentioningLogin, false );
        if ( owner.isPresent() ) {
            final String o = owner.get();
            if ( !o.equals( mentioningLogin ) && !direct.contains( o ) ) {
                insertIfAbsent( c, commentId, o, mentioningLogin, true );
            }
        }
    }

    /** Reply or any non-opening comment. Direct mentions only. */
    public void recordReply( final Connection c, final UUID commentId,
                             final String mentioningLogin, final String body ) throws SQLException {
        for ( final String m : directMentionsFor( body ) ) {
            insertIfAbsent( c, commentId, m, mentioningLogin, false );
        }
    }

    /** Apply an edit by diffing old vs new directly-mentioned sets. Owner
     *  rows are NOT touched (the page owner doesn't depend on the body). */
    public void recordEdit( final Connection c, final UUID commentId,
                            final String mentioningLogin,
                            final String oldBody, final String newBody ) throws SQLException {
        final Set< String > oldSet = directMentionsFor( oldBody );
        final Set< String > newSet = directMentionsFor( newBody );
        final Set< String > added = new HashSet<>( newSet ); added.removeAll( oldSet );
        final Set< String > removed = new HashSet<>( oldSet ); removed.removeAll( newSet );
        for ( final String m : added ) insertIfAbsent( c, commentId, m, mentioningLogin, false );
        if ( !removed.isEmpty() ) {
            final List< SqlBinder > binders = new ArrayList<>();
            for ( final String m : removed ) {
                binders.add( ps -> {
                    ps.setObject( 1, commentId );
                    ps.setString( 2, m );
                } );
            }
            jdbc.batch( c, "DELETE FROM comment_mentions WHERE comment_id = ? AND mentioned_login = ? " +
                    "AND is_owner_mention = FALSE", binders );
        }
    }

    /** An agent's comment notifies the thread's creator, when that is an existing member (never another agent). */
    public void recordAgentResponse( final Connection c, final UUID commentId,
                                     final String agentAuthor, final String threadCreator ) throws SQLException {
        if ( threadCreator == null || threadCreator.startsWith( AgentAuthors.PREFIX )
                || !userExists.test( threadCreator ) ) {
            return;
        }
        insertIfAbsent( c, commentId, threadCreator, agentAuthor, false );
    }

    public List< Mention > findByComment( final UUID commentId ) {
        try {
            return jdbc.query( "SELECT id, comment_id, mentioned_login, mentioning_login, is_owner_mention, " +
                    "created_at, read_at FROM comment_mentions WHERE comment_id = ? " +
                    "ORDER BY created_at",
                    ps -> ps.setObject( 1, commentId ), MentionService::readRow );
        } catch ( final SQLException e ) {
            LOG.warn( "findByComment({}) failed: {}", commentId, e.getMessage(), e );
            return List.of();
        }
    }

    public boolean markRead( final UUID mentionId, final String requester ) {
        try {
            return jdbc.update( "UPDATE comment_mentions SET read_at = CURRENT_TIMESTAMP " +
                    "WHERE id = ? AND mentioned_login = ? AND read_at IS NULL",
                    ps -> {
                        ps.setObject( 1, mentionId );
                        ps.setString( 2, requester );
                    } ) > 0;
        } catch ( final SQLException e ) {
            LOG.warn( "markRead({}) failed: {}", mentionId, e.getMessage(), e );
            return false;
        }
    }

    public int markAllRead( final String requester ) {
        try {
            return jdbc.update( "UPDATE comment_mentions SET read_at = CURRENT_TIMESTAMP " +
                    "WHERE mentioned_login = ? AND read_at IS NULL",
                    ps -> ps.setString( 1, requester ) );
        } catch ( final SQLException e ) {
            LOG.warn( "markAllRead({}) failed: {}", requester, e.getMessage(), e );
            return 0;
        }
    }

    public int unreadCount( final String mentionedLogin ) {
        try {
            return jdbc.queryOne( "SELECT COUNT(*) FROM comment_mentions WHERE mentioned_login = ? AND read_at IS NULL",
                    ps -> ps.setString( 1, mentionedLogin ), rs -> rs.getInt( 1 ) ).orElse( 0 );
        } catch ( final SQLException e ) {
            LOG.warn( "unreadCount({}) failed: {}", mentionedLogin, e.getMessage(), e );
            return 0;
        }
    }

    /** Logins of the existing members directly mentioned in {@code body}, by token or by legacy
     *  {@code @login}. A uid that no longer resolves is ignored.
     *  Self-mentions are kept — users can intentionally @-mention themselves
     *  (e.g., as a personal todo marker). */
    private Set< String > directMentionsFor( final String body ) {
        final MentionExtractor.Mentions found = MentionExtractor.extract( body );
        final Set< String > logins = new HashSet<>( MentionExtractor.resolve( found.legacyLogins(), userExists ) );
        for ( final String uid : found.userIds() ) {
            loginFor( uid ).ifPresent( logins::add );
        }
        return logins;
    }

    /** The login behind {@code uid}; empty when unknown. A failing lookup is logged and treated as unknown
     *  so one bad lookup cannot abort the comment write. */
    private Optional< String > loginFor( final String uid ) {
        try {
            final Optional< String > login = loginForUserId.apply( uid );
            return login == null ? Optional.empty() : login.filter( l -> !l.isBlank() );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Mention uid '{}' could not be resolved to a login: {}", uid, e.getMessage(), e );
            return Optional.empty();
        }
    }

    /** Insert one row; no-op if the (comment_id, mentioned_login) pair already
     *  exists. The check and the insert are separate statements, so a concurrent insert of the same pair
     *  in another transaction is caught only by the table's {@code uq_comment_mentions} constraint. */
    private void insertIfAbsent( final Connection c, final UUID commentId,
                                 final String mentionedLogin, final String mentioningLogin,
                                 final boolean isOwnerMention ) throws SQLException {
        final boolean exists = jdbc.queryOne( c,
                "SELECT 1 FROM comment_mentions WHERE comment_id = ? AND mentioned_login = ?",
                ps -> {
                    ps.setObject( 1, commentId );
                    ps.setString( 2, mentionedLogin );
                }, rs -> Boolean.TRUE ).isPresent();
        if ( exists ) return;
        jdbc.update( c, "INSERT INTO comment_mentions (id, comment_id, mentioned_login, mentioning_login, is_owner_mention) " +
                "VALUES (?, ?, ?, ?, ?)",
                ps -> {
                    ps.setObject( 1, UUID.randomUUID() );
                    ps.setObject( 2, commentId );
                    ps.setString( 3, mentionedLogin );
                    ps.setString( 4, mentioningLogin );
                    ps.setBoolean( 5, isOwnerMention );
                } );
    }

    private static Mention readRow( final ResultSet rs ) throws SQLException {
        final Timestamp createdAt = rs.getTimestamp( "created_at" );
        final Timestamp readAt    = rs.getTimestamp( "read_at" );
        return new Mention(
                (UUID) rs.getObject( "id" ),
                (UUID) rs.getObject( "comment_id" ),
                rs.getString( "mentioned_login" ),
                rs.getString( "mentioning_login" ),
                rs.getBoolean( "is_owner_mention" ),
                createdAt == null ? null : createdAt.toInstant(),
                readAt    == null ? null : readAt.toInstant() );
    }
}
