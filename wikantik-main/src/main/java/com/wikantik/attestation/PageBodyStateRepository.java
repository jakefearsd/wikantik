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
package com.wikantik.attestation;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import com.wikantik.jdbc.TransactionBody;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * JDBC store for {@code page_body_state} (V110): one row for each page with the hash of its current body (DPA-24),
 * ordered by {@code seq} for the change list (DPA-13).
 *
 * <p>Every transaction that takes a {@code seq} first takes one transaction-scoped advisory lock, so {@code seq}
 * order is commit order, also between two running wikis on one database. Without it a caller could read past a
 * value that commits later and never see that change.</p>
 */
public final class PageBodyStateRepository {

    private static final Logger LOG = LogManager.getLogger( PageBodyStateRepository.class );

    private static final String LOCK = "SELECT pg_advisory_xact_lock(hashtext('wikantik.page_body_state.seq'))";
    private static final String COLUMNS = "canonical_id, seq, slug, version, body_hash, changed_at, deleted";
    private static final String NEXT_SEQ = "nextval('page_body_state_seq')";

    private final Jdbc jdbc;

    public PageBodyStateRepository( final DataSource dataSource ) {
        this.jdbc = new Jdbc( dataSource );
    }

    /** The page's row, deleted pages included. */
    public Optional< PageBodyState > find( final String canonicalId ) {
        try {
            return jdbc.queryOne( "SELECT " + COLUMNS + " FROM page_body_state WHERE canonical_id = ?",
                    ps -> ps.setString( 1, canonicalId ), PageBodyStateRepository::toState );
        } catch ( final SQLException e ) {
            throw failed( "read of " + canonicalId, e );
        }
    }

    /** The rows of the given pages, deleted pages included, in one read. */
    public List< PageBodyState > findByIds( final Collection< String > canonicalIds ) {
        if ( canonicalIds.isEmpty() ) {
            return List.of();
        }
        try {
            return jdbc.query( "SELECT " + COLUMNS + " FROM page_body_state WHERE canonical_id = ANY (?)",
                    ps -> ps.setArray( 1, ps.getConnection().createArrayOf( "bpchar", canonicalIds.toArray() ) ),
                    PageBodyStateRepository::toState );
        } catch ( final SQLException e ) {
            throw failed( "read of the rows of " + canonicalIds.size() + " pages", e );
        }
    }

    /** The rows of pages that are not deleted and are recorded under {@code slug}. */
    public List< PageBodyState > findLiveBySlug( final String slug ) {
        try {
            return jdbc.query( "SELECT " + COLUMNS + " FROM page_body_state WHERE slug = ? AND NOT deleted",
                    ps -> ps.setString( 1, slug ), PageBodyStateRepository::toState );
        } catch ( final SQLException e ) {
            throw failed( "read of the rows of " + slug, e );
        }
    }

    /** As {@link #findLiveBySlug}, for several names in one read. */
    public List< PageBodyState > findLiveBySlugs( final Collection< String > slugs ) {
        if ( slugs.isEmpty() ) {
            return List.of();
        }
        try {
            return jdbc.query( "SELECT " + COLUMNS + " FROM page_body_state WHERE slug = ANY (?) AND NOT deleted",
                    ps -> ps.setArray( 1, ps.getConnection().createArrayOf( "text", slugs.toArray() ) ),
                    PageBodyStateRepository::toState );
        } catch ( final SQLException e ) {
            throw failed( "read of the rows of " + slugs.size() + " names", e );
        }
    }

    /** Every row, deleted pages included. */
    public List< PageBodyState > findAll() {
        try {
            return jdbc.query( "SELECT " + COLUMNS + " FROM page_body_state", SqlBinder.NONE,
                    PageBodyStateRepository::toState );
        } catch ( final SQLException e ) {
            throw failed( "read of every row", e );
        }
    }

    /**
     * Stores what the page is now. A new {@code seq} and {@code changedAt} are taken when the row is new or the
     * body hash or the deleted flag differs; a change of slug or version alone is stored and keeps both, so a
     * rename or a frontmatter-only save is not listed as a change.
     *
     * @return whether a new {@code seq} was taken
     */
    public boolean write( final String canonicalId, final String slug, final Integer version, final String bodyHash,
                          final boolean deleted ) {
        return inSequenceOrder( "write of " + canonicalId, conn -> {
            final Optional< PageBodyState > existing = jdbc.queryOne( conn,
                    "SELECT " + COLUMNS + " FROM page_body_state WHERE canonical_id = ?",
                    ps -> ps.setString( 1, canonicalId ), PageBodyStateRepository::toState );
            final boolean changed = existing.isEmpty() || existing.get().deleted() != deleted
                    || !Objects.equals( existing.get().bodyHash(), bodyHash );
            if ( existing.isEmpty() ) {
                jdbc.update( conn, "INSERT INTO page_body_state (slug, version, body_hash, deleted, canonical_id, "
                        + "seq, changed_at) VALUES (?, ?, ?, ?, ?, " + NEXT_SEQ + ", clock_timestamp())",
                        values( canonicalId, slug, version, bodyHash, deleted ) );
            } else {
                jdbc.update( conn, "UPDATE page_body_state SET slug = ?, version = ?, body_hash = ?, deleted = ?"
                        + ( changed ? ", seq = " + NEXT_SEQ + ", changed_at = clock_timestamp()" : "" )
                        + " WHERE canonical_id = ?", values( canonicalId, slug, version, bodyHash, deleted ) );
            }
            return changed;
        } );
    }

    /**
     * Moves a page to the end of the change list because its approval state changed.
     *
     * @return false when the page has no row
     */
    public boolean bump( final String canonicalId ) {
        return inSequenceOrder( "bump of " + canonicalId, conn -> jdbc.update( conn,
                "UPDATE page_body_state SET seq = " + NEXT_SEQ + ", changed_at = clock_timestamp() "
                        + "WHERE canonical_id = ?", ps -> ps.setString( 1, canonicalId ) ) > 0 );
    }

    /** Rows whose {@code seq} is greater than {@code seq}, oldest change first, at most {@code limit}. */
    public List< PageBodyState > changedSince( final long seq, final int limit ) {
        try {
            return jdbc.query( "SELECT " + COLUMNS + " FROM page_body_state WHERE seq > ? ORDER BY seq LIMIT ?",
                    ps -> {
                        ps.setLong( 1, seq );
                        ps.setInt( 2, limit );
                    }, PageBodyStateRepository::toState );
        } catch ( final SQLException e ) {
            throw failed( "read of changes since " + seq, e );
        }
    }

    /** The greatest {@code seq} of any row, 0 when there is none: the cursor "from now". */
    public long latestSeq() {
        try {
            return jdbc.queryOne( "SELECT COALESCE(MAX(seq), 0) FROM page_body_state", SqlBinder.NONE,
                    rs -> rs.getLong( 1 ) ).orElse( 0L );
        } catch ( final SQLException e ) {
            throw failed( "read of the latest seq", e );
        }
    }

    /**
     * Within the caller's transaction, moves a page to the end of the change list, creating its row from the
     * given values when it has none. An existing row keeps what it says the page is.
     */
    static void markChanged( final Jdbc jdbc, final Connection conn, final String canonicalId, final String slug,
                             final Integer version, final String bodyHash ) throws SQLException {
        lockSequence( jdbc, conn );
        jdbc.update( conn, "INSERT INTO page_body_state (slug, version, body_hash, deleted, canonical_id, seq, "
                + "changed_at) VALUES (?, ?, ?, ?, ?, " + NEXT_SEQ + ", clock_timestamp()) "
                + "ON CONFLICT (canonical_id) DO UPDATE SET seq = EXCLUDED.seq, changed_at = EXCLUDED.changed_at",
                values( canonicalId, slug, version, bodyHash, false ) );
    }

    private static void lockSequence( final Jdbc jdbc, final Connection conn ) throws SQLException {
        jdbc.query( conn, LOCK, SqlBinder.NONE, rs -> Boolean.TRUE );
    }

    /** Binds slug, version, body hash, deleted and canonical id, in that order. */
    private static SqlBinder values( final String canonicalId, final String slug, final Integer version,
                                     final String bodyHash, final boolean deleted ) {
        return ps -> {
            ps.setString( 1, slug );
            ps.setObject( 2, version, Types.INTEGER );
            ps.setString( 3, bodyHash );
            ps.setBoolean( 4, deleted );
            ps.setString( 5, canonicalId );
        };
    }

    private < T > T inSequenceOrder( final String description, final TransactionBody< T > body ) {
        try {
            return jdbc.inTransaction( conn -> {
                lockSequence( jdbc, conn );
                return body.run( conn );
            } );
        } catch ( final SQLException e ) {
            throw failed( description, e );
        }
    }

    private static IllegalStateException failed( final String description, final SQLException e ) {
        LOG.warn( "page_body_state {} failed: {}", description, e.getMessage(), e );
        return new IllegalStateException( "page_body_state " + description + " failed", e );
    }

    private static PageBodyState toState( final ResultSet rs ) throws SQLException {
        final Timestamp changedAt = rs.getTimestamp( "changed_at" );
        return new PageBodyState( rs.getString( "canonical_id" ), rs.getLong( "seq" ), rs.getString( "slug" ),
                rs.getObject( "version", Integer.class ), rs.getString( "body_hash" ), changedAt.toInstant(),
                rs.getBoolean( "deleted" ) );
    }
}
